package com.beamjason.xiaorichang.core

import com.beamjason.xiaorichang.net.PortalDormAddress
import java.math.BigDecimal
import java.math.RoundingMode
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.DESedeKeySpec

data class AmmeterDeviceInfo(
    val nextSeqHex: String,
    val versionText: String
)

data class AmmeterReading(
    val userNo: String,
    val stateHex: String,
    val balanceYuan: String,
    val totalKwh: String,
    val nextSeqHex: String
)

data class AmmeterDecryptedFrame(
    val rawHex: String,
    val plainHex: String,
    val key2Hex: String,
    val rxSeqHex: String,
    val nextSeqHex: String,
    val commandHex: String
)

class AmmeterFrameDecoder {
    private val buffer = java.io.ByteArrayOutputStream()

    val hasPartialFrame: Boolean get() = buffer.size() > 0

    fun reset() {
        buffer.reset()
    }

    fun append(chunk: ByteArray): List<ByteArray> {
        if (chunk.isEmpty()) return emptyList()
        val frames = mutableListOf<ByteArray>()
        for (b in chunk) {
            if (buffer.size() == 0 && (b.toInt() and 0xFF) != AmmeterProtocol.FRAME_HEADER) {
                continue
            }
            buffer.write(b.toInt() and 0xFF)
            val bytes = buffer.toByteArray()
            if (bytes.size >= 2) {
                val payloadLen = bytes[1].toInt() and 0xFF
                require(payloadLen in AmmeterProtocol.MIN_PAYLOAD_LEN..AmmeterProtocol.MAX_PAYLOAD_LEN) {
                    val sampleHex = AmmeterProtocol.bytesToHex(chunk.copyOfRange(0, minOf(chunk.size, 24)))
                    buffer.reset()
                    "电表响应长度异常 ($payloadLen, rx=$sampleHex)"
                }
                val expectedTotal = 3 + payloadLen
                if (bytes.size == expectedTotal) {
                    frames += bytes
                    buffer.reset()
                }
            }
        }
        return frames
    }
}

object AmmeterProtocol {
    const val BLE_BUILDING_ID = "__ble_ammeter__"
    const val FRAME_HEADER = 0xA5
    const val MIN_PAYLOAD_LEN = 10
    const val MAX_PAYLOAD_LEN = 128

    val SERVICE_UUID: UUID = UUID.fromString("0000fee9-0000-1000-8000-00805f9b34fb")
    private const val QPP_NODE_PREFIX = "925416"
    val WRITE_UUID: UUID = UUID.fromString("d44bc439-abfd-45a2-b575-${QPP_NODE_PREFIX}129600")
    val NOTIFY_UUID: UUID = UUID.fromString("d44bc439-abfd-45a2-b575-${QPP_NODE_PREFIX}129601")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private const val KEY1_HEX = "39A9501121658E426078D16359B1"
    private val PERM_TABLE = intArrayOf(
        61, 33, 79, 38, 4, 76, 49, 14, 42, 48, 74, 40, 66, 9, 1, 25,
        72, 16, 7, 23, 67, 70, 39, 59, 19, 21, 78, 35, 2, 55, 22, 69,
        44, 0, 5, 15, 51, 43, 57, 27, 37, 63, 28, 41, 52, 3, 50, 13,
        54, 6, 17, 24, 58, 30, 34, 10, 11, 45, 64, 53, 68, 46, 12, 20,
        32, 36, 29, 65, 31, 26, 47, 77, 73, 60, 56, 8, 75, 18, 62, 71
    )
    private val INV_PERM_TABLE = intArrayOf(
        33, 14, 28, 45, 4, 34, 49, 18, 75, 13, 55, 56, 62, 47, 7, 35,
        17, 50, 77, 24, 63, 25, 30, 19, 51, 15, 69, 39, 42, 66, 53, 68,
        64, 1, 54, 27, 65, 40, 3, 22, 11, 43, 8, 37, 32, 57, 61, 70,
        9, 6, 46, 36, 44, 59, 48, 29, 74, 38, 52, 23, 73, 0, 78, 41,
        58, 67, 12, 20, 60, 31, 21, 79, 16, 72, 10, 76, 5, 71, 26, 2
    )
    private val secureRandom = SecureRandom()

