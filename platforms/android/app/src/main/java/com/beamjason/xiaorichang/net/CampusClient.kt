package com.beamjason.xiaorichang.net

import com.beamjason.xiaorichang.core.AmmeterProtocol
import com.beamjason.xiaorichang.core.WaterProtocol
import com.beamjason.xiaorichang.core.secureRandomWaterSuffix
import com.beamjason.xiaorichang.data.CardRecord
import com.beamjason.xiaorichang.data.CardRecordPage
import com.beamjason.xiaorichang.data.parseYuanToFen
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

data class CampusConfig(val syscustid:String = "", val token:String = "", val areaCode:String = "", val custid:String = "",
                        val timestamp:String = "", val userAgent:String = "", val dorm:String = "",
                        val buildingId:String = "", val meterId:String = "", val campusVersion:String = "v1.1.55",
                        val portalDormAddress:String="", val cardUnionId:String="", val bleMeterName:String="") {
    val configured get() = listOf(syscustid,token,areaCode).all { it.isNotBlank() }
    val isBleAmmeter get() = buildingId == AmmeterProtocol.BLE_BUILDING_ID
    val owner get() = java.security.MessageDigest.getInstance("SHA-256").digest("$syscustid|$areaCode".toByteArray()).joinToString("") { "%02x".format(it) }
    val cardOwner get() = java.security.MessageDigest.getInstance("SHA-256").digest("$syscustid|$areaCode|$custid|$cardUnionId".toByteArray()).joinToString("") { "%02x".format(it) }
    fun sameCardSession(other:CampusConfig) = syscustid==other.syscustid && areaCode==other.areaCode && custid==other.custid && cardUnionId==other.cardUnionId && token==other.token
    // A meter selection is independent from the in-flight hot-water setup.
    fun sameDormSession(other:CampusConfig) = sameCardSession(other) && timestamp==other.timestamp && userAgent==other.userAgent &&
        campusVersion==other.campusVersion && portalDormAddress==other.portalDormAddress && dorm==other.dorm
}
data class Option(val id:String,val name:String)
data class DormWater(val machineId:String,val name:String,val bleName:String)
data class HotWaterProfile(val secret:String,val sid:String,val bleName:String,val typeId:Int,val version:Int,val access:WaterAccessSession?=null)
data class DormIdentity(val studentId:String,val schoolId:String)
data class PowerMeter(val id:String,val room:String,val remaining:String,val balance:String,val yesterday:String?,val meterAt:String) {
    fun json() = JSONObject().put("id",id).put("room",room).put("remaining",remaining).put("balance",balance).put("yesterday",yesterday).put("meterAt",meterAt)
    companion object {
        fun read(j:JSONObject) = PowerMeter(j.getString("id"),j.getString("room"),j.getString("remaining"),j.getString("balance"),
            j.optString("yesterday").takeUnless { it.isNullOrBlank() || it=="null" },j.optString("meterAt"))
    }
}
data class ShowerBalanceRead(val balance:String, val freshCustId:String? = null)

internal fun applyVerifiedShowerCustId(current:CampusConfig, started:CampusConfig, freshCustId:String?):CampusConfig {
    check(current.sameCardSession(started)) { "学校账号已变化，请重新核对后再开始洗澡" }
    val validFresh=freshCustId?.takeIf { it.isNotBlank() && it.length<=8192 && it.none(Char::isISOControl) }
    return if(validFresh!=null && current.cardUnionId.isNotBlank() && validFresh!=current.custid) current.copy(custid=validFresh) else current
}

data class CampusWebSession(val state:JSONObject,val cardId:String,val ownerId:String,val userAgent:String) {
    fun url(power:Boolean) = if(power) "https://ecykt.gdbtu.edu.cn/ykt-mini/api/electricnew/getPowerUrl?custid=${WaterProtocol.encodeForm(cardId)}&syscustid=${WaterProtocol.encodeForm(ownerId)}"
        else "https://ecykt.gdbtu.edu.cn/ykt-view/recharge?isbind=1"
}

