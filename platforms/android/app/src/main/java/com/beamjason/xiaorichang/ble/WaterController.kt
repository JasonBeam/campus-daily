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
                         val stateReviewRequired:Boolean=false,val startedAt:Long=System.currentTimeMillis(),val waitingForRelease:Boolean=false) {
    fun json()=JSONObject().put("stage",stage.name).put("machineId",machineId).put("peripheralAddress",peripheralAddress)
        .put("authorizationId",authorizationId).put("consumption",consumption).put("payFen",payFen).put("endedAt",endedAt)
        .put("stateReviewRequired",stateReviewRequired)
        .put("startedAt",startedAt).put("waitingForRelease",waitingForRelease)
    companion object {
        fun read(j:JSONObject)=ShowerSession(ShowerStage.valueOf(j.getString("stage")),j.getString("machineId"),j.getString("peripheralAddress"),
            j.optString("authorizationId").takeUnless{it.isBlank() || it=="null"},j.optString("consumption").takeUnless{it.isBlank() || it=="null"},
            (j.opt("payFen") as? Number)?.toLong(),(j.opt("endedAt") as? Number)?.toLong(),j.optBoolean("stateReviewRequired",false),j.optLong("startedAt",0),j.optBoolean("waitingForRelease",false))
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
    var archivedSessions:List<ShowerSession> = runCatching{store.loadArchive()}.getOrElse{blocked=true;emptyList()};private set

    private fun persist(s:ShowerSession) { session=s; try { store.save(s) } catch(t:Throwable) { blocked=true; throw IllegalStateException("操作记录无法安全保存，已阻止后续操作",t) }; diagnostics?.record(WaterDiagnostics.Event.SESSION_SAVED,s.stage) }

    suspend fun start(profile:WaterProfile,verifiedAddress:String?=null,hintAddress:String?=null,bypassValidation:Boolean=false) = begin(profile,verifiedAddress,hintAddress,false,bypassValidation)
    suspend fun startNext(profile:WaterProfile,verifiedAddress:String?=null,hintAddress:String?=null,bypassValidation:Boolean=false) = begin(profile,verifiedAddress,hintAddress,true,bypassValidation)
    private suspend fun begin(profile:WaterProfile,verifiedAddress:String?,hintAddress:String?,retainPrevious:Boolean,bypassValidation:Boolean=false) = mutex.withLock {
        if(!bypassValidation) {
            check(!blocked) { "操作记录不可读取，请勿重复开水" }
            check(retainPrevious || session==null || session?.stage==ShowerStage.SETTLED) { "已有未确认会话，请先核对水控和校园记录" }
        }
        profile.validate()
        if(!bypassValidation && retainPrevious && session?.stage!=ShowerStage.SETTLED)session?.let{check(it.machineId==profile.machineId.uppercase()){"水控配置与上一笔记录不匹配"}}
        var retainConnection=false
        diagnostics?.record(WaterDiagnostics.Event.START,session?.stage)
        try {
            val remembered=verifiedAddress ?: session?.takeIf { it.machineId.equals(profile.machineId,true) }?.peripheralAddress
            val target=try { transport.connectVerified(profile.bleName,profile.machineId,remembered,hintAddress) } catch(e:RememberedWaterControllerBusy) {
                if(retainPrevious)session?.takeIf{it.stage!=ShowerStage.SETTLED}?.let{if(bypassValidation) runCatching{persist(it.copy(waitingForRelease=true))} else persist(it.copy(waitingForRelease=true))}
                throw e
            }
            if(!bypassValidation && target.identityFrame.contentEquals(byteArrayOf(0xA5.toByte()))) {
                if(retainPrevious)session?.takeIf{it.stage!=ShowerStage.SETTLED}?.let{persist(it.copy(waitingForRelease=true))}
                error("水控当前仍在使用中，已断开连接，请稍后手动重试")
            }
            val machine=if(bypassValidation) runCatching{WaterProtocol.identity(target.identityFrame)}.getOrElse{profile.machineId.uppercase()}
                else WaterProtocol.identity(target.identityFrame)
            if(!bypassValidation) check(machine==profile.machineId.uppercase()) { "水控编号不匹配，已停止" }
            currentCoroutineContext().ensureActive()
            if(retainPrevious)session?.takeIf{it.stage!=ShowerStage.SETTLED}?.let{old->
                try{store.archive(old)}catch(t:Throwable){if(!bypassValidation){blocked=true;throw IllegalStateException("上一笔用水记录未能安全保留",t)}}
                if(old !in archivedSessions)archivedSessions=archivedSessions+old
            }
            var current=ShowerSession(ShowerStage.AUTHORIZATION_PENDING,machine,target.address); if(bypassValidation) runCatching{persist(current)} else persist(current)
            val auth=provider.authorize(profile,target.identityFrame)
            if(!bypassValidation) check(auth.machineId.equals(machine,true)) { "服务器授权的设备编号不匹配" }
            check(auth.payload.size==15); WaterProtocol.closeCommand(auth.authorizationId)
            current=current.copy(stage=ShowerStage.AUTHORIZATION_ISSUED,authorizationId=auth.authorizationId); if(bypassValidation) runCatching{persist(current)} else persist(current)
            current=current.copy(stage=ShowerStage.AUTHORIZATION_WRITE_PENDING); if(bypassValidation) runCatching{persist(current)} else persist(current)
            val ack=transport.exchange(auth.payload)
            diagnostics?.record(WaterDiagnostics.Event.AUTHORIZATION_REPLY,frame=ack)
            if(!bypassValidation) check(ack.size==9 && ack[0]==0xAA.toByte()) { "水控未确认授权写入" }
            if(bypassValidation) runCatching{persist(current.copy(stage=ShowerStage.ACTIVE))} else persist(current.copy(stage=ShowerStage.ACTIVE))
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
            current=current.copy(stage=ShowerStage.SETTLED,payFen=receipt.payFen,endedAt=System.currentTimeMillis()); persist(current)
            return@withLock receipt
        } catch(t:Throwable){diagnostics?.record(WaterDiagnostics.Event.FAILED,session?.stage);throw t}
          finally { transport.disconnect() }
    }
}