    fun buildGetDeviceInfoFrame(
        seqHex: String = randomHex(2),
        randomPadHex: String = randomHex(10),
        key2Hex: String = generateParityKey2()
    ): ByteArray {
        val seq = normalizeHexByte(seqHex)
        val pad = requireHexLength(randomPadHex, 10)
        return buildEncryptedFrame("FF$seq" + "01$pad", key2Hex)
    }

    fun buildQueryBalanceAndEleFrame(
        rxSeqHex: String,
        txSeqHex: String = randomHex(2),
        randomPadHex: String = randomHex(10),
        key2Hex: String = generateParityKey2()
    ): ByteArray {
        val rx = normalizeHexByte(rxSeqHex)
        val tx = normalizeHexByte(txSeqHex)
        val pad = requireHexLength(randomPadHex, 10)
        return buildEncryptedFrame("$rx$tx" + "37$pad", key2Hex)
    }

    fun buildEncryptedFrame(plainHexInput: String, key2Hex: String = generateParityKey2()): ByteArray {
        val key2 = requireHexLength(key2Hex, 4)
        var paddedPlainHex = plainHexInput.uppercase()
        if (paddedPlainHex.length < 16) {
            paddedPlainHex += randomHex(16 - paddedPlainHex.length)
        }
        val plain = hexToBytes(paddedPlainHex)
        val key16 = hexToBytes(KEY1_HEX + key2)
        val encrypted = encryptWithOverlap(plain, key16)
        val combined = encrypted + hexToBytes(key2)
        val tail10 = combined.copyOfRange(combined.size - 10, combined.size)
        val permutedTail = permuteBits(bitwiseNot(tail10), PERM_TABLE)
        System.arraycopy(permutedTail, 0, combined, combined.size - 10, 10)
        val lenByte = byteArrayOf(combined.size.toByte())
        val frameBody = byteArrayOf(FRAME_HEADER.toByte()) + lenByte + combined
        val checksum = sumCheckByte(frameBody)
        return frameBody + byteArrayOf(checksum)
    }

    fun decryptFrame(frame: ByteArray): AmmeterDecryptedFrame {
        require(frame.size >= 3 + MIN_PAYLOAD_LEN) { "电表数据长度不足" }
        require((frame[0].toInt() and 0xFF) == FRAME_HEADER) { "电表帧头无效" }
        val payloadLen = frame[1].toInt() and 0xFF
        require(frame.size == 3 + payloadLen) { "电表帧长度与声明不符" }
        val bodyWithoutSum = frame.copyOfRange(0, 2 + payloadLen)
        val expectedSum = sumCheckByte(bodyWithoutSum)
        require(frame[2 + payloadLen] == expectedSum) { "电表报文校验和失败" }

        val encryptedBody = frame.copyOfRange(2, 2 + payloadLen)
        val permutedTail = encryptedBody.copyOfRange(encryptedBody.size - 10, encryptedBody.size)
        val unpermutedTail = bitwiseNot(permuteBits(permutedTail, INV_PERM_TABLE))
        System.arraycopy(unpermutedTail, 0, encryptedBody, encryptedBody.size - 10, 10)

        val key2Bytes = encryptedBody.copyOfRange(encryptedBody.size - 2, encryptedBody.size)
        val key2Hex = bytesToHex(key2Bytes)
        val cipherBytes = encryptedBody.copyOfRange(0, encryptedBody.size - 2)
        val plainBytes = decryptWithOverlap(cipherBytes, hexToBytes(KEY1_HEX + key2Hex))
        val plainHex = bytesToHex(plainBytes)
        require(plainHex.length >= 6) { "电表解密内容长度不足" }

        return AmmeterDecryptedFrame(
            rawHex = bytesToHex(frame),
            plainHex = plainHex,
            key2Hex = key2Hex,
            rxSeqHex = plainHex.substring(0, 2),
            nextSeqHex = plainHex.substring(2, 4),
            commandHex = plainHex.substring(4, 6)
        )
    }

    fun parseDeviceInfo(sentSeqHex: String, frame: ByteArray): AmmeterDeviceInfo {
        val dec = decryptFrame(frame)
        val expectedSeq = normalizeHexByte(sentSeqHex)
        require(dec.rxSeqHex == expectedSeq) { "电表握手序号不匹配 (${dec.rxSeqHex} != $expectedSeq)" }
        require(dec.commandHex == "81") { "电表握手响应指令异常 (${dec.commandHex})" }
        val versionBytes = hexToBytes(dec.plainHex.substring(6))
        val versionText = String(versionBytes, Charsets.US_ASCII).trimEnd('\u0000')
        return AmmeterDeviceInfo(dec.nextSeqHex, versionText)
    }