open class CampusClient(private val schoolReader:(suspend (String,JSONObject)->Any)?=null) {
    open suspend fun exchangeTicket(
        ticket: String,
        areaCode: String = SchoolEndpoints.DEFAULT_AREACODE,
        userAgent: String = SchoolEndpoints.DEFAULT_USER_AGENT,
        previous: CampusConfig? = null
    ): CampusConfig = withContext(Dispatchers.IO) {
        require(ticket.isNotBlank() && areaCode.isNotBlank()) { "校园卡票据无效" }
        val resolvedArea = areaCode.trim()
        require(resolvedArea.matches(Regex("[A-Za-z0-9_-]{1,32}"))) { "校园区域标识无效" }
        val resolvedUa = userAgent.ifBlank { SchoolEndpoints.DEFAULT_USER_AGENT }
        val login = postWithoutSession(
            path = "/ykt-mini/verify/csalogintoken/${WaterProtocol.encodeForm(resolvedArea)}",
            payload = JSONObject().put("ticket", ticket),
            userAgent = resolvedUa
        ) as? JSONObject ?: error("校园卡登录响应格式异常")
        val isBind = login.jsonText("isbind").trim()
        if (isBind != "1") {
            throw CampusServiceRejectedException("notBound", "请先在学校官方页面绑定校园卡")
        }
        val syscustid = login.jsonText("syscustid").trim()
        val token = login.jsonText("token").trim()
        require(syscustid.isNotBlank() && token.isNotBlank()) { "校园卡登录响应缺失身份字段" }

        val draft = CampusConfig(
            syscustid = syscustid,
            token = token,
            areaCode = resolvedArea,
            timestamp = login.jsonText("timestamp").trim().ifBlank { previous?.timestamp.orEmpty() },
            userAgent = resolvedUa,
            campusVersion = previous?.campusVersion?.ifBlank { SchoolEndpoints.ECYKT_VERSION } ?: SchoolEndpoints.ECYKT_VERSION
        )
        val cards = call(
            "/ykt-mini/api/customer/getSysBindCustInfo",
            draft,
            JSONObject()
                .put("areacode", draft.areaCode)
                .put("version", draft.campusVersion)
                .put("appid", SchoolEndpoints.ECYKT_APP_ID)
        ) as? JSONArray ?: error("校园卡列表格式异常")
        val list = (0 until cards.length()).map { cards.getJSONObject(it) }
        val preferredUnion = previous?.cardUnionId?.takeIf { it.isNotBlank() }
        val card = (preferredUnion?.let { uid -> list.firstOrNull { it.jsonText("custunionid").trim() == uid } })
            ?: list.firstOrNull()
            ?: throw CampusServiceRejectedException("noCard", "这个账号还没有绑定校园卡")
        val custid = card.jsonText("custid").trim()
        val cardOwner = card.jsonText("syscustid").trim()
        require(custid.isNotBlank() && custid.length <= 8192 && custid.none(Char::isISOControl)) { "校园卡编号缺失" }
        require(cardOwner.isEmpty() || cardOwner == syscustid) { "校园卡账号不匹配，请重新登录" }
        val unionId = card.jsonText("custunionid").trim()
        require(unionId.length <= 8192 && unionId.none(Char::isISOControl)) { "校园卡标识异常" }
        val sameCard = previous != null && preferredUnion != null && unionId == preferredUnion
        draft.copy(
            custid = custid,
            cardUnionId = unionId,
            dorm = if (sameCard) previous?.dorm.orEmpty() else "",
            buildingId = if (sameCard) previous?.buildingId.orEmpty() else "",
            meterId = if (sameCard) previous?.meterId.orEmpty() else "",
            portalDormAddress = if (sameCard) previous?.portalDormAddress.orEmpty() else "",
            bleMeterName = if (sameCard) previous?.bleMeterName.orEmpty() else ""
        )
    }

