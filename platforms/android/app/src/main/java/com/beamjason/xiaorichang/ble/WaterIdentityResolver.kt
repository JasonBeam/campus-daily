package com.beamjason.xiaorichang.ble

import com.beamjason.xiaorichang.core.WaterProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Read the hardware identity before any authorization. A remembered address is
 * only a hint, and a failed or mismatched one is followed by a fresh scan. */
internal class RememberedWaterControllerBusy:IllegalStateException("水控当前仍在使用中，已断开连接，请稍后手动重试")

data class VerifiedWaterTarget(val address:String,val identityFrame:ByteArray)

internal suspend fun resolveWaterIdentity(
    machineId:String,
    preferredAddress:String?,
    scan:suspend ()->List<String>,
    probe:suspend (String)->ByteArray,
    disconnect:()->Unit,
    onProbe:(String)->Unit = {}
):VerifiedWaterTarget {
    val tried=mutableSetOf<String>()
    var wrongIdentity=false
    suspend fun attempt(address:String):VerifiedWaterTarget? {
        if(!tried.add(address))return null
        currentCoroutineContext().ensureActive()
        onProbe(address)
        var keepConnected=false
        try {
            val frame=withTimeoutOrNull(12_000){probe(address)} ?: return null
            if(address==preferredAddress && frame.contentEquals(byteArrayOf(0xA5.toByte())))throw RememberedWaterControllerBusy()
            val actual=WaterProtocol.identity(frame)
            if(!actual.equals(machineId,true)) {wrongIdentity=true;return null}
            currentCoroutineContext().ensureActive()
            keepConnected=true
            return VerifiedWaterTarget(address,frame)
        } catch(e:RememberedWaterControllerBusy) {throw e}
          catch(e:CancellationException) {throw e}
          catch(_:Exception) {return null}
        finally {if(!keepConnected)disconnect()}
    }
    preferredAddress?.takeIf{it.isNotBlank()}?.let{attempt(it)?.let{return it}}
    var candidates=scan().distinct()
    if(candidates.isEmpty())error("未发现水控，请靠近设备并确认蓝牙已开启")
    for(address in candidates.take(16))attempt(address)?.let{return it}
    currentCoroutineContext().ensureActive()
    if(candidates.size>16)error("附近同名设备较多，请更靠近自己的水控后重试")
    if(wrongIdentity) {
        // A busy dorm has other valid controllers. One fresh scan can find our controller whose
        // advertisement missed the first window; already tried addresses are not probed again.
        candidates=scan().distinct()
        for(address in candidates.take(16))attempt(address)?.let{return it}
        currentCoroutineContext().ensureActive()
        if(candidates.size>16)error("附近同名设备较多，请更靠近自己的水控后重试")
        error("未读到本宿舍水控编号；附近设备编号不匹配，请靠近本宿舍水控后重试")
    }
    error("暂时无法读取水控编号，请靠近设备后重试")
}