    fun parseBalanceAndElectricity(sentTxSeqHex: String, frame: ByteArray): AmmeterReading {
        val dec = decryptFrame(frame)
        val expectedSeq = normalizeHexByte(sentTxSeqHex)
        require(dec.rxSeqHex == expectedSeq) { "电表查询序号不匹配 (${dec.rxSeqHex} != $expectedSeq)" }
        require(dec.commandHex == "B7") { "电表读数响应指令异常 (${dec.commandHex})" }
        require(dec.plainHex.length >= 50) { "电表读数长度不足 (${dec.plainHex.length})" }

        val stateHex = dec.plainHex.substring(8, 10)
        val userNo = dec.plainHex.substring(10, 34)
        val balanceRaw = dec.plainHex.substring(34, 42)
        val totalKwhRaw = dec.plainHex.substring(42, 50)
        return AmmeterReading(
            userNo = userNo,
            stateHex = stateHex,
            balanceYuan = parseSignedCenti(balanceRaw),
            totalKwh = parseScaledCenti(totalKwhRaw),
            nextSeqHex = dec.nextSeqHex
        )
    }

    fun expectedBleMeterName(portalDormAddress: String): String? {
        val parsed = PortalDormAddress.parse(portalDormAddress) ?: return null
        val building = parsed.building.filter { it.isDigit() }
        val room = parsed.room.filter { it.isDigit() }
        if (building.isBlank() || room.isBlank()) return null
        return "$building$room"
    }

