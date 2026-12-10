package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.ble.matchesWaterAdvertisement
import com.beamjason.xiaorichang.ble.normalizeBluetoothAddress
import org.junit.Assert.*
import org.junit.Test

class WaterAdvertisementTest {
    @Test fun currentAdvertisingNameSurvivesStaleAndroidCache() {
        assertTrue(matchesWaterAdvertisement("BT19-S","old-controller-name","BT19-S"))
        assertTrue(matchesWaterAdvertisement("BT19-S","","BT19-S"))
    }
    @Test fun cachedNameStillWorksWhenLocalNameIsNotAdvertised() {
        assertTrue(matchesWaterAdvertisement("BT19-S","BT19-S",null))
        assertTrue(matchesWaterAdvertisement("BT19-S",null,"BT19-S"))
    }
    @Test fun unrelatedNearbyRadiosAreNotSelected() {
        assertFalse(matchesWaterAdvertisement("BT19-S","BT19-S-other",null))
        assertFalse(matchesWaterAdvertisement("BT19-S",null,null))
        assertFalse(matchesWaterAdvertisement("",null,""))
        assertFalse(matchesWaterAdvertisement("BT19-S",null,null,"AA:BB:CC:DD:EE:FF","02:00:00:00:00:01",false))
        assertFalse(matchesWaterAdvertisement("",null,null,"AA:BB:CC:DD:EE:FF",null,true))
    }
    @Test fun serverMacAndWaterServiceUuidRecoverMissingScanResponseName() {
        assertTrue(matchesWaterAdvertisement("BT19-S",null,null,"02:00:00:00:00:01","02:00:00:00:00:01",false))
        assertTrue(matchesWaterAdvertisement("BT19-S","stale-name",null,"02:00:00:00:00:01","020000000001",false))
        assertTrue(matchesWaterAdvertisement("BT19-S",null,null,"AA:BB:CC:DD:EE:FF",null,true))
    }
    @Test fun bluetoothAddressNormalizationHandlesColonAndCompactHex() {
        assertEquals("02:AB:CD:EF:01:23",normalizeBluetoothAddress(" 02:ab:cd:ef:01:23 "))
        assertEquals("02:AB:CD:EF:01:23",normalizeBluetoothAddress("02abcdef0123"))
        assertNull(normalizeBluetoothAddress(""))
        assertNull(normalizeBluetoothAddress("BT19-S"))
        assertNull(normalizeBluetoothAddress("02:AB:CD:EF:01"))
    }
}