    suspend fun webSession(c:CampusConfig):CampusWebSession = withContext(Dispatchers.IO) {
        val login=call("/ykt-mini/api/customer/loginBySysId",c,JSONObject().put("areacode",c.areaCode)
            .put("version",c.campusVersion).put("appid","wx7077a0b57d156efe").put("redirect","/recharge?isbind=1")) as? JSONObject ?: error("学校身份格式异常")
        require(login.optString("isbind")=="1" && login.optString("syscustid").isNotBlank()) { "请先在学校官方页面绑定校园卡" }
        val cards=call("/ykt-mini/api/customer/getSysBindCustInfo",c,JSONObject().put("areacode",c.areaCode)
            .put("version",c.campusVersion).put("appid","wx7077a0b57d156efe")) as? JSONArray ?: error("校园卡列表格式异常")
        val list=(0 until cards.length()).map { cards.getJSONObject(it) }
        val card=(if(c.cardUnionId.isNotBlank()) list.singleOrNull { it.optString("custunionid")==c.cardUnionId } else null)
            ?: list.singleOrNull { it.optString("custid")==c.custid }
            ?: list.singleOrNull()
            ?: error("请在学校页面确认要使用的校园卡")
        val owner=login.getString("syscustid"); val id=card.optString("custid")
        require(id.isNotBlank() && (!card.has("syscustid") || card.optString("syscustid")==owner)) { "校园卡账号不匹配，请重新登录" }
        if(!login.has("timestamp") && c.timestamp.isNotBlank()) login.put("timestamp",c.timestamp)
        CampusWebSession(JSONObject().put("logintoken",c.token).put("loginInfo",login).put("schoolid",c.areaCode).put("custInfo",card).put("custid",id),id,owner,c.userAgent)
    }

    suspend fun powerBuildings(c:CampusConfig,parent:String?=null):List<Option> = withContext(Dispatchers.IO) {
        val payload=JSONObject().put("server","/api/getBuildingInfo").put("areacode",c.areaCode)
        if(parent!=null) payload.put("buildingID",parent)
        val rows=call("/ykt-mini/api/electricnew/service",c,payload,true) as? JSONArray ?: error("电表位置列表格式异常")
        require(rows.length()<=10000)
        (0 until rows.length()).map { rows.getJSONObject(it).let { row -> Option(row.getString("buildingID"),row.getString("buildingName")) } }
            .also { list -> require(list.all { it.id.isNotBlank() && it.name.isNotBlank() } && list.map { it.id }.distinct().size==list.size) }
    }
    suspend fun powerMeters(c:CampusConfig,building:String):List<PowerMeter> = withContext(Dispatchers.IO) {
        require(building.isNotBlank())
        val rows=call("/ykt-mini/api/electricnew/service",c,JSONObject().put("server","/api/getMeterStatus").put("areacode",c.areaCode).put("buildingID",building),true) as? JSONArray ?: error("电表列表格式异常")
        require(rows.length()<=100)
        (0 until rows.length()).map { rows.getJSONObject(it).let { row -> PowerMeter(row.getString("comAddress"),row.getString("piplineName"),
            amount(row.opt("remaining")),amount(row.opt("leftMoney")),runCatching { amount(row.opt("preUseDay")) }.getOrNull(),row.optString("updateDateTime").take(80)) } }
            .also { list -> require(list.map { it.id }.distinct().size==list.size) }
    }
    suspend fun electricity(c:CampusConfig):PowerMeter {
        val list=powerMeters(c,c.buildingId)
        return if(c.meterId.isNotBlank()) list.singleOrNull { it.id==c.meterId } ?: error("绑定电表已变化，请重新选择")
        else list.singleOrNull() ?: error("请先选择自己的宿舍电表")
    }
    suspend fun balance(c: CampusConfig): String = withContext(Dispatchers.IO) {
        validate(c)
        var balanceId = c.syscustid
        val login=try { call("/ykt-mini/api/customer/loginBySysId", c, JSONObject()
            .put("areacode", c.areaCode).put("version", c.campusVersion)
            .put("appid", "wx7077a0b57d156efe").put("redirect", "/recharge?isbind=1")) as? JSONObject
        } catch(e:CancellationException){throw e}
          catch(e:CampusSessionExpiredException){throw e}
          catch(_:Exception){null}
        currentCoroutineContext().ensureActive()
        login?.optString("syscustid")?.takeIf {it.isNotBlank()}?.let {balanceId=it}
        var cardId = c.custid
        if (cardId.isBlank()) {
            val cards = call("/ykt-mini/api/customer/getSysBindCustInfo", c,
                JSONObject().put("areacode", c.areaCode).put("version", c.campusVersion).put("appid", "wx7077a0b57d156efe")) as? JSONArray
                ?: error("校园卡列表格式异常")
            require(cards.length() == 1) { "绑定校园卡不唯一，请先在学校官方页面核对" }
            cardId = cards.getJSONObject(0).optString("custid")
        }
        val data = call("/ykt-mini/scanpay/getUserBalance", c,
            JSONObject().put("syscustid",balanceId).put("custid",cardId))
        balanceText(data)
    }

