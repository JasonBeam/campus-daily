package com.beamjason.xiaorichang.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * School cloud hot-water gateways served under `ecykt.gdbtu.edu.cn/ykt-mini`
 * (`gateway = 2 / 3 / 4`, distinct from `gateway = 1` BLE hot-water).
 */
enum class CloudWaterGateway(
    val code: String,
    val label: String,
    val refererPath: String
) {
    KBSA("2", "KBSA 云端水表", "/ykt-view/busi/kbswater"),
    DEVPLAT("3", "DevPlat 云端水表", "/ykt-view/busi/devwater"),
    GD("4", "GD 云端水表", "/ykt-view/busi/gdwater");

    companion object {
        fun fromCode(raw: String?): CloudWaterGateway? =
            entries.firstOrNull { it.code == raw?.trim() }
    }
}

enum class CloudWaterStatus(val label: String) {
    FREE("空闲"),
    BUSY("使用中"),
    DEVICE_BUSY("设备忙"),
    OFFLINE("设备离线"),
    UNKNOWN("状态异常");

    val isUsing: Boolean get() = this == BUSY
    val isConfirmed: Boolean get() = this == FREE || this == BUSY
}

sealed interface CloudWaterBilling {
    data class CampusBalance(
        val freezeYuan: Double,
        val balanceYuan: String?,
        val sufficient: Boolean
    ) : CloudWaterBilling

    data class WeChatAutoDebit(
        val signed: Boolean,
        val unpaidOrderCount: Int,
        val busicode: String
    ) : CloudWaterBilling {
        val ready: Boolean get() = signed && unpaidOrderCount == 0
    }
}

data class CloudWaterBinding(
    val bound: Boolean,
    val gateway: CloudWaterGateway?,
    val deviceCode: String
)

data class CloudWaterCheckResult(
    val gateway: CloudWaterGateway,
    val deviceCode: String,
    val deviceName: String,
    val status: CloudWaterStatus
)

data class CloudWaterBindOutcome(
    val gateway: CloudWaterGateway,
    val deviceCode: String,
    val deviceName: String,
    val status: CloudWaterStatus
)

object CloudWaterProtocol {
    private const val CLI_IM_HTTPS = "https://cli.im"
    private const val CLI_IM_HTTP = "http://cli.im"
    private const val MAX_CODE_LEN = 128

    /**
     * Extracts a clean device code from either a scanned water meter QR string
     * (matching the school frontend's `https://cli.im` prefix strip) or manual input.
     */
    fun extractDeviceCode(raw: String): String {
        var code = raw.trim()
        if (code.startsWith(CLI_IM_HTTPS, ignoreCase = true)) {
            code = code.substring(CLI_IM_HTTPS.length)
        } else if (code.startsWith(CLI_IM_HTTP, ignoreCase = true)) {
            code = code.substring(CLI_IM_HTTP.length)
        }
        code = code.trim()
        require(code.isNotBlank() && code.length <= MAX_CODE_LEN && code.none(Char::isISOControl)) {
            "水表设备号无效，请重新扫码或核对输入"
        }
        return code
    }
}

