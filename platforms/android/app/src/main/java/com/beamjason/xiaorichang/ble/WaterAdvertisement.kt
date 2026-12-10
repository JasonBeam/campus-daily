package com.beamjason.xiaorichang.ble

import java.util.Locale

private val colonMacRegex = Regex("^[0-9A-Fa-f]{2}(:[0-9A-Fa-f]{2}){5}$")
private val compactMacRegex = Regex("^[0-9A-Fa-f]{12}$")

/** Normalize a standard 6-byte Bluetooth MAC address to uppercase colon-separated form. */
fun normalizeBluetoothAddress(raw:String?):String? {
    val text=raw?.trim()?.takeIf{it.isNotEmpty()} ?: return null
    return when {
        colonMacRegex.matches(text) -> text.uppercase(Locale.ROOT)
        compactMacRegex.matches(text) -> text.uppercase(Locale.ROOT).chunked(2).joinToString(":")
        else -> null
    }
}

/** Android may retain an old device name; current local-name advertising is
 * independently authoritative, as in the iPhone discovery path. Identity still
 * has to be read and checked before any water authorization. */
fun matchesWaterAdvertisement(expected:String,cached:String?,advertised:String?):Boolean =
    expected.isNotBlank() && (cached==expected || advertised==expected)

fun matchesWaterAdvertisement(
    expected:String,
    cached:String?,
    advertised:String?,
    address:String?,
    hintAddress:String?,
    advertisesWaterService:Boolean
):Boolean {
    if(matchesWaterAdvertisement(expected,cached,advertised))return true
    val target=normalizeBluetoothAddress(hintAddress)
    if(target!=null && normalizeBluetoothAddress(address)==target)return true
    return expected.isNotBlank() && advertisesWaterService
}