    /** Hot-water starts wait for liveness and balance in parallel, never the home's other reads. */
    suspend fun showerBalance(c:CampusConfig):String = showerBalanceRead(c).balance

    suspend fun showerBalanceRead(c:CampusConfig):ShowerBalanceRead = withContext(Dispatchers.IO) {
        validate(c)
        if(c.custid.isBlank()) return@withContext ShowerBalanceRead(balance(c))
        coroutineScope {
            val cards=async { call("/ykt-mini/api/customer/getSysBindCustInfo",c,
                JSONObject().put("areacode",c.areaCode).put("version",c.campusVersion).put("appid","wx7077a0b57d156efe")) as? JSONArray
                ?: error("校园卡列表格式异常") }
            val data=async {
                try { Result.success(call("/ykt-mini/scanpay/getUserBalance",c,JSONObject().put("syscustid",c.syscustid).put("custid",c.custid))) }
                catch(e:CancellationException) { throw e }
                catch(e:Exception) { Result.failure(e) }
            }
            val rows=cards.await(); val list=(0 until rows.length()).map { rows.getJSONObject(it) }
            val card=if(c.cardUnionId.isNotBlank()) {
                list.singleOrNull { it.optString("custunionid")==c.cardUnionId }
            } else {
                list.singleOrNull { it.optString("custid")==c.custid }
            } ?: error("校园卡已变化，请重新登录并核对后再开始洗澡")
            require(!card.has("syscustid") || card.optString("syscustid")==c.syscustid) { "校园卡账号不匹配，请重新登录" }
            val initial=data.await()
            val freshCustId=card.optString("custid")
            val raw=initial.getOrElse { failure ->
                if(freshCustId.isNotBlank() && freshCustId!=c.custid) {
                    call("/ykt-mini/scanpay/getUserBalance",c,JSONObject().put("syscustid",c.syscustid).put("custid",freshCustId))
                } else throw failure
            }
            val reusableCustId=freshCustId.takeIf { it.isNotBlank() && it!=c.custid && c.cardUnionId.isNotBlank() }
            ShowerBalanceRead(balanceText(raw), reusableCustId)
        }
    }

    /**
     * 通过 `getSysBindCustInfo` 验证校园登录会话有效并解析当前有效 custid
     * （`card/getRecordList` 在会话失效时可能静默返回空）。
     */
    suspend fun resolveActiveCardId(c: CampusConfig): String = withContext(Dispatchers.IO) {
        validate(c)
        val cards = call(
            "/ykt-mini/api/customer/getSysBindCustInfo",
            c,
            JSONObject().put("areacode", c.areaCode).put("version", c.campusVersion)
                .put("appid", "wx7077a0b57d156efe")
        ) as? JSONArray ?: error("校园卡列表格式异常")
        val list = (0 until cards.length()).map { cards.getJSONObject(it) }
        val card = (if (c.cardUnionId.isNotBlank()) list.singleOrNull { scalarText(it.opt("custunionid")) == c.cardUnionId } else null)
            ?: list.singleOrNull { scalarText(it.opt("custid")) == c.custid }
            ?: list.singleOrNull()
            ?: error("请在学校页面确认要使用的校园卡")
        val id = scalarText(card.opt("custid")).orEmpty()
        val owner = scalarText(card.opt("syscustid"))
        require(id.isNotBlank() && (owner == null || owner == c.syscustid)) {
            "校园卡账号不匹配，请重新登录"
        }
        id
    }

