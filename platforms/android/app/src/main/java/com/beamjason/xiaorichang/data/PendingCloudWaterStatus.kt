package com.beamjason.xiaorichang.data

import com.beamjason.xiaorichang.net.CampusConfig
import com.beamjason.xiaorichang.net.CloudWaterGateway
import com.beamjason.xiaorichang.net.CloudWaterProtocol
import org.json.JSONObject

internal data class PendingCloudWaterStatus(
    private val area: String,
    private val account: String,
    private val cardUnion: String,
    private val gateway: CloudWaterGateway,
    private val deviceCode: String
) {
    constructor(campus: CampusConfig, gateway: CloudWaterGateway, deviceCode: String) :
        this(campus.areaCode, campus.syscustid, campus.cardUnionId, gateway, deviceCode)

    fun belongsTo(campus: CampusConfig): Boolean =
        campus.configured && area == campus.areaCode &&
            (account == campus.syscustid || cardUnion.isNotBlank() && cardUnion == campus.cardUnionId)

    fun binding(water: WaterSettings): WaterSettings =
        if (water.cloudGatewayEnum == gateway && water.cloudDeviceCode == deviceCode) water
        else water.copy(cloudGateway = gateway.code, cloudDeviceCode = deviceCode, cloudDeviceName = "")

    fun json(): JSONObject = JSONObject()
        .put("area", area).put("account", account).put("cardUnion", cardUnion)
        .put("gateway", gateway.code).put("deviceCode", deviceCode)

    companion object {
        fun read(json: JSONObject): PendingCloudWaterStatus {
            val area = json.text("area").trim()
            val account = json.text("account").trim()
            require(area.isNotBlank() && account.isNotBlank()) { "待核对水表记录缺少账号信息" }
            return PendingCloudWaterStatus(
                area,
                account,
                json.text("cardUnion").trim(),
                requireNotNull(CloudWaterGateway.fromCode(json.text("gateway"))),
                CloudWaterProtocol.extractDeviceCode(json.text("deviceCode"))
            )
        }
    }
}
