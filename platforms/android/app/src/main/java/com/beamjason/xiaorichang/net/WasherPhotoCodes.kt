package com.beamjason.xiaorichang.net

/**
 * The QR codes found in a photo picked for binding a common washer.
 * Mirrors iOS `WasherPhotoCodes`.
 */
sealed interface WasherPhotoCodes {
    data class One(val qr: String) : WasherPhotoCodes
    data object None : WasherPhotoCodes
    data object Several : WasherPhotoCodes

    /** User-facing guidance when no single QR code can be used; null for [One]. */
    val message: String?
        get() = when (this) {
            is One -> null
            None -> "照片里没找到二维码，换一张拍清楚的。"
            Several -> "照片里有好几个码，选一张只拍了一台的。"
        }

    companion object {
        fun fromPayloads(payloads: List<String?>): WasherPhotoCodes {
            val codes = linkedSetOf<String>()
            for (raw in payloads) {
                val trimmed = raw?.trim().orEmpty()
                if (trimmed.isNotEmpty()) codes.add(trimmed)
            }
            return when (codes.size) {
                0 -> None
                1 -> One(codes.first())
                else -> Several
            }
        }
    }
}