    /**
     * 只读读取校园卡流水一页（`/ykt-mini/card/getRecordList`），日期格式 `yyyyMMdd`。
     */
    suspend fun cardRecords(
        c: CampusConfig,
        custid: String,
        begin: String,
        end: String,
        page: Int = 1,
        pageSize: Int = 50
    ): CardRecordPage = withContext(Dispatchers.IO) {
        validate(c)
        require(custid.isNotBlank() && custid.length <= 8192 && custid.none(Char::isISOControl)) { "校园卡标识无效" }
        require(begin.matches(Regex("[0-9]{8}")) && end.matches(Regex("[0-9]{8}"))) { "查询日期格式无效" }
        require(page >= 1 && pageSize in 1..100) { "分页参数无效" }
        val payload = JSONObject()
            .put("custid", custid)
            .put("begin", begin)
            .put("end", end)
            .put("datetype", 1)
            .put("pageNum", page)
            .put("pageSize", pageSize)
            .put("dcflag", "")
            .put("address", "")
        val data = call("/ykt-mini/card/getRecordList", c, payload) as? JSONObject
            ?: error("消费记录格式异常")
        val rowsArr = data.optJSONArray("rows") ?: error("消费记录缺少 rows 字段")
        require(rowsArr.length() <= 500) { "消费记录数量异常" }
        val rows = (0 until rowsArr.length()).map { i ->
            val row = rowsArr.getJSONObject(i)
            val amountRaw = scalarText(row.opt("amount")) ?: error("消费记录金额缺失")
            val amountFen = parseYuanToFen(amountRaw)
            val balanceFen = scalarText(row.opt("balance"))?.let { runCatching { parseYuanToFen(it) }.getOrNull() }
            val date = scalarText(row.opt("transdate")) ?: scalarText(row.opt("accdate")) ?: ""
            val time = scalarText(row.opt("transtime")) ?: scalarText(row.opt("acctime")) ?: ""
            val title = scalarText(row.opt("transname")) ?: ""
            val direction = scalarText(row.opt("dcflag"))
            val voucher = parseVoucher(row.opt("voucherno"))
            CardRecord(date, time, title, amountFen, balanceFen, direction, voucher)
        }
        val total = when (val t = data.opt("total")) {
            is Int -> t
            is Long -> t.toInt()
            is String -> t.trim().toIntOrNull()
            else -> null
        }
        CardRecordPage(total, rows)
    }

    private fun scalarText(value: Any?): String? = when (value) {
        null, JSONObject.NULL -> null
        is String -> value
        is Number -> value.toString()
        else -> null
    }

    private fun parseVoucher(value: Any?): String? = when (value) {
        is String -> value.takeIf { it.isNotEmpty() }
        is Int -> value.toString()
        is Long -> value.toString()
        else -> null
    }

    private fun balanceText(data:Any):String {
        val amount=if(data is JSONObject)data.opt("balance") else data
        val text=when(amount) { is Number -> amount.toString(); is String -> amount.trim(); else -> error("校园卡余额格式异常") }
        require(text.matches(Regex("[+-]?[0-9]+(\\.[0-9]+)?")))
        return text
    }

    open suspend fun readDormIdentity(c: CampusConfig, profile: HotWaterProfile): DormIdentity = withContext(Dispatchers.IO) {
        profile.access?.let{it.validate();require(it.campusOwner==c.waterAccessOwner());return@withContext DormIdentity(it.studentId,it.schoolId)}
        validate(c); validate(profile)
        val body = JSONObject().put("syscustid",c.syscustid).put("custid",c.custid)
            .put("acc_token",c.token).put("timestamp",c.timestamp)
        val app = call("/ykt-mini/api/customer/getSignData",c,body) as? JSONObject ?: error("学校身份交接格式异常")
        val own = app.opt("appdata").let { if (it is String) JSONObject(it) else it as? JSONObject }
            ?: error("学校身份数据为空")
        val fields = linkedMapOf("schoolid" to DEFAULT_WATER_SCHOOL_ID)
        listOf("vsuppid","appid","userId","deptId","username","phone").forEach { k ->
            val value=own.optString(k); require(value.isNotBlank() && value.length <= 2048); fields[k]=value
        }
        fields["random"] = secureRandomWaterSuffix()
        val data = signed("/AECC/GDBusinessSchool/getUserMsg",fields,profile,requestType=true).optJSONObject("Data")
            ?: error("热水平台未返回本人信息")
        val student=data.optString("studentid"); val school=data.opt("schoolid")?.toString().orEmpty()
        require(student.isNotBlank() && school.isNotBlank()); DormIdentity(student,school)
    }

