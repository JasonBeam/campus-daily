package com.beamjason.xiaorichang.data

import com.beamjason.xiaorichang.net.CampusConfig
import org.json.JSONObject

internal data class CloudShowerClock(val binding: PendingCloudWaterStatus, val startedAt: Long) {
    fun startFor(campus: CampusConfig, water: WaterSettings): Long? =
        startedAt.takeIf { it > 0 && binding.belongsTo(campus) && binding.binding(water) == water }

    fun json(): JSONObject = JSONObject().put("binding", binding.json()).put("startedAt", startedAt)

    companion object {
        fun read(json: JSONObject): CloudShowerClock = CloudShowerClock(
            PendingCloudWaterStatus.read(json.getJSONObject("binding")),
            json.getLong("startedAt")
        )
    }
}
