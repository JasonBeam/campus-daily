package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.core.AmmeterFrameDecoder
import com.beamjason.xiaorichang.core.AmmeterProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmmeterProtocolTest {

    @Test
    fun deviceInfoRequestAndResponseRoundTripPreservesOverlapPadding() {
        val tx = AmmeterProtocol.buildGetDeviceInfoFrame(
            seqHex = "26",
            randomPadHex = "65774F2439",
            key2Hex = "F55F"
        )
        val decTx = AmmeterProtocol.decryptFrame(tx)
        assertEquals("FF260165774F2439", decTx.plainHex)
        assertEquals("F55F", decTx.key2Hex)

        // 15-byte payload (rem = 7), matching version string "zk,v1.0,v1.0"
        val rxPlain = "266B81" + AmmeterProtocol.bytesToHex("zk,v1.0,v1.0".toByteArray(Charsets.US_ASCII))
        val rx = AmmeterProtocol.buildEncryptedFrame(rxPlain, key2Hex = "27ED")
        val info = AmmeterProtocol.parseDeviceInfo("26", rx)
        assertEquals("6B", info.nextSeqHex)
        assertEquals("zk,v1.0,v1.0", info.versionText)
    }

    @Test
    fun balanceAndElectricityQueryAnd25ByteResponseRoundTrip() {
        val tx = AmmeterProtocol.buildQueryBalanceAndEleFrame(
            rxSeqHex = "6B",
            txSeqHex = "F3",
            randomPadHex = "8D18E48586",
            key2Hex = "4717"
        )
        val decTx = AmmeterProtocol.decryptFrame(tx)
        assertEquals("6BF3378D18E48586", decTx.plainHex)

        // 25-byte payload (rem = 1): seq + nextSeq + B7 + 01 + 80 + 24-hex userNo + 8-digit balance + 8-digit kWh
        val syntheticUserNo = "000000000000000000000001"
        val rxPlain = "F32EB70180" + syntheticUserNo + "00007570" + "80000711"
        val rx = AmmeterProtocol.buildEncryptedFrame(rxPlain, key2Hex = "18AA")

        val decoder = AmmeterFrameDecoder()
        val chunk1 = rx.copyOfRange(0, 20)
        val chunk2 = rx.copyOfRange(20, rx.size)
        assertTrue(decoder.append(chunk1).isEmpty())
        assertTrue(decoder.hasPartialFrame)
        val frames = decoder.append(chunk2)
        assertEquals(1, frames.size)
        assertFalse(decoder.hasPartialFrame)
        assertArrayEquals(rx, frames.single())

        val reading = AmmeterProtocol.parseBalanceAndElectricity("F3", frames.single())
        assertEquals(syntheticUserNo, reading.userNo)
        assertEquals("80", reading.stateHex)
        assertEquals("75.70", reading.balanceYuan)
        assertEquals("800007.11", reading.totalKwh)
        assertEquals("2E", reading.nextSeqHex)

        val negativeRx = AmmeterProtocol.buildEncryptedFrame(
            "F32EB70180" + syntheticUserNo + "80000520" + "80000711",
            key2Hex = "18AA"
        )
        val negReading = AmmeterProtocol.parseBalanceAndElectricity("F3", negativeRx)
        assertEquals("-5.20", negReading.balanceYuan)
    }

    @Test(expected = IllegalArgumentException::class)
    fun corruptedChecksumIsRejected() {
        val rx = AmmeterProtocol.buildEncryptedFrame("266B813132", key2Hex = "27ED")
        rx[rx.lastIndex] = (rx.last().toInt() xor 0xFF).toByte()
        AmmeterProtocol.decryptFrame(rx)
    }

    @Test
    fun derivesExpectedMeterNameFromPortalDormAddress() {
        assertEquals("12304", AmmeterProtocol.expectedBleMeterName("佛山校区12栋3层304房"))
        assertEquals("18512", AmmeterProtocol.expectedBleMeterName("三水校区 18栋 2号 5层 512室"))
        assertNull(AmmeterProtocol.expectedBleMeterName(""))
    }

    @Test
    fun chunksFramesAtTwentyBytes() {
        val payload = ByteArray(43) { it.toByte() }
        val chunks = AmmeterProtocol.chunkWritePayloads(payload, 20)
        assertEquals(listOf(20, 20, 3), chunks.map { it.size })
    }

    @Test
    fun generatedKey2MatchesMeterEvenParityAndDistinctBytes() {
        for (k in listOf("F55F", "27ED", "4717", "18AA")) {
            assertTrue("Captured key2 $k must pass parity check", AmmeterProtocol.isValidParityKey2(k))
        }
        repeat(64) {
            val k = AmmeterProtocol.generateParityKey2()
            assertTrue("Generated key2 $k must pass parity check", AmmeterProtocol.isValidParityKey2(k))
            assertTrue("Generated key2 $k must have distinct bytes", k.substring(0, 2) != k.substring(2, 4))
        }
    }
}