    open suspend fun dormOptions(parent:String, rooms:Boolean, profile:HotWaterProfile):List<Option> = withContext(Dispatchers.IO) {
        profile.access?.let{a->
            val rows=WaterAccessClient.call("options",a,JSONObject().put("parent",parent)).getJSONArray("options");require(rows.length()<=1000)
            return@withContext (0 until rows.length()).map{val r=rows.getJSONObject(it);Option(r.getString("id"),r.getString("name")).also{o->require(o.id.length<=1024 && o.name.length<=128)}}
        }
        validate(profile)
        val path=if(rooms) "/zk_areainfo_api/areaInfo/getAreaForRoomApplests" else "/zk_areainfo_api/areaInfo/getAreaInfoForApplests"
        val list=signed(path,linkedMapOf("id" to parent),profile).optJSONArray("data") ?: error("宿舍列表为空")
        require(list.length() <= 1000)
        val out=(0 until list.length()).map { i ->
            val row=list.getJSONObject(i); Option(row.opt("id")?.toString().orEmpty(),row.optString("name")).also {
                require(it.id.isNotBlank() && it.name.isNotBlank() && it.name.length <= 128)
            }
        }
        require(out.map{it.id}.toSet().size==out.size); out
    }

    open suspend fun waterMachines(room:String,school:String,profile:HotWaterProfile):List<DormWater> = withContext(Dispatchers.IO) {
        profile.access?.let{a->
            require(a.schoolId==school)
            val rows=WaterAccessClient.call("machines",a,JSONObject().put("room",room)).getJSONArray("machines");require(rows.length()<=100)
            return@withContext (0 until rows.length()).map{val r=rows.getJSONObject(it);val id=r.getString("id");require(WaterProtocol.decodeHex(id)?.size==4);DormWater(id,r.getString("name"),r.getString("mac"))}
        }
        val data=signed("/ZK_BSRS/bathe/getMachineMacAddress",linkedMapOf("typeId" to profile.typeId.toString(),"schoolId" to school,"roomId" to room),profile)
            .optJSONObject("data")?.optJSONArray("objList") ?: error("寝室水控列表为空")
        require(data.length() <= 100)
        (0 until data.length()).map { i ->
            val row=data.getJSONObject(i); val id=row.optString("machineId"); val name=row.optString("machineName"); val ble=row.optString("Mac")
            require(WaterProtocol.decodeHex(id)?.size == 4 && name.isNotBlank() && ble.isNotBlank())
            DormWater(id.uppercase(),name,ble)
        }
    }

    private suspend fun postWithoutSession(path:String, payload:JSONObject, userAgent:String):Any {
        currentCoroutineContext().ensureActive()
        schoolReader?.let { reader ->
            val value = reader(path, payload)
            currentCoroutineContext().ensureActive()
            return value
        }
        val conn=(URL("https://ecykt.gdbtu.edu.cn$path").openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects=false; requestMethod="POST"; connectTimeout=12000; readTimeout=18000
            setRequestProperty("Content-Type","application/json"); setRequestProperty("Accept","application/json")
            setRequestProperty("Origin","https://ecykt.gdbtu.edu.cn")
            setRequestProperty("User-Agent",userAgent.ifBlank{SchoolEndpoints.DEFAULT_USER_AGENT})
            doOutput=true
        }
        return try {
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            if(conn.responseCode in listOf(401,403)) throw java.io.IOException("校园服务暂时拒绝访问")
            require(conn.responseCode==200) { "校园服务暂时无法连接" }
            val body=conn.inputStream.use { it.readLimited(1_048_576) }
            currentCoroutineContext().ensureActive()
            parseCampusEnvelope(JSONObject(body.toString(Charsets.UTF_8)), validating = false)
        } catch(e:Exception){currentCoroutineContext().ensureActive();throw e}
          finally { conn.disconnect() }
    }

