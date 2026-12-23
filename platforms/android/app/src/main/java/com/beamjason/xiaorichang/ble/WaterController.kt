package com.beamjason.xiaorichang.ble

import android.content.Context
import com.beamjason.xiaorichang.core.WaterProfile
import com.beamjason.xiaorichang.core.WaterProtocol
import com.beamjason.xiaorichang.net.WaterProvider
import com.beamjason.xiaorichang.net.WaterService
import com.beamjason.xiaorichang.net.WaterReceipt
import com.beamjason.xiaorichang.security.SecureStore
import org.json.JSONObject
import org.json.JSONArray
import java.security.MessageDigest
import android.util.Base64
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class ShowerStage { AUTHORIZATION_PENDING, AUTHORIZATION_ISSUED, AUTHORIZATION_WRITE_PENDING, ACTIVE,
    CLOSE_WRITE_PENDING, SETTLEMENT_PENDING, SETTLED }
data class ShowerSession(val stage:ShowerStage,val machineId:String,val peripheralAddress:String,
                         val authorizationId:String?=null,val consumption:String?=null,val payFen:Long?=null,val endedAt:Long?=null,
                         val stateReviewRequired:Boolean=false,val startedAt:Long=System.currentTimeMillis(),val waitingForRelease:Boolean=false,
                         val manuallyClosed:Boolean=false) {
    fun json()=JSONObject().put("stage",stage.name).put("machineId",machineId).put("peripheralAddress",peripheralAddress)
        .put("authorizationId",authorizationId).put("consumption",consumption).put("payFen",payFen).put("endedAt",endedAt)
        .put("stateReviewRequired",stateReviewRequired)
        .put("startedAt",startedAt).put("waitingForRelease",waitingForRelease).put("manuallyClosed",manuallyClosed)
    companion object {
        fun read(j:JSONObject)=ShowerSession(ShowerStage.valueOf(j.getString("stage")),j.getString("machineId"),j.getString("peripheralAddress"),
            j.optString("authorizationId").takeUnless{it.isBlank() || it=="null"},j.optString("consumption").takeUnless{it.isBlank() || it=="null"},
            (j.opt("payFen") as? Number)?.toLong(),(j.opt("endedAt") as? Number)?.toLong(),j.optBoolean("stateReviewRequired",false),j.optLong("startedAt",0),j.optBoolean("waitingForRelease",false),
            j.optBoolean("manuallyClosed",false))
    }
}

internal interface WaterSessionPersistence {
    fun load():ShowerSession?
    fun save(session:ShowerSession)
    fun archive(session:ShowerSession) { error("当前存储不能保留历史记录") }
    fun loadArchive():List<ShowerSession> = emptyList()
}
private class ShowerSessionStore(context:Context):WaterSessionPersistence {
    private val storage=SecureStore(context)
    override fun load():ShowerSession? {
        val bytes=storage.get("water.session") ?: return null
        val j=JSONObject(bytes.toString(Charsets.UTF_8))
        return ShowerSession.read(j)
    }
    override fun save(session:ShowerSession) {
        storage.put("water.session",session.json().toString().toByteArray())
    }
    override fun archive(session:ShowerSession) {
        val bytes=session.json().toString().toByteArray()
        val digest=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}
        val key="water.history.$digest"
        val index=storage.get("water.history.index")?.let{JSONArray(it.toString(Charsets.UTF_8))} ?: JSONArray()
        storage.put(key,bytes)
        if((0 until index.length()).none{index.getString(it)==key}) {
            index.put(key);storage.put("water.history.index",index.toString().toByteArray())
        }
    }
    override fun loadArchive():List<ShowerSession> {
        val index=storage.get("water.history.index")?.let{JSONArray(it.toString(Charsets.UTF_8))} ?: return emptyList()
        return (0 until index.length()).map { i->
            val key=index.getString(i);require(key.matches(Regex("water\\.history\\.[0-9a-f]{64}")))
            val bytes=storage.get(key) ?: error("历史用水记录不可读取")
            ShowerSession.read(JSONObject(bytes.toString(Charsets.UTF_8)))
        }
    }
}

