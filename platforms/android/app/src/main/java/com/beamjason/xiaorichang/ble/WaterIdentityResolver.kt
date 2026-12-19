package com.beamjason.xiaorichang.ble

import com.beamjason.xiaorichang.core.WaterProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Read the hardware identity before any authorization. A remembered or server-supplied
 * address is only a hint, and a failed or mismatched one is followed by a fresh scan. */
internal class RememberedWaterControllerBusy:IllegalStateException("水控当前仍在使用中，已断开连接，请稍后手动重试")

data class VerifiedWaterTarget(val address:String,val identityFrame:ByteArray)

internal suspend fun resolveWaterIdentity(
    machineId:String,
    preferredAddress:String?,
    scan:suspend ()->List<String>,
    probe:suspend (String)->ByteArray,
    disconnect:()->Unit,
    onProbe:(String)->Unit = {},
    hintAddress:String? = null,
    probeTimeoutMs:Long = 24_000L
):VerifiedWaterTarget {
    val tried=mutableSetOf<String>()
    var wrongIdentity=false
    var sawBusy=false
    suspend fun attempt(address:String):VerifiedWaterTarget? {
        if(!tried.add(address))return null
        currentCoroutineContext().ensureActive()
        onProbe(address)
        var keepConnected=false
        try {
            val frame=withTimeoutOrNull(probeTimeoutMs){probe(address)} ?: return null
            if(frame.contentEquals(byteArrayOf(0xA5.toByte()))) {
                if(address==preferredAddress)throw RememberedWaterControllerBusy()
                sawBusy=true
                return null
            }
            val actual=WaterProtocol.identity(frame)
            if(!actual.equals(machineId,true)) {wrongIdentity=true;return null}
            currentCoroutineContext().ensureActive()
            keepConnected=true
            return VerifiedWaterTarget(address,frame)
        } catch(e:RememberedWaterControllerBusy) {throw e}
          catch(e:CancellationException) {if(e is TimeoutCancellationException)return null else throw e}
          catch(_:Exception) {return null}
        finally {if(!keepConnected)disconnect()}
    }
    preferredAddress?.takeIf{it.isNotBlank()}?.let{attempt(it)?.let{return it}}
    var candidates=scan().distinct()
    if(candidates.isEmpty()) {
        // Android BLE scans can miss advertisements in a single window on busy radios.
        candidates=scan().distinct()
    }
    for(address in candidates.take(16))attempt(address)?.let{return it}
    currentCoroutineContext().ensureActive()
    if(candidates.size>16)error("附近同名设备较多，请更靠近自己的水控后重试")
    if(wrongIdentity || sawBusy) {
        // A busy dorm has other valid controllers or an active one. One fresh scan can find our
        // controller whose advertisement missed the first window; already tried addresses are not probed again.
        candidates=scan().distinct()
        for(address in candidates.take(16))attempt(address)?.let{return it}
        currentCoroutineContext().ensureActive()
        if(candidates.size>16)error("附近同名设备较多，请更靠近自己的水控后重试")
    }
    // Try an unverified server-supplied MAC only after scan candidates so an unreachable
    // hint never delays normal discovery by a connect timeout.
    hintAddress?.takeIf{it.isNotBlank()}?.let{attempt(it)?.let{return it}}
    currentCoroutineContext().ensureActive()
    if(sawBusy && wrongIdentity)error("附近有水控正在使用（暂时无法读取编号），其余设备编号不匹配，请确认本宿舍水控空闲后重试")
    if(sawBusy)error("附近水控正在使用，暂时无法读取水控编号，请确认停水后重试")
    if(wrongIdentity)error("未读到本宿舍水控编号；附近设备编号不匹配，请靠近本宿舍水控后重试")
    if(candidates.isEmpty() && tried.isEmpty())error("未发现水控，请靠近设备并确认蓝牙已开启")
    error("暂时无法读取水控编号，请靠近设备后重试")
}