    private suspend fun call(path:String,c:CampusConfig,payload:JSONObject,power:Boolean=false):Any {
        currentCoroutineContext().ensureActive()
        validate(c)
        val allowed=setOf("/ykt-mini/api/customer/getSignData","/ykt-mini/api/customer/loginBySysId",
            "/ykt-mini/api/customer/getSysBindCustInfo","/ykt-mini/scanpay/getUserBalance",
            "/ykt-mini/api/electricnew/service","/ykt-mini/card/getRecordList")
        require(path in allowed)
        if(!payload.has("syscustid")) payload.put("syscustid",c.syscustid)
        payload.put("acc_token",c.token)
        if(c.timestamp.isNotBlank()) payload.put("timestamp",c.timestamp)
        schoolReader?.let {reader->
            val value=reader(path,payload)
            currentCoroutineContext().ensureActive()
            return value
        }
        val conn=(URL("https://ecykt.gdbtu.edu.cn$path").openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects=false; requestMethod="POST"; connectTimeout=12000; readTimeout=18000
            setRequestProperty("Content-Type","application/json"); setRequestProperty("Accept","application/json")
            setRequestProperty("Origin","https://ecykt.gdbtu.edu.cn"); setRequestProperty("acc_token",c.token)
            setRequestProperty("User-Agent",c.userAgent.ifBlank{"Mozilla/5.0"})
            setRequestProperty("Referer",if(power) "https://ecykt.gdbtu.edu.cn/ykt-view/powernew?interfaceName=powernew_${WaterProtocol.encodeForm(c.areaCode)}&isbind=1" else "https://ecykt.gdbtu.edu.cn/ykt-view/recharge?isbind=1"); doOutput=true
        }
        return try {
            conn.outputStream.use { it.write(payload.toString().toByteArray()) }
            if(conn.responseCode in listOf(401,403)) throw java.io.IOException("校园服务暂时拒绝访问")
            require(conn.responseCode==200) { "校园服务暂时无法连接" }
            val body=conn.inputStream.use { it.readLimited(1_048_576) }
            currentCoroutineContext().ensureActive()
            parseCampusEnvelope(JSONObject(body.toString(Charsets.UTF_8)), validating = path in VALIDATING_PATHS)
        } catch(e:Exception){currentCoroutineContext().ensureActive();throw e}
          finally { conn.disconnect() }
    }

    private fun signed(path:String,fields:Map<String,String>,p:HotWaterProfile,requestType:Boolean=false):JSONObject {
        val allowed=setOf("/AECC/GDBusinessSchool/getUserMsg","/zk_areainfo_api/areaInfo/getAreaInfoForApplests",
            "/zk_areainfo_api/areaInfo/getAreaForRoomApplests","/ZK_BSRS/bathe/getMachineMacAddress")
        require(path in allowed)
        val wxcode=buildSignedWaterCode(fields)
        val q=linkedMapOf("wxcode" to wxcode,"sign" to WaterProtocol.signature(p.secret,wxcode),"sid" to p.sid)
        if(requestType) q["requestType"]="1"
        val encoded=q.entries.joinToString("&"){ "${WaterProtocol.encodeForm(it.key)}=${WaterProtocol.encodeForm(it.value)}" }
        val conn=(URL("https://isv.lxt6.cn$path?$encoded").openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects=false; connectTimeout=20000; readTimeout=25000
        }
        return try {
            require(conn.responseCode==200) { "热水服务暂时无法连接" }
            val raw=org.json.JSONTokener(conn.inputStream.use{it.readLimited(1_048_576)}.toString(Charsets.UTF_8)).nextValue()
            val root=if(raw is String) JSONObject(raw) else raw as? JSONObject ?: error("热水平台响应格式异常")
            require(root.optInt("code",root.optInt("Code",-1))==0) { "热水服务未确认身份" }
            root
        } finally { conn.disconnect() }
    }

