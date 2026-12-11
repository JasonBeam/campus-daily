package com.beamjason.xiaorichang.net

import org.json.JSONObject
import java.io.IOException
import java.net.URI

/** Thrown when the school's ecykt or portal session token is no longer accepted. */
class CampusSessionExpiredException(message: String = "校园登录已失效，请重新登录") : IllegalStateException(message)

/** Thrown when the school service returned a definite business rejection (not a transient network error). */
class CampusServiceRejectedException(val code: String, message: String) : IllegalStateException(message)

/** Thrown when the portal gateway rejects a request with HTTP 401/403 without a JSON envelope. */
class PortalHttpRejectedException(val status: Int, message: String = "门户服务暂时拒绝访问") : IOException(message)

data class ECardEntry(val ticket: String, val areaCode: String)

/**
 * `portal.gdbtu.edu.cn` client mirroring iOS `PortalClient`.
 * Uses `X-Id-Token`, `X-Device-Info: PC`, `X-Terminal-Info: PC`.
 */
open class PortalClient(private val transport: RawHttpTransport = DefaultRawHttpTransport) {
    /** Reads `getMyInfo.gydz` (registered dorm address). */
    open suspend fun dormAddress(token: PortalToken): String? {
        val data = get("/portalData/v2/personalData/getMyInfo", token)
        return data.jsonText("gydz").trim().takeIf { it.isNotEmpty() }
    }

    /** Reads `getMyECard.pcUrl` carrying a fresh single-use CAS ticket for ecykt. */
    open suspend fun eCardEntry(token: PortalToken): ECardEntry {
        val data = get("/portal-api/v2/personalData/getMyECard", token)
        val pcUrl = data.jsonText("pcUrl").trim()
        val uri = runCatching { URI(pcUrl) }.getOrNull()
        if (uri == null || !uri.scheme.equals("https", ignoreCase = true) ||
            !uri.host.equals(SchoolEndpoints.ECYKT_HOST, ignoreCase = true)
        ) {
            throw IOException("校园卡入口格式异常")
        }
        val ticket = CasTicket.extract(pcUrl) ?: throw IOException("校园卡登录票据缺失")
        val areaCode = CasTicket.queryParam(pcUrl, "areacode")
            ?.takeIf { it.isNotBlank() }
            ?: SchoolEndpoints.DEFAULT_AREACODE
        return ECardEntry(ticket = ticket, areaCode = areaCode)
    }

    private suspend fun get(path: String, token: PortalToken): JSONObject {
        val response = transport.send(
            RawHttpRequest(
                method = "GET",
                url = "https://${SchoolEndpoints.PORTAL_HOST}$path",
                headers = mapOf(
                    "X-Id-Token" to token.value,
                    "X-Device-Info" to "PC",
                    "X-Terminal-Info" to "PC",
                    "Accept" to "application/json",
                    "User-Agent" to SchoolEndpoints.DEFAULT_USER_AGENT
                )
            )
        )
        if (response.status == 401 || response.status == 403) {
            throw PortalHttpRejectedException(response.status)
        }
        if (response.status != 200) {
            throw IOException("校园门户暂时无法连接")
        }
        val root = runCatching { JSONObject(response.body.toString(Charsets.UTF_8)) }.getOrNull()
            ?: throw IOException("校园门户响应格式异常")
        val code = when (val raw = root.opt("code")) {
            is Number -> raw.toLong().toString()
            is String -> raw.trim()
            else -> ""
        }
        when (code) {
            "0" -> Unit
            "-1001", "-1" -> throw CampusSessionExpiredException("门户登录已失效，请重新登录")
            "" -> throw IOException("校园门户响应格式异常")
            else -> throw CampusServiceRejectedException(
                code = code,
                message = root.jsonText("message").takeIf { it.isNotBlank() } ?: "校园门户请求未通过"
            )
        }
        return root.optJSONObject("data") ?: throw IOException("校园门户未返回数据")
    }
}