open class CloudWaterClient(
    private val requester: (suspend (String, JSONObject, CloudWaterGateway) -> JSONObject)? = null,
    private val sleeper: suspend (Long) -> Unit = { delay(it) }
) {
    /** Queries whether the user already bound a cloud hot-water meter on the school backend. */
    open suspend fun queryBinding(
        c: CampusConfig,
        preferred: CloudWaterGateway = CloudWaterGateway.GD
    ): CloudWaterBinding = withContext(Dispatchers.IO) {
        val data = requireDataObject(
            postEnvelope(
                "/ykt-mini/api/water/getCustDevBind",
                c,
                JSONObject().put("gateway", preferred.code),
                preferred
            )
        )
        val bound = data.jsonText("isbind").trim() == "1"
        val gw = CloudWaterGateway.fromCode(data.jsonText("gateway"))
        val devno = runCatching {
            CloudWaterProtocol.extractDeviceCode(data.jsonText("devno"))
        }.getOrNull().orEmpty()
        CloudWaterBinding(
            bound = bound && gw != null && devno.isNotBlank(),
            gateway = gw,
            deviceCode = devno
        )
    }

    /**
     * Checks billing mode (`getWaterMoney`) and either campus card balance (`freeze >= 0`)
     * or WeChat school auto-debit sign status & unpaid error orders (`freeze < 0`).
     */
    open suspend fun checkBilling(
        c: CampusConfig,
        gateway: CloudWaterGateway
    ): CloudWaterBilling = withContext(Dispatchers.IO) {
        val moneyPath = when (gateway) {
            CloudWaterGateway.GD -> "/ykt-mini/api/water/gdwater/getWaterMoney"
            CloudWaterGateway.KBSA -> "/ykt-mini/api/water/kaswater/getWaterMoney"
            CloudWaterGateway.DEVPLAT -> "/ykt-mini/api/water/devplat/getWaterMoney"
        }
        val moneyData = requireDataObject(postEnvelope(moneyPath, c, JSONObject(), gateway))
        val freeze = moneyData.jsonText("freeze").trim().toDoubleOrNull()?.takeIf(Double::isFinite)
            ?: error("水费扣费模式格式异常")
        val busicode = moneyData.jsonText("busicode").trim()
        if (freeze >= 0.0) {
            val balRoot = postEnvelope("/ykt-mini/scanpay/getUserBalance", c, JSONObject(), gateway)
            requireSuccess(balRoot)
            val balRaw = extractDataValue(balRoot)
            val balText = when (balRaw) {
                is JSONObject -> balRaw.jsonText("balance").trim()
                is Number -> balRaw.toString()
                is String -> balRaw.trim()
                else -> ""
            }
            val balNum = balText.toDoubleOrNull()?.takeIf(Double::isFinite)
            CloudWaterBilling.CampusBalance(
                freezeYuan = freeze,
                balanceYuan = balText.ifBlank { null },
                sufficient = balNum != null && balNum >= freeze
            )
        } else {
            val signData = requireDataObject(
                postEnvelope("/ykt-mini/api/sign/wxschoolsign/getstatus", c, JSONObject(), gateway)
            )
            val signed = signData.jsonText("isSign").trim() == "1"
            if (!signed) {
                return@withContext CloudWaterBilling.WeChatAutoDebit(
                    signed = false,
                    unpaidOrderCount = 0,
                    busicode = busicode
                )
            }
            val errRoot = postEnvelope(
                "/ykt-mini/api/sign/wxschoolsign/errOrder",
                c,
                JSONObject().put("busicode", busicode),
                gateway
            )
            requireSuccess(errRoot)
            val errArr = extractDataValue(errRoot) as? JSONArray
                ?: error("代扣账单状态格式异常")
            CloudWaterBilling.WeChatAutoDebit(
                signed = true,
                unpaidOrderCount = errArr.length(),
                busicode = busicode
            )
        }
    }

    /**
     * Binds and checks a cloud water meter from QR payload or manual code.
     * Follows the school frontend's gateway auto-redirection returned by `bindDev`.
     */
    open suspend fun bindAndCheck(
        c: CampusConfig,
        rawInput: String,
        preferred: CloudWaterGateway = CloudWaterGateway.GD
    ): CloudWaterBindOutcome = withContext(Dispatchers.IO) {
        val code = CloudWaterProtocol.extractDeviceCode(rawInput)
        val bindRoot = postEnvelope(
            "/ykt-mini/api/water/bindDev",
            c,
            JSONObject().put("gateway", preferred.code).put("devno", code),
            preferred
        )
        requireSuccess(bindRoot)
        val hintedCode = extractDataValue(bindRoot)?.toString()?.trim()
        val resolvedGateway = CloudWaterGateway.fromCode(hintedCode) ?: preferred
        val checked = checkStatus(c, resolvedGateway, code, deepDevPlat = false)
        // Re-commit canonical server device code (e.g. GDWater IMEI) or redirected gateway.
        if (resolvedGateway != preferred || checked.deviceCode != code) {
            try {
                postEnvelope(
                    "/ykt-mini/api/water/bindDev",
                    c,
                    JSONObject().put("gateway", resolvedGateway.code).put("devno", checked.deviceCode),
                    resolvedGateway
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: CampusSessionExpiredException) {
                throw e
            } catch (_: Exception) {
                // Non-fatal: device was already bound and verified above.
            }
        }
        CloudWaterBindOutcome(
            gateway = resolvedGateway,
            deviceCode = checked.deviceCode,
            deviceName = checked.deviceName,
            status = checked.status
        )
    }

    /** Reads live device online/work status for the bound cloud meter. */
    open suspend fun checkStatus(
        c: CampusConfig,
        gateway: CloudWaterGateway,
        deviceCode: String,
        deepDevPlat: Boolean = false
    ): CloudWaterCheckResult = withContext(Dispatchers.IO) {
        val cleanCode = CloudWaterProtocol.extractDeviceCode(deviceCode)
        when (gateway) {
            CloudWaterGateway.GD -> {
                val data = requireDataObject(
                    postEnvelope(
                        "/ykt-mini/api/water/gdwater/check",
                        c,
                        JSONObject().put("device_code", cleanCode),
                        gateway
                    )
                )
                val imei = runCatching {
                    CloudWaterProtocol.extractDeviceCode(data.jsonText("imei"))
                }.getOrElse { cleanCode }
                val name = firstDeviceName(data)
                val online = data.jsonText("onlinestate").trim() == "1"
                val work = data.jsonText("workstate").trim()
                val status = when {
                    !online -> CloudWaterStatus.OFFLINE
                    work == "0" -> CloudWaterStatus.FREE
                    work == "1" -> CloudWaterStatus.BUSY
                    else -> CloudWaterStatus.UNKNOWN
                }
                CloudWaterCheckResult(gateway, imei, name, status)
            }

            CloudWaterGateway.KBSA -> {
                val data = requireDataObject(
                    postEnvelope(
                        "/ykt-mini/api/water/kaswater/check",
                        c,
                        JSONObject().put("device_code", cleanCode),
                        gateway
                    )
                )
                val canonical = runCatching {
                    CloudWaterProtocol.extractDeviceCode(data.jsonText("device_code"))
                }.getOrElse { cleanCode }
                val name = firstDeviceName(data)
                val status = when (data.jsonText("device_status").trim()) {
                    "free" -> CloudWaterStatus.FREE
                    "busy" -> CloudWaterStatus.BUSY
                    "设备离线" -> CloudWaterStatus.OFFLINE
                    else -> CloudWaterStatus.UNKNOWN
                }
                CloudWaterCheckResult(gateway, canonical, name, status)
            }

            CloudWaterGateway.DEVPLAT -> {
                if (deepDevPlat) {
                    deepCheckDevPlat(c, cleanCode)
                } else {
                    val root = postEnvelope(
                        "/ykt-mini/api/water/devplat/getstatus",
                        c,
                        JSONObject().put("deviceId", cleanCode).put("factoryId", DEVPLAT_FACTORY_ID),
                        gateway
                    )
                    requireSuccess(root)
                    val codeVal = extractDataValue(root)?.toString()?.trim().orEmpty()
                    val status = mapDevPlatStatus(codeVal)
                    CloudWaterCheckResult(gateway, cleanCode, "", status)
                }
            }
        }
    }

    /** Sends remote open command and polls until the water meter confirms active state. */
    open suspend fun openWater(
        c: CampusConfig,
        gateway: CloudWaterGateway,
        deviceCode: String,
        onProgress: (String) -> Unit = {}
    ): CloudWaterCheckResult = withContext(Dispatchers.IO) {
        val cleanCode = CloudWaterProtocol.extractDeviceCode(deviceCode)
        when (gateway) {
            CloudWaterGateway.GD -> {
                onProgress("正在下发开水指令…")
                requireSuccess(
                    postEnvelope(
                        "/ykt-mini/api/water/gdwater/open",
                        c,
                        JSONObject().put("device_code", cleanCode),
                        gateway
                    )
                )
                var latest = CloudWaterCheckResult(gateway, cleanCode, "", CloudWaterStatus.FREE)
                for (attempt in 1..GD_POLL_ATTEMPTS) {
                    currentCoroutineContext().ensureActive()
                    onProgress("正在确认水表开启（$attempt/$GD_POLL_ATTEMPTS）…")
                    sleeper(GD_POLL_INTERVAL_MS)
                    latest = checkStatus(c, gateway, cleanCode)
                    if (latest.status == CloudWaterStatus.BUSY) return@withContext latest
                }
                error("水表启动确认超时，请刷新状态核对是否已出水")
            }

            CloudWaterGateway.KBSA -> {
                onProgress("正在启动水表…")
                requireSuccess(
                    postEnvelope(
                        "/ykt-mini/api/water/kaswater/open",
                        c,
                        JSONObject().put("device_code", cleanCode),
                        gateway
                    )
                )
                var freeRetries = 0
                for (attempt in 1..KBSA_POLL_ATTEMPTS) {
                    currentCoroutineContext().ensureActive()
                    onProgress("正在等待水表响应（$attempt/$KBSA_POLL_ATTEMPTS）…")
                    sleeper(KBSA_POLL_INTERVAL_MS)
                    val latest = checkStatus(c, gateway, cleanCode)
                    if (latest.status == CloudWaterStatus.BUSY) return@withContext latest
                    if (latest.status == CloudWaterStatus.FREE) {
                        freeRetries += 1
                        if (freeRetries > KBSA_MAX_REOPEN) {
                            error("水表启动超时，请稍后重试")
                        }
                        requireSuccess(
                            postEnvelope(
                                "/ykt-mini/api/water/kaswater/open",
                                c,
                                JSONObject().put("device_code", cleanCode),
                                gateway
                            )
                        )
                    }
                }
                error("水表启动超时，请刷新状态核对")
            }

            CloudWaterGateway.DEVPLAT -> {
                pollDevPlatBd(
                    c = c,
                    path = "/ykt-mini/api/water/devplat/bd/open",
                    deviceId = cleanCode,
                    progressPrefix = "正在启动水表",
                    onProgress = onProgress
                )
                CloudWaterCheckResult(gateway, cleanCode, "", CloudWaterStatus.BUSY)
            }
        }
    }

    /** Sends remote stop command and polls until the water meter confirms stopped/settled state. */
    open suspend fun closeWater(
        c: CampusConfig,
        gateway: CloudWaterGateway,
        deviceCode: String,
        onProgress: (String) -> Unit = {}
    ): CloudWaterCheckResult = withContext(Dispatchers.IO) {
        val cleanCode = CloudWaterProtocol.extractDeviceCode(deviceCode)
        when (gateway) {
            CloudWaterGateway.GD -> {
                onProgress("正在下发停水指令…")
                requireSuccess(
                    postEnvelope(
                        "/ykt-mini/api/water/gdwater/close",
                        c,
                        JSONObject().put("device_code", cleanCode),
                        gateway
                    )
                )
                val immediate = try {
                    checkStatus(c, gateway, cleanCode)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: CampusSessionExpiredException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (immediate?.status == CloudWaterStatus.FREE) return@withContext immediate
                for (attempt in 1..GD_POLL_ATTEMPTS) {
                    currentCoroutineContext().ensureActive()
                    onProgress("正在确认停水结算（$attempt/$GD_POLL_ATTEMPTS）…")
                    sleeper(GD_POLL_INTERVAL_MS)
                    val latest = checkStatus(c, gateway, cleanCode)
                    if (latest.status == CloudWaterStatus.FREE) return@withContext latest
                }
                error("停水状态确认超时，请确认现场已停水后刷新核对")
            }

            CloudWaterGateway.KBSA -> {
                onProgress("正在停止用水…")
                requireSuccess(
                    postEnvelope(
                        "/ykt-mini/api/water/kaswater/close",
                        c,
                        JSONObject().put("device_code", cleanCode),
                        gateway
                    )
                )
                var latest = checkStatus(c, gateway, cleanCode)
                if (latest.status == CloudWaterStatus.FREE) return@withContext latest
                for (attempt in 1..KBSA_CLOSE_POLL_ATTEMPTS) {
                    currentCoroutineContext().ensureActive()
                    onProgress("正在确认停水状态（$attempt/$KBSA_CLOSE_POLL_ATTEMPTS）…")
                    sleeper(KBSA_CLOSE_POLL_MS)
                    latest = checkStatus(c, gateway, cleanCode)
                    if (latest.status == CloudWaterStatus.FREE) return@withContext latest
                }
                latest
            }

            CloudWaterGateway.DEVPLAT -> {
                pollDevPlatBd(
                    c = c,
                    path = "/ykt-mini/api/water/devplat/bd/readTime",
                    deviceId = cleanCode,
                    progressPrefix = "正在读取用水时长",
                    onProgress = onProgress
                )
                pollDevPlatBd(
                    c = c,
                    path = "/ykt-mini/api/water/devplat/bd/close",
                    deviceId = cleanCode,
                    progressPrefix = "正在停水结算",
                    onProgress = onProgress
                )
                CloudWaterCheckResult(gateway, cleanCode, "", CloudWaterStatus.FREE)
            }
        }
    }

    internal suspend fun operateWithSessionRecovery(
        c: CampusConfig,
        gateway: CloudWaterGateway,
        deviceCode: String,
        close: Boolean,
        onProgress: (String) -> Unit,
        renew: suspend (CampusSessionExpiredException) -> CampusConfig
    ): CloudWaterCheckResult = try {
        if (close) closeWater(c, gateway, deviceCode, onProgress)
        else openWater(c, gateway, deviceCode, onProgress)
    } catch (expired: CampusSessionExpiredException) {
        // The gateway may have accepted the command before the session expired.
        onProgress("校园会话已过期，正在核对水表状态…")
        checkStatus(renew(expired), gateway, deviceCode)
    }

    private suspend fun deepCheckDevPlat(c: CampusConfig, deviceId: String): CloudWaterCheckResult {
        var recycle = false
        for (attempt in 1..DEVPLAT_POLL_ATTEMPTS) {
            currentCoroutineContext().ensureActive()
            val payload = JSONObject()
                .put("deviceId", deviceId)
                .put("factoryId", DEVPLAT_FACTORY_ID)
            if (recycle) payload.put("recycle", 1)
            val root = postEnvelope("/ykt-mini/api/water/devplat/bd/check", c, payload, CloudWaterGateway.DEVPLAT)
            val code = envelopeCode(root)
            if (code != "0") {
                val msg = envelopeMessage(root)
                if (msg.contains("下发读取上次用水信息")) {
                    pollDevPlatBd(
                        c = c,
                        path = "/ykt-mini/api/water/devplat/bd/getLastWaterInfo",
                        deviceId = deviceId,
                        progressPrefix = "正在同步上次用水信息",
                        onProgress = {}
                    )
                    return checkStatus(c, CloudWaterGateway.DEVPLAT, deviceId, deepDevPlat = false)
                }
                throw CampusServiceRejectedException(code.ifEmpty { "-1" }, msg)
            }
            val data = extractDataValue(root) as? JSONObject ?: error("设备状态数据格式异常")
            if (data.jsonText("searchState").trim() == "2") {
                val st = data.jsonText("status").trim()
                if (st == "4") {
                    pollDevPlatBd(
                        c = c,
                        path = "/ykt-mini/api/water/devplat/bd/getLastWaterInfo",
                        deviceId = deviceId,
                        progressPrefix = "正在同步上次用水信息",
                        onProgress = {}
                    )
                    return checkStatus(c, CloudWaterGateway.DEVPLAT, deviceId, deepDevPlat = false)
                }
                return CloudWaterCheckResult(CloudWaterGateway.DEVPLAT, deviceId, "", mapDevPlatStatus(st))
            }
            recycle = true
            sleeper(DEVPLAT_POLL_INTERVAL_MS)
        }
        error("查询设备状态超时，请稍后重试")
    }

    private suspend fun pollDevPlatBd(
        c: CampusConfig,
        path: String,
        deviceId: String,
        progressPrefix: String,
        onProgress: (String) -> Unit
    ): JSONObject {
        var recycle = false
        for (attempt in 1..DEVPLAT_POLL_ATTEMPTS) {
            currentCoroutineContext().ensureActive()
            onProgress("$progressPrefix（$attempt/$DEVPLAT_POLL_ATTEMPTS）…")
            val payload = JSONObject()
                .put("deviceId", deviceId)
                .put("factoryId", DEVPLAT_FACTORY_ID)
            if (recycle) payload.put("recycle", 1)
            val root = postEnvelope(path, c, payload, CloudWaterGateway.DEVPLAT)
            requireSuccess(root)
            val data = extractDataValue(root) as? JSONObject ?: error("设备响应格式异常")
            if (data.jsonText("searchState").trim() == "2") {
                return data
            }
            recycle = true
            sleeper(DEVPLAT_POLL_INTERVAL_MS)
        }
        error("${progressPrefix}超时，请稍后重试")
    }

    private suspend fun postEnvelope(
        path: String,
        c: CampusConfig,
        payload: JSONObject,
        gateway: CloudWaterGateway
    ): JSONObject {
        currentCoroutineContext().ensureActive()
        validateConfig(c)
        require(path in ALLOWED_PATHS) { "不支持的云端水控接口" }
        val body = JSONObject(payload.toString())
        if (!body.has("syscustid")) body.put("syscustid", c.syscustid)
        if (!body.has("custid")) body.put("custid", c.custid)
        body.put("acc_token", c.token)
        if (c.timestamp.isNotBlank()) body.put("timestamp", c.timestamp)

        val root = requester?.let { fn ->
            val resp = fn(path, body, gateway)
            currentCoroutineContext().ensureActive()
            resp
        } ?: executeHttpPost(path, c, body, gateway)

        if (envelopeCode(root) == "-1") {
            throw CampusSessionExpiredException("校园登录已失效，请重新登录")
        }
        return root
    }

    private suspend fun executeHttpPost(
        path: String,
        c: CampusConfig,
        body: JSONObject,
        gateway: CloudWaterGateway
    ): JSONObject {
        val conn = (URL("https://${SchoolEndpoints.ECYKT_HOST}$path").openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = 18_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Origin", "https://${SchoolEndpoints.ECYKT_HOST}")
            setRequestProperty("acc_token", c.token)
            setRequestProperty("User-Agent", c.userAgent.ifBlank { SchoolEndpoints.DEFAULT_USER_AGENT })
            setRequestProperty("Referer", "https://${SchoolEndpoints.ECYKT_HOST}${gateway.refererPath}")
            doOutput = true
        }
        return try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode in listOf(401, 403)) throw IOException("校园服务暂时拒绝访问")
            require(conn.responseCode == 200) { "校园水控服务暂时无法连接" }
            val rawBytes = conn.inputStream.use { readLimited(it, 1_048_576) }
            currentCoroutineContext().ensureActive()
            JSONObject(rawBytes.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    private fun requireSuccess(root: JSONObject) {
        val code = envelopeCode(root)
        if (code != "0") {
            throw CampusServiceRejectedException(code.ifEmpty { "-1" }, envelopeMessage(root))
        }
    }

    private fun requireDataObject(root: JSONObject): JSONObject {
        requireSuccess(root)
        return extractDataValue(root) as? JSONObject ?: error("云端水控返回数据格式异常")
    }

    private fun extractDataValue(root: JSONObject): Any? {
        val value = root.opt("data")?.takeUnless { it == JSONObject.NULL } ?: return null
        return if (value is String) {
            val trimmed = value.trim()
            when {
                trimmed.startsWith("{") -> JSONObject(trimmed)
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> value
            }
        } else {
            value
        }
    }

    private fun envelopeCode(root: JSONObject): String = when (val raw = root.opt("code")) {
        is Number -> raw.toLong().toString()
        is String -> raw.trim()
        else -> ""
    }

    private fun envelopeMessage(root: JSONObject): String =
        root.jsonText("msg").ifBlank { root.jsonText("message") }.ifBlank { "云端水控服务暂时无法处理请求" }

    private fun firstDeviceName(data: JSONObject): String =
        data.jsonText("devname").trim()
            .ifBlank { data.jsonText("name").trim() }
            .ifBlank { data.jsonText("devicename").trim() }
            .filterNot(Char::isISOControl)
            .take(64)

    private fun mapDevPlatStatus(raw: String): CloudWaterStatus = when (raw) {
        "1" -> CloudWaterStatus.FREE
        "2" -> CloudWaterStatus.BUSY
        "3" -> CloudWaterStatus.DEVICE_BUSY
        else -> CloudWaterStatus.UNKNOWN
    }

    private fun validateConfig(c: CampusConfig) {
        require(
            c.configured && c.custid.isNotBlank() &&
                listOf(c.syscustid, c.token, c.areaCode, c.custid, c.userAgent).all {
                    it.length <= 8192 && it.none(Char::isISOControl)
                }
        ) { "请先登录学校账号并绑定校园卡" }
    }

    private fun readLimited(input: java.io.InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            require(out.size() + n <= limit) { "response too large" }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    companion object {
        private const val DEVPLAT_FACTORY_ID = 1
        private const val GD_POLL_ATTEMPTS = 10
        private const val GD_POLL_INTERVAL_MS = 3_000L
        private const val KBSA_POLL_ATTEMPTS = 10
        private const val KBSA_POLL_INTERVAL_MS = 3_000L
        private const val KBSA_MAX_REOPEN = 5
        private const val KBSA_CLOSE_POLL_ATTEMPTS = 5
        private const val KBSA_CLOSE_POLL_MS = 2_000L
        private const val DEVPLAT_POLL_ATTEMPTS = 40
        private const val DEVPLAT_POLL_INTERVAL_MS = 1_500L

        internal val ALLOWED_PATHS = setOf(
            "/ykt-mini/api/water/getCustDevBind",
            "/ykt-mini/api/water/bindDev",
            "/ykt-mini/api/water/gdwater/getWaterMoney",
            "/ykt-mini/api/water/gdwater/check",
            "/ykt-mini/api/water/gdwater/open",
            "/ykt-mini/api/water/gdwater/close",
            "/ykt-mini/api/water/kaswater/getWaterMoney",
            "/ykt-mini/api/water/kaswater/check",
            "/ykt-mini/api/water/kaswater/open",
            "/ykt-mini/api/water/kaswater/close",
            "/ykt-mini/api/water/devplat/getWaterMoney",
            "/ykt-mini/api/water/devplat/getstatus",
            "/ykt-mini/api/water/devplat/bd/check",
            "/ykt-mini/api/water/devplat/bd/open",
            "/ykt-mini/api/water/devplat/bd/close",
            "/ykt-mini/api/water/devplat/bd/readTime",
            "/ykt-mini/api/water/devplat/bd/getLastWaterInfo",
            "/ykt-mini/api/sign/wxschoolsign/getstatus",
            "/ykt-mini/api/sign/wxschoolsign/errOrder",
            "/ykt-mini/scanpay/getUserBalance"
        )
    }
}