    private fun parseCampusEnvelope(root:JSONObject, validating:Boolean):Any {
        val code=when(val raw=root.opt("code")) {
            is Number -> raw.toLong().toString()
            is String -> raw.trim()
            else -> ""
        }
        if(code!="0") {
            if(validating && code=="-1") throw CampusSessionExpiredException("校园登录已失效，请重新登录")
            val detail=root.jsonText("msg").ifBlank { root.jsonText("message") }.ifBlank { "校园服务暂时无法处理请求" }
            throw CampusServiceRejectedException(code.ifEmpty { "-1" }, detail)
        }
        val value=root.opt("data")?.takeUnless { it==JSONObject.NULL } ?: error("校园服务未返回数据")
        return if(value is String && value.trim().startsWith("{")) JSONObject(value) else if(value is String && value.trim().startsWith("[")) JSONArray(value) else value
    }
    private fun validate(c:CampusConfig) { require(c.configured && listOf(c.syscustid,c.token,c.areaCode,c.userAgent).all { it.length<=8192 && it.none { ch -> ch.isISOControl() } }) { "请先登录学校账号" } }
    private fun validate(p:HotWaterProfile) { require(p.secret.isNotBlank() && p.sid.isNotBlank() && p.bleName.isNotBlank() && p.typeId>=0 && p.version>0) }

    companion object {
        const val DEFAULT_WATER_SCHOOL_ID = "20021"
        private val VALIDATING_PATHS = setOf(
            "/ykt-mini/api/customer/loginBySysId",
            "/ykt-mini/api/customer/getSysBindCustInfo",
            "/ykt-mini/api/customer/getSignData"
        )
    }
}

internal fun buildSignedWaterCode(fields:Map<String,String>):String {
    for((k,v) in fields) {
        require(k.isNotBlank() && !k.contains("*_") && !k.contains('=') && k.none(Char::isISOControl)) { "热水请求参数名无效" }
        require(!v.contains("*_") && !v.contains('=') && v.none(Char::isISOControl)) { "热水请求参数包含非法字符" }
    }
    return fields.entries.joinToString("*_") { "${it.key}=${it.value}" }
}

fun amount(raw:Any?):String {
    require(raw is String || raw is Number) { "金额格式异常" }
    val value=raw.toString().trim(); require(value.matches(Regex("[+-]?[0-9]{1,12}(\\.[0-9]{1,6})?"))) { "金额格式异常" }
    return value
}

fun parseOfficialSession(j:JSONObject):CampusConfig {
    val login=j.optJSONObject("loginInfo") ?: error("尚未连接校园卡，请完成学校官方登录后等待自动同步")
    val card=j.optJSONObject("custInfo")
    fun text(o:JSONObject?,key:String)=o?.opt(key)?.takeIf {it is String || it is Number}?.toString().orEmpty()
    val unionId=text(card,"custunionid").ifBlank {text(login,"custunionid").ifBlank {text(j,"custunionid")}}
    val c=CampusConfig(text(login,"syscustid"),text(j,"logintoken"),text(j,"schoolid").ifBlank {text(login,"areacode")},
        text(card,"custid").ifBlank {text(login,"custid").ifBlank {text(j,"custid")}},text(login,"timestamp"),text(j,"userAgent"),
        cardUnionId=unionId)
    require(c.configured && c.custid.isNotBlank() && listOf(c.syscustid,c.token,c.areaCode,c.custid,c.cardUnionId,c.userAgent).all { it.length<=8192 && it.none(Char::isISOControl) }) { "校园卡信息尚未就绪，请等待自动同步或重试连接" }
    return c
}

private fun java.io.InputStream.readLimited(limit:Int):ByteArray {
    val out=java.io.ByteArrayOutputStream(); val buf=ByteArray(8192)
    while(true) { val n=read(buf); if(n<0) break; require(out.size()+n<=limit) { "response too large" }; out.write(buf,0,n) }
    return out.toByteArray()
}