/** Next-use requests use fresh hardware data; previous unresolved records are retained. */
class WaterController internal constructor(private val transport:WaterTransport,private val provider:WaterService,private val store:WaterSessionPersistence,
    private val diagnostics:WaterDiagnostics?=null) {
    constructor(context:Context,transport:WaterTransport,provider:WaterProvider=WaterProvider()):this(transport,provider,ShowerSessionStore(context.applicationContext),WaterDiagnosticStore.trace(context))
    private val mutex=Mutex()
    @Volatile var session:ShowerSession?=runCatching{store.load()}.getOrNull(); private set
    @Volatile var blocked:Boolean=runCatching{store.load()}.isFailure; private set
    @Volatile var archivedSessions:List<ShowerSession> = runCatching{store.loadArchive()}.getOrElse{blocked=true;emptyList()};private set

    private fun persist(s:ShowerSession) { session=s; try { store.save(s) } catch(t:Throwable) { blocked=true; throw IllegalStateException("操作记录无法安全保存，已阻止后续操作",t) }; diagnostics?.record(WaterDiagnostics.Event.SESSION_SAVED,s.stage) }

    suspend fun start(profile:WaterProfile,verifiedAddress:String?=null,hintAddress:String?=null) = begin(profile,verifiedAddress,hintAddress,false)
    suspend fun startNext(profile:WaterProfile,verifiedAddress:String?=null,hintAddress:String?=null) = begin(profile,verifiedAddress,hintAddress,true)
    private suspend fun begin(profile:WaterProfile,verifiedAddress:String?,hintAddress:String?,retainPrevious:Boolean) = mutex.withLock {
        check(!blocked) { "操作记录不可读取，请勿重复开水" }
        check(retainPrevious || session==null || session?.stage==ShowerStage.SETTLED) { "已有未确认会话，请先核对水控和校园记录" }
        profile.validate()
        if(retainPrevious && session?.stage!=ShowerStage.SETTLED)session?.let{check(it.machineId==profile.machineId.uppercase()){"水控配置与上一笔记录不匹配"}}
        var retainConnection=false
        diagnostics?.record(WaterDiagnostics.Event.START,session?.stage)
        try {
            val remembered=verifiedAddress ?: session?.takeIf { it.machineId.equals(profile.machineId,true) }?.peripheralAddress
            val target=try { transport.connectVerified(profile.bleName,profile.machineId,remembered,hintAddress) } catch(e:RememberedWaterControllerBusy) {
                if(retainPrevious)session?.takeIf{it.stage!=ShowerStage.SETTLED}?.let{persist(it.copy(waitingForRelease=true))}
                throw e
            }
            if(target.identityFrame.contentEquals(byteArrayOf(0xA5.toByte()))) {
                if(retainPrevious)session?.takeIf{it.stage!=ShowerStage.SETTLED}?.let{persist(it.copy(waitingForRelease=true))}
                error("水控当前仍在使用中，已断开连接，请稍后手动重试")
            }
            val machine=WaterProtocol.identity(target.identityFrame)
            check(machine==profile.machineId.uppercase()) { "水控编号不匹配，已停止" }
            currentCoroutineContext().ensureActive()
            if(retainPrevious)session?.takeIf{it.stage!=ShowerStage.SETTLED}?.let{old->
                try{store.archive(old)}catch(t:Throwable){blocked=true;throw IllegalStateException("上一笔用水记录未能安全保留",t)}
                if(old !in archivedSessions)archivedSessions=archivedSessions+old
            }
            var current=ShowerSession(ShowerStage.AUTHORIZATION_PENDING,machine,target.address); persist(current)
            val auth=provider.authorize(profile,target.identityFrame)
            check(auth.machineId.equals(machine,true)) { "服务器授权的设备编号不匹配" }
            check(auth.payload.size==15); WaterProtocol.closeCommand(auth.authorizationId)
            current=current.copy(stage=ShowerStage.AUTHORIZATION_ISSUED,authorizationId=auth.authorizationId); persist(current)
            current=current.copy(stage=ShowerStage.AUTHORIZATION_WRITE_PENDING); persist(current)
            val ack=transport.exchange(auth.payload)
            diagnostics?.record(WaterDiagnostics.Event.AUTHORIZATION_REPLY,frame=ack)
            check(ack.size==9 && ack[0]==0xAA.toByte()) { "水控未确认授权写入" }
            persist(current.copy(stage=ShowerStage.ACTIVE))
            retainConnection=true
        } catch(t:Throwable) {diagnostics?.record(WaterDiagnostics.Event.FAILED,session?.stage);throw t}
          finally { if(!retainConnection)transport.disconnect() }
    }

    /** Read only the controller retained by this session. No authorization, close or settlement. */
    suspend fun review(profile:WaterProfile):Boolean = mutex.withLock {
        check(!blocked){"操作记录不可读取"}
        val old=session ?: error("没有待核对热水记录")
        check(old.stage in setOf(ShowerStage.ACTIVE,ShowerStage.AUTHORIZATION_WRITE_PENDING,ShowerStage.CLOSE_WRITE_PENDING)){"当前记录不可进行只读核对"}
        profile.validate();check(old.machineId==profile.machineId.uppercase()){"水控配置与本次会话不匹配"}
        var retainConnection=false
        diagnostics?.record(WaterDiagnostics.Event.REVIEW,old.stage)
        try {
            transport.connect(profile.bleName,old.peripheralAddress)
            val reply=transport.exchange(byteArrayOf(0xAA.toByte()))
            diagnostics?.record(WaterDiagnostics.Event.STATE_REPLY,old.stage,reply)
            val active=reply.contentEquals(byteArrayOf(0xA5.toByte()))
            if(!active)check(WaterProtocol.identity(reply)==old.machineId){"水控编号不匹配"}
            currentCoroutineContext().ensureActive()
            persist(old.copy(stateReviewRequired=old.stateReviewRequired || !active));retainConnection=active && !old.stateReviewRequired && !old.waitingForRelease
            active
        } catch(t:Throwable){diagnostics?.record(WaterDiagnostics.Event.FAILED,session?.stage);throw t}
          finally{if(!retainConnection)transport.disconnect()}
    }

    suspend fun finish(profile:WaterProfile):WaterReceipt = mutex.withLock {
        check(!blocked) { "操作记录不可读取，请勿重复结算" }
        val old=session ?: error("没有本 App 的待结算记录")
        check(old.stage==ShowerStage.ACTIVE || old.stage==ShowerStage.AUTHORIZATION_WRITE_PENDING) { "当前会话状态不允许结束，请先核对校园记录" }
        check(!old.stateReviewRequired && !old.waitingForRelease){"原授权已不在设备上，请使用开始下一次洗澡；上一笔记录继续保留"}
        profile.validate(); check(old.machineId==profile.machineId.uppercase()) { "水控配置与本次会话不匹配" }
        val id=old.authorizationId ?: error("没有本次授权标识")
        val command=WaterProtocol.closeCommand(id)
        diagnostics?.record(WaterDiagnostics.Event.FINISH,old.stage)
        try {
            transport.connect(profile.bleName,old.peripheralAddress)
            val state=transport.exchange(byteArrayOf(0xAA.toByte()))
            diagnostics?.record(WaterDiagnostics.Event.STATE_REPLY,old.stage,state)
            if(!state.contentEquals(byteArrayOf(0xA5.toByte()))) {
                persist(old.copy(stateReviewRequired=true))
                diagnostics?.record(WaterDiagnostics.Event.FINISH_BLOCKED,old.stage)
                error("水控未返回使用中状态，未发送结束指令；请核对现场及官方记录")
            }
            var current=old.copy(stage=ShowerStage.CLOSE_WRITE_PENDING,stateReviewRequired=false); persist(current)
            diagnostics?.record(WaterDiagnostics.Event.CLOSE,current.stage)
            val consumed=transport.exchange(command)
            check(WaterProtocol.identity(consumed)==old.machineId) { "结束数据中的水控编号不匹配" }
            current=current.copy(stage=ShowerStage.SETTLEMENT_PENDING,consumption=Base64.encodeToString(consumed,Base64.NO_WRAP)); persist(current)
            val receipt=provider.settle(profile,consumed)
            current=current.copy(stage=ShowerStage.SETTLED,payFen=receipt.payFen,endedAt=System.currentTimeMillis(),manuallyClosed=false); persist(current)
            return@withLock receipt
        } catch(t:Throwable){diagnostics?.record(WaterDiagnostics.Event.FAILED,session?.stage);throw t}
          finally { transport.disconnect() }
    }

    /**
     * Manual settlement for a session whose water meter closed on its own (or whose prior
     * upload failed after reading consumption bytes). Never sends a close command to an active
     * meter (`0xA5`) and never modifies existing `finish()` / `review()` invariants.
     */
    suspend fun manualSettle(profile:WaterProfile):WaterReceipt = mutex.withLock {
        check(!blocked) { "操作记录不可读取，请勿重复结算" }
        val old=session ?: error("没有待结算的热水记录")
        check(old.stage!=ShowerStage.SETTLED) { "本次用水已结算完成" }
        profile.validate(); check(old.machineId==profile.machineId.uppercase()) { "水控配置与本次会话不匹配" }
        diagnostics?.record(WaterDiagnostics.Event.FINISH,old.stage)
        val savedConsumption=old.consumption?.let { encoded ->
            runCatching { decodeFrameBase64(encoded) }.getOrNull()
        }
        val frame=if(old.stage==ShowerStage.SETTLEMENT_PENDING && savedConsumption!=null) {
            check(WaterProtocol.identity(savedConsumption)==old.machineId) { "已保存的消费数据与水控编号不匹配" }
            savedConsumption
        } else {
            check(!old.waitingForRelease) { "原授权已不在设备上，请勿用当前水控数据手动结算，请核对校园卡记录" }
            check(old.stage in setOf(ShowerStage.ACTIVE,ShowerStage.AUTHORIZATION_WRITE_PENDING,ShowerStage.CLOSE_WRITE_PENDING)) {
                "当前记录无法向水控读取消费数据，如确认已停水请手动结束本次记录"
            }
            try {
                transport.connect(profile.bleName,old.peripheralAddress)
                val reply=transport.exchange(byteArrayOf(0xAA.toByte()))
                diagnostics?.record(WaterDiagnostics.Event.STATE_REPLY,old.stage,reply)
                if(reply.contentEquals(byteArrayOf(0xA5.toByte()))) {
                    error("水控当前仍在使用中，未发送手动结算；如确认是本人用水请先确认水表状态后再结算")
                }
                check(WaterProtocol.identity(reply)==old.machineId) { "水控编号不匹配，已停止结算" }
                currentCoroutineContext().ensureActive()
                val pending=old.copy(stage=ShowerStage.SETTLEMENT_PENDING,consumption=encodeFrameBase64(reply))
                persist(pending)
                reply
            } catch(t:Throwable) {
                diagnostics?.record(WaterDiagnostics.Event.FAILED,session?.stage)
                throw t
            } finally {
                transport.disconnect()
            }
        }
        try {
            val receipt=provider.settle(profile,frame)
            val current=session ?: old
            persist(current.copy(stage=ShowerStage.SETTLED,payFen=receipt.payFen,endedAt=System.currentTimeMillis(),stateReviewRequired=false,waitingForRelease=false,manuallyClosed=false))
            return@withLock receipt
        } catch(t:Throwable) {
            diagnostics?.record(WaterDiagnostics.Event.FAILED,session?.stage)
            throw t
        }
    }

    /** Archives an unresolved session after user confirms the meter has stopped, clearing the lock. */
    suspend fun markManuallyClosed():Boolean = mutex.withLock {
        check(!blocked) { "操作记录不可读取" }
        val old=session ?: return@withLock false
        if(old.stage==ShowerStage.SETTLED) return@withLock false
        check(!(old.stage==ShowerStage.ACTIVE && !old.stateReviewRequired && !old.waitingForRelease)) {
            "当前正在正常用水，请点「结束并结算」"
        }
        try {
            store.archive(old)
        } catch(t:Throwable) {
            blocked=true
            throw IllegalStateException("上一笔用水记录未能安全保留",t)
        }
        if(old !in archivedSessions) archivedSessions=archivedSessions+old
        persist(old.copy(stage=ShowerStage.SETTLED,payFen=null,endedAt=System.currentTimeMillis(),stateReviewRequired=false,waitingForRelease=false,manuallyClosed=true))
        true
    }

    internal companion object {
        private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        internal fun encodeFrameBase64(bytes: ByteArray): String = buildString {
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i].toInt() and 0xFF
                val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
                val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
                append(B64[b0 shr 2])
                append(B64[((b0 and 3) shl 4) or (b1 shr 4)])
                append(if (i + 1 < bytes.size) B64[((b1 and 15) shl 2) or (b2 shr 6)] else '=')
                append(if (i + 2 < bytes.size) B64[b2 and 63] else '=')
                i += 3
            }
        }
        internal fun decodeFrameBase64(raw: String): ByteArray {
            val clean = raw.filter { !it.isWhitespace() }
            require(clean.isNotEmpty() && clean.length % 4 == 0)
            val out = ArrayList<Byte>(clean.length * 3 / 4)
            var i = 0
            while (i < clean.length) {
                val c0 = B64.indexOf(clean[i]); val c1 = B64.indexOf(clean[i + 1])
                if (clean[i + 2] == '=') require(clean[i + 3] == '=')
                if (clean[i + 2] == '=' || clean[i + 3] == '=') require(i + 4 == clean.length)
                val c2 = if (clean[i + 2] == '=') -1 else B64.indexOf(clean[i + 2])
                val c3 = if (clean[i + 3] == '=') -1 else B64.indexOf(clean[i + 3])
                require(c0 >= 0 && c1 >= 0 && (c2 >= 0 || clean[i + 2] == '=') && (c3 >= 0 || clean[i + 3] == '='))
                out.add(((c0 shl 2) or (c1 shr 4)).toByte())
                if (c2 >= 0) out.add((((c1 and 15) shl 4) or (c2 shr 2)).toByte())
                if (c3 >= 0) out.add((((c2 and 3) shl 6) or c3).toByte())
                i += 4
            }
            return out.toByteArray()
        }
    }
}