    fun chunkWritePayloads(frame: ByteArray, mtuPayload: Int = 20): List<ByteArray> {
        require(mtuPayload > 0)
        val out = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < frame.size) {
            val end = minOf(offset + mtuPayload, frame.size)
            out += frame.copyOfRange(offset, end)
            offset = end
        }
        return out
    }

    fun randomHex(chars: Int): String {
        require(chars > 0 && chars % 2 == 0)
        val bytes = ByteArray(chars / 2)
        secureRandom.nextBytes(bytes)
        return bytesToHex(bytes)
    }

    fun generateParityKey2(): String {
        val bytes = ByteArray(2)
        val raw = ByteArray(1)
        for (i in bytes.indices) {
            while (true) {
                secureRandom.nextBytes(raw)
                val base = raw[0].toInt() and 0xFE
                val candidate = (if (hasOddParity(base.toByte())) base or 1 else base).toByte()
                if (i == 0 || candidate != bytes[0]) {
                    bytes[i] = candidate
                    break
                }
            }
        }
        return bytesToHex(bytes)
    }

    fun isValidParityKey2(key2Hex: String): Boolean {
        val clean = key2Hex.trim().uppercase()
        if (clean.length != 4 || !clean.all { it in '0'..'9' || it in 'A'..'F' }) return false
        val bytes = hexToBytes(clean)
        return bytes.all { b ->
            val expectedBit0 = if (hasOddParity((b.toInt() and 0xFE).toByte())) 1 else 0
            (b.toInt() and 1) == expectedBit0
        }
    }

    private fun hasOddParity(byteVal: Byte): Boolean {
        var v = byteVal.toInt() and 0xFF
        v = v xor (v ushr 4)
        v = v xor (v ushr 2)
        v = v xor (v ushr 1)
        return (v and 1) != 0
    }

    private fun parseSignedCenti(eightHexOrDigits: String): String {
        require(eightHexOrDigits.length == 8) { "电表余额长度异常 ($eightHexOrDigits)" }
        val headNibble = eightHexOrDigits.substring(0, 1).uppercase().toIntOrNull(16)
            ?: error("电表余额格式异常 ($eightHexOrDigits)")
        val tail = eightHexOrDigits.substring(1)
        require(tail.all(Char::isDigit)) { "电表余额格式异常 ($eightHexOrDigits)" }
        return if (headNibble >= 8) {
            val unsignedDigits = "${headNibble - 8}$tail"
            val value = BigDecimal(unsignedDigits).divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
            if (value.compareTo(BigDecimal.ZERO) == 0) "0.00" else "-${value.toPlainString()}"
        } else {
            require(eightHexOrDigits.all(Char::isDigit)) { "电表余额格式异常 ($eightHexOrDigits)" }
            parseScaledCenti(eightHexOrDigits)
        }
    }

    private fun parseScaledCenti(eightDigits: String): String {
        require(eightDigits.length == 8 && eightDigits.all(Char::isDigit)) { "电表数值格式异常 ($eightDigits)" }
        val value = BigDecimal(eightDigits).divide(BigDecimal(100), 2, RoundingMode.HALF_UP)
        return value.toPlainString()
    }

    private fun encryptWithOverlap(plain: ByteArray, key16: ByteArray): ByteArray {
        val buf = plain.copyOf()
        val rem = buf.size % 8
        val full = buf.size - rem
        for (i in 0 until full step 8) {
            val enc = des3EdeBlock(buf.copyOfRange(i, i + 8), key16, Cipher.ENCRYPT_MODE)
            System.arraycopy(enc, 0, buf, i, 8)
        }
        if (rem > 0) {
            val last8 = buf.copyOfRange(buf.size - 8, buf.size)
            val encLast = des3EdeBlock(last8, key16, Cipher.ENCRYPT_MODE)
            System.arraycopy(encLast, 0, buf, buf.size - 8, 8)
        }
        return buf
    }

    private fun decryptWithOverlap(cipher: ByteArray, key16: ByteArray): ByteArray {
        val buf = cipher.copyOf()
        val rem = buf.size % 8
        val full = buf.size - rem
        if (rem > 0) {
            val last8 = buf.copyOfRange(buf.size - 8, buf.size)
            val decLast = des3EdeBlock(last8, key16, Cipher.DECRYPT_MODE)
            System.arraycopy(decLast, 0, buf, buf.size - 8, 8)
        }
        for (i in 0 until full step 8) {
            val dec = des3EdeBlock(buf.copyOfRange(i, i + 8), key16, Cipher.DECRYPT_MODE)
            System.arraycopy(dec, 0, buf, i, 8)
        }
        return buf
    }

    private fun des3EdeBlock(block8: ByteArray, key16: ByteArray, mode: Int): ByteArray {
        val k24 = ByteArray(24)
        System.arraycopy(key16, 0, k24, 0, 16)
        System.arraycopy(key16, 0, k24, 16, 8)
        val key = SecretKeyFactory.getInstance("DESede").generateSecret(DESedeKeySpec(k24))
        val cipher = Cipher.getInstance("DESede/ECB/NoPadding")
        cipher.init(mode, key)
        return cipher.doFinal(block8)
    }

    private fun permuteBits(src: ByteArray, table: IntArray): ByteArray {
        require(src.size == 10 && table.size == 80)
        val out = ByteArray(10)
        for (i in table.indices) {
            val pos = table[i]
            val bit = (src[pos / 8].toInt() ushr (7 - (pos % 8))) and 1
            if (bit == 1) {
                out[i / 8] = (out[i / 8].toInt() or (1 shl (7 - (i % 8)))).toByte()
            }
        }
        return out
    }

    private fun bitwiseNot(bytes: ByteArray): ByteArray =
        ByteArray(bytes.size) { i -> (bytes[i].toInt().inv() and 0xFF).toByte() }

    private fun sumCheckByte(bytes: ByteArray): Byte {
        var sum = 0
        for (b in bytes) sum += (b.toInt() and 0xFF)
        return (sum and 0xFF).toByte()
    }

    private fun normalizeHexByte(hex: String): String {
        val clean = hex.trim().uppercase()
        require(clean.length == 2 && clean.all { it in '0'..'9' || it in 'A'..'F' }) { "无效单字节十六进制: $hex" }
        return clean
    }

    private fun requireHexLength(hex: String, len: Int): String {
        val clean = hex.trim().uppercase()
        require(clean.length == len && clean.all { it in '0'..'9' || it in 'A'..'F' }) { "无效十六进制长度($len): $hex" }
        return clean
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "十六进制长度必须是偶数" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(2 * i, 2 * i + 2).toInt(16).toByte()
        }
    }

    fun bytesToHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append(HEX_CHARS[v ushr 4])
            append(HEX_CHARS[v and 0x0F])
        }
    }

    private const val HEX_CHARS = "0123456789ABCDEF"
}
