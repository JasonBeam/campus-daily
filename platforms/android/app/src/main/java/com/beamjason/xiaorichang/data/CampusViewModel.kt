package com.beamjason.xiaorichang.data

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.beamjason.xiaorichang.ble.*
import com.beamjason.xiaorichang.core.AmmeterProtocol
import com.beamjason.xiaorichang.net.*
import com.beamjason.xiaorichang.security.SecureStore
import com.beamjason.xiaorichang.widget.CampusAppWidgetProvider
import com.beamjason.xiaorichang.widget.CampusWidgetReader
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

data class DormSetup(val identity:DormIdentity?=null,val levels:List<List<Option>> = emptyList(),val path:List<Option> = emptyList(),
    val machines:List<DormWater> = emptyList(),val selected:DormWater?=null,val candidates:List<BleCandidate> = emptyList(),val verifiedAddress:String?=null,
    val readIdentities:Map<String,String> = emptyMap(),val checkingAddress:String?=null,val checkingIndex:Int=0,val suggestedPower:CampusPowerSuggestion?=null,val autoMatched:Boolean=false,
    val matchingPower:Boolean=false,val serviceEnabled:Boolean?=null)
data class PowerSetup(
    val options:List<Option> = emptyList(),
    val path:List<Option> = emptyList(),
    val meters:List<PowerMeter> = emptyList(),
    val bleCandidates:List<BleCandidate> = emptyList(),
    val bleSelectedAddress:String? = null
)
data class CardRecordsUiState(
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val days: List<CardDay> = emptyList(),
    val reachedEnd: Boolean = false,
    val hasLoaded: Boolean = false,
    val span: SpendSpan = SpendSpan.WEEK,
    val includedCategories: Set<CardRecordKind> = SpendCategories.defaultIncluded,
    val stats: SpendStats? = null,
    val statsLoading: Boolean = false,
    val yesterdaySpend: CardDaySpend? = null
)
private const val CLOUD_WATER_PENDING = "cloud-water.pending"
private const val CLOUD_WATER_CLOCK = "cloud-water.clock"

data class CloudWaterUiState(
    val status: CloudWaterStatus? = null,
    val billing: CloudWaterBilling? = null,
    val progress: String? = null,
    val lastCheckedAt: Long = 0,
    val error: String? = null,
    val needsCampusLogin: Boolean = false,
    val statusUnconfirmed: Boolean = false,
    val startedAt: Long? = null
)
data class CampusUiState(val campus:CampusConfig=CampusConfig(),val water:WaterSettings=WaterSettings(),val account:UjingAccount?=null,
    val washers:List<SavedWasher> = emptyList(),val selectedWasher:String?=null,val washer:WasherSnapshot?=null,val cache:BalanceCache=BalanceCache(),
    val cardError:String?=null,val powerError:String?=null,val washerError:String?=null,val waterError:String?=null,val waterSession:ShowerSession?=null,
    val checkout:CheckoutRecord?=null,val busy:Set<String> = emptySet(),val message:String?=null,val storageIssue:Boolean=false,
    val dormSetup:DormSetup=DormSetup(),val powerSetup:PowerSetup=PowerSetup(),val webSession:CampusWebSession?=null,
    val matchingPower:Boolean=false,val powerChoices:List<CampusPowerCandidate> = emptyList(),val powerMatchIssue:String?=null,
    val waterInspection:String?=null,val pendingWaterHistory:Int=0,val allowsDebtShower:Boolean=false,val debtShowerTurnOffUnstored:Boolean=false,
    val schoolAccount:SchoolAccount?=null,val loginError:String?=null,val loginBlock:SchoolLoginBlock?=null,val loginClearPasswordTick:Int=0,
    val laundryLoginError:String?=null,val laundrySmsSent:Boolean=false,
    val cardRecords:CardRecordsUiState=CardRecordsUiState(),
    val cloudWater:CloudWaterUiState=CloudWaterUiState(),
    val accountSwitchNonce:Int=0) {
    val setupCount get() = (if(campus.configured) 1 else 0)+(if(water.anyWaterConfigured) 1 else 0)
    val unresolvedWater get() = waterSession!=null && waterSession.stage!=ShowerStage.SETTLED
    val unresolvedLaundry get() = checkout!=null && checkout.stage!=CheckoutStage.COMPLETED
    val cloudWaterNeedsCheck get() = water.isCloudWater && (cloudWater.statusUnconfirmed || (cloudWater.startedAt!=null && cloudWater.status?.isConfirmed!=true))
    val activeCloudWater get() = water.isCloudWater && (cloudWater.status?.isUsing==true || cloudWaterNeedsCheck)
    val transactionBusy get() = busy.any { it in setOf("water","verify","order","payment","cancel","orderRefresh","cloudWater") }
}

/** State is retained across Activity recreation; credentials and transaction markers
 * are encrypted before writes. UI never owns network calls or transaction state. */
class CampusViewModel @JvmOverloads constructor(application:Application,
    private val bundledPlatform:WaterSettings? = loadBundledWaterPlatform(application),
    private val powerDirectory:suspend (CampusConfig,PortalDormAddress)->CampusPowerResolution = {c,a->CampusClient().resolvePower(c,a)},
    private val powerMeterReader:suspend (CampusConfig,String)->List<PowerMeter> = {c,b->CampusClient().powerMeters(c,b)},
    suppliedWaterTransport:WaterTransport? = null,
    private val campusApi:CampusClient = CampusClient(),
    suppliedAmmeterTransport:AmmeterTransport? = null,
    private val cloudWaterApi:CloudWaterClient = CloudWaterClient()):AndroidViewModel(application) {
    private val secure=SecureStore(application)
    private val laundryApi=UjingClient()
    private val transport=suppliedWaterTransport ?: BleWaterTransport(application)
    private val ammeterTransport=suppliedAmmeterTransport ?: BleAmmeterTransport(application)
    private val waterController=WaterController(application,transport)
    private val debtOverride=ShowerStartOverrideController(SecureShowerOverrideStore(secure))
    private val sessionRenewer=SchoolSessionRenewer(SecureCredentialStore(secure), campusClient = campusApi)
    private val recordsPrefs=application.getSharedPreferences("campus.records.prefs",android.content.Context.MODE_PRIVATE)
    private var cardHistory:CardHistory?=null
    private var activeCardIdForRecords:String?=null
    private var cardRecordsJob:Job?=null
    private var startupError=false
    private fun read(key:String):JSONObject? = try { secure.get(key)?.let { JSONObject(it.toString(Charsets.UTF_8)) } }
        catch(_:Exception) { startupError=true; null }
    private fun write(key:String,value:JSONObject) { secure.put(key,value.toString().toByteArray()) }
    private fun saveSettings(campus:CampusConfig,water:WaterSettings) {
        // One authenticated ciphertext + one committed preference update: dorm,
        // account and selected controller cannot be half-written independently.
        write("app.settings.v2",JSONObject().put("campus",campus.json()).put("water",water.json()))
    }
    private val checkoutController: LaundryCheckout? = try {
        LaundryCheckout(laundryApi,object:CheckoutStorage {
            override fun load()=secure.get("laundry.checkout")?.let { CheckoutRecord.read(JSONObject(it.toString(Charsets.UTF_8))) }
            override fun save(record:CheckoutRecord) { write("laundry.checkout",record.json()) }
        })
    } catch(_:Exception) { startupError=true; null }
    private val _state=MutableStateFlow(load())
    val state=_state.asStateFlow()
    private val attempts=mutableMapOf<String,Long>()
    private val balanceRefresh=CampusRefreshSchedule()
    init { provisionBundledPlatform();provisionDevelopmentPlatform() }

    private fun provisionBundledPlatform() {
        val current=_state.value
        if(current.water.hasPlatform || current.unresolvedWater || current.storageIssue || current.transactionBusy)return
        val seed=bundledPlatform?.copy(
            cloudGateway=current.water.cloudGateway,
            cloudDeviceCode=current.water.cloudDeviceCode,
            cloudDeviceName=current.water.cloudDeviceName
        ) ?: return
        try {
            saveSettings(current.campus,seed)
            _state.update{it.copy(water=seed)}
        } catch(_:Exception) {notice("热水平台配置暂时无法保存，请保留现有数据并重试")}
    }

    // Developer-controlled test devices can be prepared over their authorized
    // USB connection. This is a separate legacy fallback to the bundled profile.
    private fun provisionDevelopmentPlatform() {
        if(!com.beamjason.xiaorichang.BuildConfig.DEBUG)return
        val file=java.io.File(getApplication<Application>().noBackupFilesDir,"development-water-platform.json")
        if(!file.isFile)return
        val current=_state.value
        if(current.unresolvedWater || current.cloudWater.statusUnconfirmed || current.transactionBusy || current.storageIssue)return
        try {
            if(!current.water.hasPlatform) {
                require(file.length()<=8192)
                val seed=parseDevelopmentPlatform(file.readText()).copy(
                    cloudGateway=current.water.cloudGateway,
                    cloudDeviceCode=current.water.cloudDeviceCode,
                    cloudDeviceName=current.water.cloudDeviceName
                )
                saveSettings(current.campus,seed)
                _state.update{it.copy(water=seed,dormSetup=DormSetup(),message="热水接入已准备，可选择自己的宿舍")}
            }
            check(file.delete())
        } catch(_:Exception) {notice("热水接入准备未完成，请联系内测提供者核对")}
    }

    private fun load():CampusUiState {
        fun <T> parse(key:String,block:(JSONObject)->T):T? = read(key)?.let { try { block(it) } catch(_:Exception) { startupError=true; null } }
        val settings=read("app.settings.v2")
        val campus=if(settings!=null) try {readCampus(settings.getJSONObject("campus"))} catch(_:Exception){startupError=true;CampusConfig()}
            else parse("campus.config",::readCampus) ?: CampusConfig()
        val savedWater=if(settings!=null) try {WaterSettings.read(settings.getJSONObject("water"))} catch(_:Exception){startupError=true;WaterSettings()}
            else parse("water.profile",WaterSettings::read) ?: WaterSettings()
        val pendingCloudWater=parse(CLOUD_WATER_PENDING,PendingCloudWaterStatus::read)
        val water=when {
            pendingCloudWater==null -> savedWater
            pendingCloudWater.belongsTo(campus) -> pendingCloudWater.binding(savedWater)
            else -> {
                startupError=true
                savedWater
            }
        }
        val cloudStartedAt=runCatching {
            secure.get(CLOUD_WATER_CLOCK)?.let {
                CloudShowerClock.read(JSONObject(it.toString(Charsets.UTF_8))).startFor(campus,water)
            }
        }.getOrNull()
        val account=parse("ujing.account",::readAccount)
        val washers=parse("ujing.washers") { j -> val rows=j.getJSONArray("items"); require(rows.length()<=100); (0 until rows.length()).map { SavedWasher.read(rows.getJSONObject(it)) } } ?: emptyList()
        val loadedCache=parse("campus.balance-cache",BalanceCache::read)?.takeIf { it.owner==campus.owner } ?: BalanceCache(owner=campus.owner)
        // Legacy caches lack a card owner; preserve the meter but refresh the card.
        var cache=if(loadedCache.cardOwner==campus.cardOwner)loadedCache else loadedCache.copy(card=null,cardAt=0,cardOwner=campus.cardOwner)
        if(campus.buildingId.isBlank() || campus.meterId.isNotBlank() && cache.power?.id!=campus.meterId)cache=cache.copy(power=null,powerAt=0)
        return CampusUiState(campus,water,account,washers,read("ujing.selection")?.text("id") ?: washers.firstOrNull()?.id,
            cache=cache,waterSession=waterController.session,checkout=checkoutController?.record,pendingWaterHistory=waterController.archivedSessions.size,
            allowsDebtShower=debtOverride.isOn,debtShowerTurnOffUnstored=debtOverride.turnOffUnstored,
            schoolAccount=sessionRenewer.savedAccount(),
            storageIssue=startupError || waterController.blocked,
            message=if(startupError || waterController.blocked) "本机加密记录读取失败，请保留 App 数据并联系开发者核对，暂不可进行交易" else null,
            cardRecords=CardRecordsUiState(span=loadSavedSpan(),includedCategories=loadSavedIncludedCategories()),
            cloudWater=CloudWaterUiState(statusUnconfirmed=pendingCloudWater!=null,startedAt=cloudStartedAt))
    }
    private fun loadSavedSpan():SpendSpan = SpendSpan.fromRaw(recordsPrefs.getString("records.statsSpan",null))
    private fun loadSavedIncludedCategories():Set<CardRecordKind> {
        if(!recordsPrefs.contains("records.statsCategories")) return SpendCategories.defaultIncluded
        val raw=recordsPrefs.getString("records.statsCategories","")?.split(",")?.mapNotNull { CardRecordKind.fromRaw(it.trim()) }?.toSet().orEmpty()
        val included=SpendCategories.all.filter { it !in raw }.toSet()
        return included.ifEmpty { SpendCategories.defaultIncluded }
    }
    private fun saveIncludedCategories(included:Set<CardRecordKind>) {
        val excluded=SpendCategories.all.filter { it !in included }.joinToString(",") { it.rawValue }
        recordsPrefs.edit().putString("records.statsCategories",excluded).apply()
    }
    private fun computeStats(history:CardHistory?,span:SpendSpan,included:Set<CardRecordKind>):SpendStats? {
        val h=history ?: return null
        return SpendStats.make(span,h,TermStart.start(h.todayMillis),included,System.currentTimeMillis())
    }
    private fun clearCardRecordsSession(resetPrefs:Boolean) {
        cardRecordsJob?.cancel(); cardRecordsJob=null
        cardHistory=null; activeCardIdForRecords=null
        if(resetPrefs) recordsPrefs.edit().clear().apply()
        _state.update { it.copy(cardRecords=CardRecordsUiState(span=loadSavedSpan(),includedCategories=loadSavedIncludedCategories())) }
    }
    private fun transactionAllowed() { check(!_state.value.storageIssue) { "加密记录尚未核对，已暂停交易" } }
    private fun action(key:String,block:suspend ()->Unit) {
        if(key in _state.value.busy) return
        _state.update { it.copy(busy=it.busy+key,message=null) }
        viewModelScope.launch {
            try { block() }
            catch(e:CancellationException) {
                if(e !is TimeoutCancellationException) throw e
                val msg="操作超时，请靠近设备或检查网络后重试"
                _state.update { it.copy(message=msg,waterError=if(key=="water") msg else it.waterError) }
            }
            catch(e:Exception) {
                val msg=message(e)
                _state.update { it.copy(message=msg,waterError=if(key=="water") msg else it.waterError) }
            }
            finally { _state.update { it.copy(busy=it.busy-key,waterSession=waterController.session,checkout=checkoutController?.record,
                storageIssue=it.storageIssue || waterController.blocked || checkoutController?.blocked==true) } }
        }
    }
    fun notice(value:String?) { _state.update { it.copy(message=value) } }
    fun resume() { provisionBundledPlatform();provisionDevelopmentPlatform(); refresh(); matchPowerAutomatically(); if(_state.value.checkout?.orderId!=null) refreshOrder(false); selectedWasher()?.let { refreshWasher(it,false) } }
    private fun CampusConfig.sameAccountAs(other:CampusConfig):Boolean =
        configured && other.configured && areaCode==other.areaCode && (
            (cardUnionId.isNotBlank() && other.cardUnionId.isNotBlank() && cardUnionId==other.cardUnionId) ||
                syscustid==other.syscustid
            )
    private fun CampusConfig.sameAmmeterOwnerAs(other:CampusConfig):Boolean =
        if(configured || other.configured) sameAccountAs(other) else owner==other.owner

    private fun applyRenewedCampus(expectedBase:CampusConfig,fresh:CampusConfig) {
        val current=_state.value
        if(current.storageIssue || !current.campus.sameCardSession(expectedBase)) return
        val merged=fresh.copy(
            dorm=fresh.dorm.ifBlank { current.campus.dorm },
            buildingId=fresh.buildingId.ifBlank { current.campus.buildingId },
            meterId=fresh.meterId.ifBlank { current.campus.meterId },
            portalDormAddress=fresh.portalDormAddress.ifBlank { current.campus.portalDormAddress },
            bleMeterName=fresh.bleMeterName.ifBlank { current.campus.bleMeterName }
        )
        val cache=current.cache.copy(owner=merged.owner,cardOwner=merged.cardOwner)
        saveSettings(merged,current.water)
        write("campus.balance-cache",cache.json())
        activeCardIdForRecords=merged.custid.takeIf { it.isNotBlank() }
        _state.update { it.copy(campus=merged,cache=cache,schoolAccount=sessionRenewer.savedAccount()) }
    }

    private suspend fun <T> withAutoRenew(started:CampusConfig, block:suspend (CampusConfig)->T):Pair<CampusConfig,T> {
        return try {
            started to block(started)
        } catch(e:CampusSessionExpiredException) {
            val active=renewCampusSession(started,e)
            active to block(active)
        }
    }

    private suspend fun renewCampusSession(started:CampusConfig, expired:CampusSessionExpiredException):CampusConfig {
        return when(val outcome=sessionRenewer.renewSession(started, { _state.value.campus }, { fresh -> applyRenewedCampus(started,fresh) })) {
            is RenewOutcome.Renewed ->
                _state.value.campus.takeIf { it.sameAccountAs(outcome.campus) } ?: outcome.campus
            is RenewOutcome.Failed -> {
                _state.update { it.copy(schoolAccount=sessionRenewer.savedAccount()) }
                throw outcome.error
            }
            RenewOutcome.NeedsLogin -> {
                CampusWidgetReader.markSessionExpired(getApplication(), true)
                CampusAppWidgetProvider.requestUpdate(getApplication())
                _state.update { it.copy(schoolAccount=sessionRenewer.savedAccount()) }
                throw expired
            }
        }
    }

    fun refresh(force:Boolean=false) {
        val c=_state.value.campus; if(!c.configured) return
        val cardKey="card:${c.cardOwner}"
        val powerKey="power:${c.owner}:${c.buildingId}:${c.meterId}"
        if(balanceRefresh.due(cardKey,force)) action("card") {
            try {
                val (used,value)=withAutoRenew(c) { campusApi.balance(it) }
                val live=_state.value.campus
                if(!live.sameCardSession(used) && !live.sameAccountAs(used)) return@action
                val next=_state.value.cache.copy(owner=live.owner,card=value,cardAt=System.currentTimeMillis(),cardOwner=live.cardOwner); write("campus.balance-cache",next.json()); CampusWidgetReader.markSessionExpired(getApplication(), false); CampusAppWidgetProvider.requestUpdate(getApplication())
                _state.update { it.copy(cache=next,cardError=null,schoolAccount=sessionRenewer.savedAccount()) }
                balanceRefresh.succeeded("card:${live.cardOwner}")
            } catch(e:Exception) {
                if(e is CancellationException) throw e
                if(e !is CampusSessionExpiredException) {
                    CampusWidgetReader.markSyncFailed(getApplication(), true)
                    CampusAppWidgetProvider.requestUpdate(getApplication())
                }
                val live=_state.value.campus
                if(live.sameCardSession(c) || (c.cardUnionId.isNotBlank() && live.cardUnionId==c.cardUnionId)) {
                    _state.update { it.copy(cardError=message(e),schoolAccount=sessionRenewer.savedAccount()) }
                }
            }
        }
        if(c.buildingId.isNotBlank() && !c.isBleAmmeter && balanceRefresh.due(powerKey,force)) action("power") {
            try {
                val (used,value)=withAutoRenew(c) { campusApi.electricity(it) }
                val live=_state.value.campus
                if(!live.sameAccountAs(used) || live.buildingId!=used.buildingId || live.meterId!=used.meterId) return@action
                val next=_state.value.cache.copy(owner=live.owner,power=value,powerAt=System.currentTimeMillis()); write("campus.balance-cache",next.json()); CampusWidgetReader.markSessionExpired(getApplication(), false); CampusAppWidgetProvider.requestUpdate(getApplication())
                _state.update { it.copy(cache=next,powerError=null,schoolAccount=sessionRenewer.savedAccount()) }
                balanceRefresh.succeeded("power:${live.owner}:${live.buildingId}:${live.meterId}")
            } catch(e:Exception) {
                if(e is CancellationException) throw e
                if(e !is CampusSessionExpiredException) {
                    CampusWidgetReader.markSyncFailed(getApplication(), true)
                    CampusAppWidgetProvider.requestUpdate(getApplication())
                }
                val live=_state.value.campus
                if(live==c || (c.cardUnionId.isNotBlank() && live.cardUnionId==c.cardUnionId && live.buildingId==c.buildingId && live.meterId==c.meterId)) {
                    _state.update { it.copy(powerError=message(e),schoolAccount=sessionRenewer.savedAccount()) }
                }
            }
        }
    }
    fun clearLoginError() { _state.update { it.copy(loginError=null,loginBlock=null) } }
    fun clearSavedPassword() {
        viewModelScope.launch {
            try {
                val updated=sessionRenewer.clearSavedPassword()
                _state.update { it.copy(schoolAccount=updated,message="已清除本机保存的密码") }
            } catch(e:CancellationException) {
                throw e
            } catch(_:Exception) {
                _state.update { it.copy(message="清除保存的密码失败，请重试") }
            }
        }
    }
    fun pauseSavedSchoolAccount(expectedAccount:String?=null) {
        viewModelScope.launch {
            runCatching {
                val updated=sessionRenewer.pauseSavedAccount(expectedAccount)
                _state.update { it.copy(schoolAccount=updated) }
            }
        }
    }
    private data class PersistedCampusLogin(val campus:CampusConfig,val accountChanged:Boolean)
    private fun clearAcademicDataOnAccountSwitch() {
        runCatching { TimetableStore(secure).clear() }
        runCatching { ExamStore(secure).clear() }
    }
    fun loginWithPassword(account:String,password:String,savePassword:Boolean,onSaved:(CampusConfig)->Unit={}) {
        if("login" in _state.value.busy) return
        _state.update { it.copy(busy=it.busy+"login",loginError=null,loginBlock=null,message=null) }
        viewModelScope.launch {
            try {
                transactionAllowed()
                check(!_state.value.transactionBusy && !_state.value.unresolvedWater && !_state.value.unresolvedLaundry) { "请先完成或核对当前订单，再更换学校账号" }
                var persisted:PersistedCampusLogin?=null
                val result=sessionRenewer.loginWithPassword(account,password,savePassword,_state.value.campus.takeIf { it.configured }) { pending ->
                    persisted=persistCampusLogin(pending.campus)
                }
                val changed=persisted?.accountChanged==true
                if(changed) clearAcademicDataOnAccountSwitch()
                _state.update {
                    it.copy(
                        schoolAccount=result.account,
                        accountSwitchNonce=if(changed) it.accountSwitchNonce+1 else it.accountSwitchNonce
                    )
                }
                finishCampusLogin(persisted?.campus ?: result.campus, onSaved)
            } catch(e:CancellationException) {
                throw e
            } catch(e:SchoolLoginFailure) {
                val block=(e as? SchoolLoginFailure.CannotLoginDirectly)?.block
                _state.update {
                    it.copy(
                        loginError=e.message ?: "暂时无法直接登录，请稍后重试",
                        loginBlock=block,
                        loginClearPasswordTick=if(e.keepsTypedPassword) it.loginClearPasswordTick else it.loginClearPasswordTick+1
                    )
                }
            } catch(e:Exception) {
                _state.update { it.copy(loginError=message(e),loginBlock=null) }
            } finally {
                _state.update { it.copy(busy=it.busy-"login") }
            }
        }
    }
    fun acceptLogin(c:CampusConfig,onSaved:()->Unit={}) = action("login") {
        val persisted=sessionRenewer.runWebLogin {
            persistCampusLogin(c)
        }
        if(persisted.accountChanged) clearAcademicDataOnAccountSwitch()
        _state.update {
            it.copy(
                schoolAccount=sessionRenewer.savedAccount(),
                accountSwitchNonce=if(persisted.accountChanged) it.accountSwitchNonce+1 else it.accountSwitchNonce
            )
        }
        finishCampusLogin(persisted.campus) { onSaved() }
    }
    private fun persistCampusLogin(c:CampusConfig):PersistedCampusLogin {
        transactionAllowed()
        check(!_state.value.transactionBusy && !_state.value.unresolvedWater && !_state.value.unresolvedLaundry) { "请先完成或核对当前订单，再更换学校账号" }
        cancelPowerMatching()
        val old=_state.value.campus
        val own=c.copy(dorm=PortalDormAddress.parse(c.portalDormAddress)?.shortRoom.orEmpty())
        val moved=PortalDormAddress.hasMoved(old.portalDormAddress,c.portalDormAddress)
        val samePerson=old.configured && old.areaCode==c.areaCode && (
            (old.cardUnionId.isNotBlank() && c.cardUnionId.isNotBlank() && old.cardUnionId==c.cardUnionId) ||
                (old.syscustid==c.syscustid)
            )
        val next=if(!moved && samePerson) own.copy(dorm=old.dorm.ifBlank{own.dorm},buildingId=old.buildingId,meterId=old.meterId,portalDormAddress=c.portalDormAddress.ifBlank{old.portalDormAddress},bleMeterName=old.bleMeterName) else own
        val changed=!samePerson
        val activeCloud=_state.value.cloudWater.statusUnconfirmed || _state.value.cloudWater.status?.isUsing==true || _state.value.cloudWaterNeedsCheck
        check(!changed || !activeCloud) { "请先用原学校账号停水或核对当前水表状态" }
        val keepPendingCloud=!changed && activeCloud
        val clearCloud=(changed || moved) && !keepPendingCloud
        val oldWater=_state.value.water
        val water=if((changed || moved) && oldWater.access!=null) {
            if(keepPendingCloud) WaterSettings(cloudGateway=oldWater.cloudGateway,cloudDeviceCode=oldWater.cloudDeviceCode,cloudDeviceName=oldWater.cloudDeviceName) else WaterSettings()
        } else if(changed || moved) {
            oldWater.copy(
                studentId="",schoolId="",machineId="",address=null,room="",
                cloudGateway=if(clearCloud) "" else oldWater.cloudGateway,
                cloudDeviceCode=if(clearCloud) "" else oldWater.cloudDeviceCode,
                cloudDeviceName=if(clearCloud) "" else oldWater.cloudDeviceName
            )
        } else oldWater
        saveSettings(next,water)
        if(clearCloud) clearCloudShowerClock()
        if(changed || !old.sameCardSession(next)) clearCardRecordsSession(resetPrefs=changed)
        _state.update { it.copy(campus=next,water=water,waterInspection=null,cloudWater=if(clearCloud) CloudWaterUiState() else it.cloudWater.copy(error=null,needsCampusLogin=false),loginError=null,loginBlock=null,
            cache=if(changed) BalanceCache(owner=next.owner,cardOwner=next.cardOwner) else {
                val card=if(it.cache.cardOwner!=next.cardOwner) it.cache.copy(owner=next.owner,card=null,cardAt=0,cardOwner=next.cardOwner) else it.cache.copy(owner=next.owner,cardOwner=next.cardOwner)
                if(moved) card.copy(power=null,powerAt=0) else card
            },cardError=null,powerError=null,webSession=null,dormSetup=DormSetup(),message="学校账号已保存") }
        attempts.clear();balanceRefresh.clear()
        CampusWidgetReader.markSessionExpired(getApplication(), false)
        CampusAppWidgetProvider.requestUpdate(getApplication())
        return PersistedCampusLogin(next,changed)
    }
    private suspend fun finishCampusLogin(next:CampusConfig,onSaved:(CampusConfig)->Unit) {
        matchPowerAutomatically()
        try {ensureWaterAccess(next)}catch(e:Exception){if(e is CancellationException)throw e;notice("学校账号已保存；热水自动连接暂未完成，请在宿舍页面重试")}
        onSaved(next); refresh(true)
    }
    private suspend fun ensureWaterAccess(c:CampusConfig) {
        transactionAllowed();check(!_state.value.unresolvedWater){"请先核对当前热水会话"}
        val old=_state.value.water
        if(old.hasPlatform && old.access==null)return
        val seed=bundledPlatform ?: error("当前安装包未包含热水平台配置，请更新完整版本")
        val identity=if(old.access!=null) withAutoRenew(c) { campusApi.readDormIdentity(it,seed.platform()) }.second else null
        val current=_state.value
        check(current.campus.sameDormSession(c) || current.campus.sameAccountAs(c)){"账号或宿舍已变化，请重新读取"}
        check(current.water==old){"热水配置已变化，请重试"}
        val next=(if(identity!=null)migrateWaterToDirect(old,seed,identity,c.waterAccessOwner(),_state.value.unresolvedWater) else seed).copy(
            cloudGateway=old.cloudGateway,
            cloudDeviceCode=old.cloudDeviceCode,
            cloudDeviceName=old.cloudDeviceName
        )
        saveSettings(current.campus,next);_state.update{it.copy(water=next,dormSetup=DormSetup(),waterInspection=null)}
    }
    fun exportPersonalWaterConfigJson():String {
        transactionAllowed()
        return exportPersonalWaterConfig(_state.value.water)
    }

    fun importConfig(text:String,platformOnly:Boolean=false) = action("import") {
        transactionAllowed(); require(text.toByteArray().size<=65536); check(!_state.value.unresolvedWater && !_state.value.transactionBusy) { "请先核对当前热水会话" }
        check(!_state.value.cloudWater.statusUnconfirmed) { "请先核对当前水表状态" }
        check(_state.value.cloudWater.status?.isUsing != true) { "当前水表正在出水，请先停水后再切换" }
        val w=if(platformOnly) {
            check(!_state.value.water.configured && !_state.value.water.bleRoomBound){"当前已绑定热水，请使用原有配置"}
            parseWaterPlatformImport(text)
        } else {
            val root=JSONObject(text); val raw=root.optJSONObject("water") ?: root.optJSONObject("platform") ?: root
            mergePersonalWaterBackup(WaterSettings.read(raw), bundledPlatform ?: _state.value.water)
        }
        require(w.hasPlatform) { "请选择热水接入文件或本人 waterconfig 文件" }
        require(w.secret.length<=256 && w.sid.length<=128 && w.bleName.length<=64)
        // Imported MAC/address is never treated as physically verified.
        val validCloudGw=CloudWaterGateway.fromCode(w.cloudGateway)?.code.orEmpty()
        val validCloudCode=if(validCloudGw.isNotBlank()) {
            try { CloudWaterProtocol.extractDeviceCode(w.cloudDeviceCode) } catch(_:Exception) { "" }
        } else ""
        val safe=w.copy(
            address=null,
            serverMac=null,
            room=w.room.trim().take(64).filterNot(Char::isISOControl),
            cloudGateway=if(platformOnly || validCloudCode.isBlank()) "" else validCloudGw,
            cloudDeviceCode=if(platformOnly) "" else validCloudCode,
            cloudDeviceName=if(platformOnly || validCloudCode.isBlank()) "" else w.cloudDeviceName.trim().take(64).filterNot(Char::isISOControl)
        )
        if(safe.machineId.isNotBlank() || safe.studentId.isNotBlank()) safe.profile().validate()
        saveSettings(_state.value.campus,safe)
        clearCloudShowerClock()
        _state.update { it.copy(water=safe,dormSetup=DormSetup(),waterInspection=null,cloudWater=CloudWaterUiState(),message=if(safe.configured) "个人热水配置已导入" else "热水配置已导入，可继续选择自己的宿舍") }
    }
    fun loadDorm() = action("dorm") {
        require(_state.value.campus.configured) { "请先登录学校账号" }
        ensureWaterAccess(_state.value.campus)
        val s=_state.value
        check(!s.unresolvedWater) { "当前有未完成热水会话，暂不能更换设备" }
        check(s.water.access==null){"请更新完整版本后重新登录学校账号"}
        var skippedIdentityCheck=false
        val (usedCampus,identity)=try {
            withAutoRenew(s.campus) { campusApi.readDormIdentity(it,s.water.platform()) }
        } catch(_:CampusServiceRejectedException) {
            skippedIdentityCheck=true
            val currentCampus=_state.value.campus.takeIf { it.sameAccountAs(s.campus) } ?: s.campus
            val fallbackSchool=s.water.schoolId.takeIf {
                s.water.studentId.isNotBlank() && it.matches(Regex("[A-Za-z0-9.-]{1,64}"))
            } ?: CampusClient.DEFAULT_WATER_SCHOOL_ID
            currentCampus to DormIdentity(s.water.studentId, fallbackSchool)
        }
        val root=campusApi.dormOptions(identity.schoolId,false,s.water.platform())
        var draft=autoSingleDorm(s,DormSetup(identity=identity,levels=listOf(root)))
        val address=PortalDormAddress.parse(usedCampus.portalDormAddress)
        if(address!=null) {
            while(draft.path.size<4) {
                val level=draft.path.size
                val option=draft.levels.getOrNull(level)?.filter{address.matches(it.name,level)}?.singleOrNull() ?: break
                val path=draft.path+option
                draft=if(level==3)draft.copy(path=path,machines=campusApi.waterMachines(option.id,identity.schoolId,s.water.platform()))
                    else draft.copy(path=path,levels=draft.levels+listOf(campusApi.dormOptions(option.id,level==2,s.water.platform())))
            }
            if(draft.path.size==4 && draft.path.withIndex().all{(level,option)->address.matches(option.name,level)}) {
                draft=draft.copy(autoMatched=true,selected=draft.machines.singleOrNull())
            }
        }
        check((_state.value.campus.sameDormSession(usedCampus) || _state.value.campus.sameAccountAs(usedCampus)) && _state.value.water==s.water) { "学校账号或宿舍已变化，请重新读取" }
        val skipNotice=if(identity.studentId.isBlank()) "已跳过余额限制读取宿舍列表，实际开水前会自动补全身份" else "已跳过余额限制读取宿舍列表，将沿用当前热水身份"
        _state.update { it.copy(dormSetup=draft,message=if(skippedIdentityCheck) skipNotice else it.message) }
        require(root.isNotEmpty()) { "学校未返回宿舍列表，请稍后重试" }
    }
    private var powerMatch:Job?=null
    private var powerScope:CampusPowerMatchScope?=null
    private fun cancelPowerMatching() {
        powerMatch?.cancel();powerMatch=null;powerScope=null
        _state.update{it.copy(matchingPower=false,powerChoices=emptyList(),powerMatchIssue=null)}
    }
    fun matchPowerAutomatically(retry:Boolean=false) {
        val s=_state.value;val c=s.campus
        val address=PortalDormAddress.parse(c.portalDormAddress) ?: return
        if(!c.configured || c.buildingId.isNotBlank() || s.matchingPower || s.storageIssue || (!retry && s.powerChoices.isNotEmpty()))return
        val now=System.currentTimeMillis()
        if(!retry && now-(attempts["powerMatch"] ?: 0)<300_000)return
        cancelPowerMatching();attempts["powerMatch"]=now
        val scope=CampusPowerMatchScope(c);powerScope=scope
        _state.update{it.copy(matchingPower=true)}
        powerMatch=viewModelScope.launch {
            try {
                val result=withTimeout(60_000){powerDirectory(c,address)}
                if(!scope.accepts(_state.value.campus))return@launch
                _state.update{it.copy(matchingPower=false,powerChoices=result.choices,powerMatchIssue=if(result.suggestion==null && result.choices.isEmpty())"未找到一卡通电表，可手动选择位置；若宿舍使用独立蓝牙电表，请在绑定页切换为「乐校通蓝牙电表」。" else null)}
                result.suggestion?.let{applyAutomaticPower(it,scope)}
            } catch(e:Exception) {
                if(e is CancellationException && e !is TimeoutCancellationException)throw e
                if(scope.accepts(_state.value.campus))_state.update{it.copy(matchingPower=false,powerMatchIssue=if(e is TimeoutCancellationException)"电表匹配超时，请稍后重试。" else message(e))}
            }
        }
    }
    fun choosePowerApartment(candidate:CampusPowerCandidate) {
        val s=_state.value;val scope=powerScope ?: return
        val address=PortalDormAddress.parse(s.campus.portalDormAddress) ?: return
        if(s.matchingPower || candidate !in s.powerChoices || !scope.accepts(s.campus))return
        _state.update{it.copy(matchingPower=true,powerMatchIssue=null)}
        powerMatch=viewModelScope.launch {
            try {
                val result=withTimeout(20_000){selectCampusPower(candidate,address){powerMeterReader(s.campus,it)}}
                if(!scope.accepts(_state.value.campus))return@launch
                _state.update{it.copy(matchingPower=false)}
                if(result!=null)applyAutomaticPower(result,scope)
                else _state.update{it.copy(powerMatchIssue="该位置未返回唯一的本寝室电表，请核对公寓或手动选择。")}
            } catch(e:Exception) {
                if(e is CancellationException && e !is TimeoutCancellationException)throw e
                if(scope.accepts(_state.value.campus))_state.update{it.copy(matchingPower=false,powerMatchIssue=message(e))}
            }
        }
    }
    private fun applyAutomaticPower(power:CampusPowerSuggestion,scope:CampusPowerMatchScope) {
        val s=_state.value;if(!scope.accepts(s.campus) || s.storageIssue)return
        val c=s.campus.copy(buildingId=power.building,meterId=power.meter.id)
        val cache=s.cache.copy(owner=c.owner,power=power.meter,powerAt=System.currentTimeMillis())
        // The meter is derived from this cache. Commit the cache first so a
        // failed write cannot leave a hidden meter binding in saved settings.
        write("campus.balance-cache",cache.json());saveSettings(c,s.water)
        CampusAppWidgetProvider.requestUpdate(getApplication())
        powerScope=null
        _state.update{it.copy(campus=c,cache=cache,matchingPower=false,powerChoices=emptyList(),powerMatchIssue=null,powerError=null)}
    }
    fun chooseDorm(option:Option,level:Int) = action("dorm") {
        val s=_state.value; check(!s.unresolvedWater); val d=s.dormSetup; val who=d.identity ?: error("请先读取本人宿舍信息")
        require(level in 0..3 && d.levels.getOrNull(level)?.contains(option)==true)
        val path=d.path.take(level)+option
        if(level==3) {
            val machines=campusApi.waterMachines(option.id,who.schoolId,s.water.platform())
            check(_state.value.campus.sameDormSession(s.campus) && _state.value.water==s.water)
            _state.update { it.copy(dormSetup=d.copy(path=path,levels=d.levels.take(4),machines=machines,selected=machines.singleOrNull(),candidates=emptyList(),verifiedAddress=null,readIdentities=emptyMap(),checkingAddress=null,suggestedPower=null,autoMatched=false,matchingPower=false)) }
            require(machines.isNotEmpty()) { "该寝室未返回水控，请重新核对房间" }
        } else {
            val next=campusApi.dormOptions(option.id,level==2,s.water.platform())
            val draft=autoSingleDorm(s,d.copy(path=path,levels=d.levels.take(level+1)+listOf(next),machines=emptyList(),selected=null,candidates=emptyList(),verifiedAddress=null,readIdentities=emptyMap(),checkingAddress=null,suggestedPower=null,autoMatched=false,matchingPower=false))
            check(_state.value.campus.sameDormSession(s.campus) && _state.value.water==s.water)
            _state.update { it.copy(dormSetup=draft) }
        }
    }
    private suspend fun autoSingleDorm(s:CampusUiState,initial:DormSetup):DormSetup {
        var d=initial
        while(d.path.size<4) {
            val level=d.path.size;val only=d.levels.getOrNull(level)?.singleOrNull() ?: break
            val path=d.path+only
            d=if(level==3) {
                val machines=campusApi.waterMachines(only.id,d.identity!!.schoolId,s.water.platform())
                d.copy(path=path,machines=machines,selected=machines.singleOrNull())
            } else d.copy(path=path,levels=d.levels+listOf(campusApi.dormOptions(only.id,level==2,s.water.platform())))
        }
        // Selection remains a draft; the user must still save the room.
        return d
    }
    fun selectMachine(m:DormWater) {
        val d=_state.value.dormSetup; if(m !in d.machines) return
        _state.update { it.copy(dormSetup=d.copy(selected=m,candidates=emptyList(),verifiedAddress=null,readIdentities=emptyMap(),checkingAddress=null)) }
    }
    fun scanWater() = action("verify") {
        val s=_state.value
        check(s.busy.none { it in setOf("water","order","payment","cancel") } && !s.unresolvedWater)
        val machine=s.dormSetup.selected ?: error("请先选择学校返回的水控")
        val hintMac=normalizeBluetoothAddress(machine.bleName)
        val scanned=transport.scanCandidates(s.water.bleName,hintMac).ifEmpty { transport.scanCandidates(s.water.bleName,hintMac) }
        val found=if(hintMac!=null && scanned.none { normalizeBluetoothAddress(it.address)==hintMac }) {
            scanned + listOf(BleCandidate(hintMac,s.water.bleName,0))
        } else scanned
        fun stillCurrent() = _state.value.campus.sameDormSession(s.campus) && _state.value.water==s.water && _state.value.dormSetup.selected==machine
        check(stillCurrent()){ "宿舍已变化，请重新扫描" }
        _state.update { it.copy(dormSetup=it.dormSetup.copy(candidates=found,verifiedAddress=null,readIdentities=emptyMap(),checkingAddress=null)) }
        require(found.isNotEmpty()) { "未发现水控，请靠近设备、打开蓝牙后重试" }
        var sawBusy=false
        try {
            for((index,candidate) in found.take(16).withIndex()) {
                check(stillCurrent()){ "宿舍已变化，请重新扫描" }
                _state.update{it.copy(dormSetup=it.dormSetup.copy(checkingAddress=candidate.address,checkingIndex=index+1))}
                val actual=try {
                    withTimeoutOrNull(24_000) {
                        transport.connect(s.water.bleName,candidate.address)
                        val frame=transport.exchange(byteArrayOf(0xAA.toByte()))
                        if(frame.contentEquals(byteArrayOf(0xA5.toByte()))) { sawBusy=true; null }
                        else com.beamjason.xiaorichang.core.WaterProtocol.identity(frame)
                    }
                } catch(e:CancellationException){if(e !is TimeoutCancellationException)throw e;null}
                  catch(_:Exception){null}
                finally {transport.disconnect()}
                check(stillCurrent()){ "宿舍已变化，请重新扫描" }
                if(actual!=null) {
                    val matches=actual.equals(machine.machineId,true)
                    _state.update {it.copy(dormSetup=it.dormSetup.copy(readIdentities=it.dormSetup.readIdentities+(candidate.address to actual),verifiedAddress=if(matches)candidate.address else null))}
                    if(matches){notice("已找到本宿舍水控并核对编号");return@action}
                }
            }
            notice(when {
                found.size>16 -> "附近同名设备较多，请更靠近自己的水控后重试"
                sawBusy -> "附近有水控正在使用（暂时无法读取编号），请确认本宿舍水控空闲后重试"
                else -> "未找到匹配的宿舍水控，请靠近设备后重试"
            })
        } finally {_state.update{it.copy(dormSetup=it.dormSetup.copy(checkingAddress=null,checkingIndex=0))}}
    }
    fun verifyWater(candidate:BleCandidate) = action("verify") {
        val s=_state.value; check(!s.unresolvedWater && s.busy.none { it in setOf("water","order","payment","cancel","orderRefresh") }); val m=s.dormSetup.selected ?: error("请先选择学校返回的水控")
        require(candidate in s.dormSetup.candidates)
        fun stillCurrent():Boolean {
            val current=_state.value
            return !current.unresolvedWater && current.busy.none { it in setOf("water","order","payment","cancel","orderRefresh") } && current.campus.sameDormSession(s.campus) &&
                current.water==s.water && current.dormSetup.selected==m && candidate in current.dormSetup.candidates
        }
        try {
            val actual=withTimeoutOrNull(24_000) {
                transport.connect(s.water.bleName,candidate.address)
                com.beamjason.xiaorichang.core.WaterProtocol.identity(transport.exchange(byteArrayOf(0xAA.toByte())))
            } ?: error("读取水控编号超时，请靠近设备后重试")
            check(stillCurrent()) { "宿舍或水控已变化，请重新核对" }
            require(actual.equals(m.machineId,true)) { "这台蓝牙水控与所选编号不一致，请选择另一台" }
            _state.update { it.copy(dormSetup=it.dormSetup.copy(verifiedAddress=candidate.address,readIdentities=it.dormSetup.readIdentities+(candidate.address to actual)),message="已通过蓝牙读取并核对水控编号") }
        } finally { transport.disconnect() }
    }
    fun saveDorm(onSaved:()->Unit={}) = action("saveDorm") {
        transactionAllowed(); val s=_state.value; check(!s.unresolvedWater && !s.transactionBusy)
        check(!s.cloudWater.statusUnconfirmed) { "请先核对当前水表状态" }
        check(s.cloudWater.status?.isUsing != true) { "当前水表正在出水，请先停水后再切换" }
        val d=s.dormSetup; val m=d.selected ?: error("请选择自己的水控"); val who=d.identity ?: error("本人身份尚未读取")
        require(d.path.size==4); val room=d.path[1].name+d.path[3].name
        check(s.water.access==null){"请先更新热水连接"}
        val retained=previouslyVerifiedAddress(s.water,who.studentId,who.schoolId,m.machineId,room)
        val water=s.water.copy(studentId=who.studentId,schoolId=who.schoolId,machineId=m.machineId,address=d.verifiedAddress ?: retained,room=room,serverMac=normalizeBluetoothAddress(m.bleName),cloudGateway="",cloudDeviceCode="",cloudDeviceName="")
        if(who.studentId.isNotBlank()) water.profile().validate()
        else require(water.bleRoomBound) { "宿舍水控参数异常，请重新选择" }
        val address=PortalDormAddress.parse(s.campus.portalDormAddress)
        val keepPower=address?.keepsPowerBinding(d.path.map{it.name},s.campus.dorm,s.cache.power?.room)==true
        if(!keepPower)cancelPowerMatching()
        val c=s.campus.copy(dorm=room,buildingId=if(keepPower)s.campus.buildingId else "",meterId=if(keepPower)s.campus.meterId else "",bleMeterName=if(keepPower)s.campus.bleMeterName else "")
        val cache=if(keepPower)s.cache else s.cache.copy(power=null,powerAt=0)
        // Invalidate the derived cache first. If this write fails, the
        // authoritative account/dorm/controller remain unchanged. A crash
        // after it succeeds can only discard cached balances, not leave a
        // newly saved controller hidden behind stale in-memory settings.
        write("campus.balance-cache",cache.json());saveSettings(c,water)
        clearCloudShowerClock()
        _state.update { it.copy(water=water,campus=c,cache=cache,waterInspection=null,cloudWater=CloudWaterUiState(),message=when {
            who.studentId.isBlank() -> "宿舍和水控已保存，开水前会自动补全身份（需余额正常）"
            water.address!=null -> "宿舍和已核对水控已保存"
            else -> "宿舍已保存，首次开始时会读取并核对水控编号"
        }) }
        onSaved()
    }
    fun loadPower() = action("powerSetup") {
        val c=_state.value.campus; require(c.configured) { "请先登录学校账号" }
        val (used,values)=withAutoRenew(c) { campusApi.powerBuildings(it) }
        check(_state.value.campus==used || _state.value.campus.sameAccountAs(used)) { "账号已变化，请重新读取" }
        _state.update { it.copy(powerSetup=PowerSetup(options=values)) }
    }
    fun choosePower(option:Option) = action("powerSetup") {
        val s=_state.value; require(option in s.powerSetup.options)
        val (used,children)=withAutoRenew(s.campus) { campusApi.powerBuildings(it,option.id) }
        val (used2,meters)=if(children.isEmpty()) withAutoRenew(used) { campusApi.powerMeters(it,option.id) } else used to emptyList()
        check(_state.value.campus==used2 || _state.value.campus.sameAccountAs(used2)) { "账号已变化，请重新读取" }
        _state.update { it.copy(powerSetup=PowerSetup(children,s.powerSetup.path+option,meters)) }
        require(children.isNotEmpty() || meters.isNotEmpty()) { "此位置未返回一卡通电表，请重新选择位置；若宿舍使用独立蓝牙电表，可切换为乐校通蓝牙模式" }
    }
    fun saveMeter(m:PowerMeter) = action("saveMeter") {
        transactionAllowed()
        val s=_state.value; require(m in s.powerSetup.meters); val building=s.powerSetup.path.lastOrNull()?.id ?: error("位置未确认")
        cancelPowerMatching()
        val c=s.campus.copy(buildingId=building,meterId=m.id,bleMeterName=""); saveSettings(c,s.water)
        _state.update {it.copy(campus=c)}
        val cache=s.cache.copy(power=m,powerAt=System.currentTimeMillis()); write("campus.balance-cache",cache.json())
        CampusWidgetReader.markSessionExpired(getApplication(), false)
        CampusAppWidgetProvider.requestUpdate(getApplication())
        _state.update { it.copy(campus=c,cache=cache,powerError=null,message="宿舍电表已绑定") }
    }
    fun scanBleAmmeters() = action("powerScan") {
        transactionAllowed()
        val s=_state.value
        check("water" !in s.busy && "verify" !in s.busy && !s.transactionBusy) { "当前有进行中的交易或蓝牙操作，请稍后再扫描电表" }
        check("power" !in s.busy) { "正在读取电表，请稍候" }
        val c=s.campus
        val expectedName=AmmeterProtocol.expectedBleMeterName(c.portalDormAddress)
            ?: c.bleMeterName.takeIf(String::isNotBlank)
        val hintAddress=c.meterId.takeIf { c.isBleAmmeter && it.isNotBlank() }
        val scanned=ammeterTransport.scanAmmeters(expectedName,hintAddress)
            .ifEmpty { ammeterTransport.scanAmmeters(expectedName,hintAddress) }
        if(!_state.value.campus.sameAmmeterOwnerAs(c)) return@action
        _state.update { it.copy(powerSetup=it.powerSetup.copy(bleCandidates=scanned)) }
        if(scanned.isEmpty()) {
            val hint=expectedName?.let { "（$it）" } ?: ""
            notice("未扫描到附近的蓝牙电表$hint，请靠近电表后重试")
        } else {
            notice("已扫描到 ${scanned.size} 个蓝牙电表，点击即可读取并绑定")
        }
    }
    fun bindAndReadBleAmmeter(candidate:BleCandidate) = action("power") {
        transactionAllowed()
        val startedState=_state.value
        check("water" !in startedState.busy && "verify" !in startedState.busy && !startedState.transactionBusy) { "当前有进行中的交易或蓝牙操作，请稍后再读取电表" }
        check("powerScan" !in startedState.busy) { "正在扫描蓝牙电表，请稍候" }
        val startedCampus=startedState.campus
        val normalized=normalizeBluetoothAddress(candidate.address) ?: error("无效电表蓝牙地址")
        val reading=try {
            ammeterTransport.readMeter(normalized)
        } catch(e:Exception) {
            if(e is CancellationException && e !is TimeoutCancellationException) throw e
            if(_state.value.campus.sameAmmeterOwnerAs(startedCampus)) {
                _state.update { it.copy(powerError=message(e)) }
            }
            throw e
        }
        val live=_state.value
        if(live.storageIssue || !live.campus.sameAmmeterOwnerAs(startedCampus)) return@action
        val meterName=candidate.name.takeIf { it.isNotBlank() && it != "蓝牙电表" }
            ?: AmmeterProtocol.expectedBleMeterName(live.campus.portalDormAddress)
            ?: live.campus.bleMeterName.ifBlank { "蓝牙电表" }
        val meter=PowerMeter(
            id=normalized,
            room=meterName,
            remaining=reading.totalKwh,
            balance=reading.balanceYuan,
            yesterday=null,
            meterAt=reading.userNo
        )
        cancelPowerMatching()
        val nextCampus=live.campus.copy(
            buildingId=AmmeterProtocol.BLE_BUILDING_ID,
            meterId=normalized,
            bleMeterName=meterName
        )
        val nextCache=live.cache.copy(owner=nextCampus.owner,power=meter,powerAt=System.currentTimeMillis())
        write("campus.balance-cache",nextCache.json())
        saveSettings(nextCampus,live.water)
        CampusWidgetReader.markSyncFailed(getApplication(), false)
        CampusAppWidgetProvider.requestUpdate(getApplication())
        _state.update {
            it.copy(
                campus=nextCampus,
                cache=nextCache,
                powerError=null,
                powerSetup=it.powerSetup.copy(bleSelectedAddress=normalized),
                message="蓝牙电表读取成功：$meterName · 余额 ¥${reading.balanceYuan}"
            )
        }
    }
    fun refreshBleAmmeter() = action("power") {
        transactionAllowed()
        val startedState=_state.value
        check("water" !in startedState.busy && "verify" !in startedState.busy && !startedState.transactionBusy) { "当前有进行中的交易或蓝牙操作，请稍后再读取电表" }
        check("powerScan" !in startedState.busy) { "正在扫描蓝牙电表，请稍候" }
        val startedCampus=startedState.campus
        check(startedCampus.isBleAmmeter) { "当前未绑定蓝牙电表" }
        val meterName=startedCampus.bleMeterName.ifBlank {
            AmmeterProtocol.expectedBleMeterName(startedCampus.portalDormAddress).orEmpty()
        }
        var targetAddress=normalizeBluetoothAddress(startedCampus.meterId)
        val reading=try {
            if(targetAddress!=null) {
                try {
                    ammeterTransport.readMeter(targetAddress)
                } catch(firstError:Exception) {
                    if(firstError is CancellationException && firstError !is TimeoutCancellationException) throw firstError
                    val rescanned=ammeterTransport.scanAmmeters(meterName.ifBlank { null }, targetAddress)
                    val fallback=rescanned.firstOrNull()?.let { normalizeBluetoothAddress(it.address) }
                    if(fallback!=null && fallback!=targetAddress) {
                        targetAddress=fallback
                        ammeterTransport.readMeter(fallback)
                    } else throw firstError
                }
            } else {
                val scanned=ammeterTransport.scanAmmeters(meterName.ifBlank { null }, null)
                val chosen=scanned.firstOrNull() ?: error("未扫描到绑定的蓝牙电表，请靠近宿舍后重试")
                targetAddress=normalizeBluetoothAddress(chosen.address) ?: error("无效电表蓝牙地址")
                ammeterTransport.readMeter(targetAddress!!)
            }
        } catch(e:Exception) {
            if(e is CancellationException && e !is TimeoutCancellationException) throw e
            if(_state.value.campus.sameAmmeterOwnerAs(startedCampus)) {
                _state.update { it.copy(powerError=message(e)) }
            }
            throw e
        }
        val live=_state.value
        if(live.storageIssue || !live.campus.sameAmmeterOwnerAs(startedCampus) || !live.campus.isBleAmmeter || live.campus.meterId!=startedCampus.meterId) return@action
        val resolvedName=meterName.ifBlank { live.cache.power?.room ?: "蓝牙电表" }
        val resolvedId=targetAddress ?: live.campus.meterId
        val nextCampus=live.campus.copy(meterId=resolvedId,bleMeterName=resolvedName)
        val nextMeter=PowerMeter(
            id=resolvedId,
            room=resolvedName,
            remaining=reading.totalKwh,
            balance=reading.balanceYuan,
            yesterday=null,
            meterAt=reading.userNo
        )
        val nextCache=live.cache.copy(owner=nextCampus.owner,power=nextMeter,powerAt=System.currentTimeMillis())
        write("campus.balance-cache",nextCache.json())
        if(nextCampus!=live.campus) saveSettings(nextCampus,live.water)
        CampusWidgetReader.markSyncFailed(getApplication(), false)
        CampusAppWidgetProvider.requestUpdate(getApplication())
        _state.update {
            it.copy(
                campus=nextCampus,
                cache=nextCache,
                powerError=null,
                message="蓝牙电表已更新：¥${reading.balanceYuan}（表计读数 ${reading.totalKwh}）"
            )
        }
    }
    fun unbindBleAmmeter() = action("power") {
        transactionAllowed()
        val s=_state.value
        check("water" !in s.busy && "verify" !in s.busy && !s.transactionBusy) { "当前有进行中的交易或蓝牙操作，请稍后再解绑电表" }
        check("powerScan" !in s.busy) { "正在扫描蓝牙电表，请稍后再解绑" }
        if(!s.campus.isBleAmmeter) return@action
        val nextCampus=s.campus.copy(buildingId="",meterId="",bleMeterName="")
        val nextCache=s.cache.copy(power=null,powerAt=0)
        write("campus.balance-cache",nextCache.json())
        saveSettings(nextCampus,s.water)
        CampusAppWidgetProvider.requestUpdate(getApplication())
        _state.update { it.copy(campus=nextCampus,cache=nextCache,powerError=null,message="已解除蓝牙电表绑定") }
    }
    fun prepareRecharge() = action("recharge") {
        _state.update { it.copy(webSession=null) }; val c=_state.value.campus
        val (used,result)=withAutoRenew(c) { campusApi.webSession(it) }
        check(_state.value.campus==used || _state.value.campus.sameAccountAs(used)) { "账号已变化，请重试" }
        _state.update { it.copy(webSession=result) }
    }
    /** Read-only identity check from the water page; no authorization or transaction. */
    fun inspectConfiguredWater() = action("verify") {
        transactionAllowed()
        val before=_state.value;val water=before.water
        check(before.busy.none{it in setOf("water","order","payment","cancel")} && !before.unresolvedWater) { "请先完成或核对当前热水会话" }
        require(water.configured || water.bleRoomBound) { "请先选择宿舍和水控" }
        _state.update{it.copy(waterInspection="正在查找并核对水控编号…")}
        try {
            val verified=transport.connectVerified(water.bleName,water.machineId,water.address,water.serverMac)
            check(com.beamjason.xiaorichang.core.WaterProtocol.identity(verified.identityFrame).equals(water.machineId,true)) { "水控编号不匹配" }
            val current=_state.value
            check(current.water==water && current.campus.sameDormSession(before.campus) && !current.unresolvedWater) { "账号或宿舍已变化，请重新核对" }
            val next=water.copy(address=verified.address)
            saveSettings(current.campus,next)
            _state.update{it.copy(water=next,waterInspection="已找到本宿舍水控，编号已核对。")}
        } catch(e:CancellationException){
            if(e !is TimeoutCancellationException)throw e
            _state.update{it.copy(waterInspection="核对水控超时，请靠近设备后重试")};throw e
        }
          catch(e:Exception){_state.update{it.copy(waterInspection=message(e))};throw e}
        finally {transport.disconnect()}
    }
    fun unlockDebtShower(passcode:String):Boolean {
        val unlocked=debtOverride.tryUnlock(passcode)
        _state.update { it.copy(allowsDebtShower=debtOverride.isOn,debtShowerTurnOffUnstored=debtOverride.turnOffUnstored) }
        return unlocked
    }
    fun setAllowsDebtShower(enabled:Boolean):Boolean {
        val stored=debtOverride.set(enabled)
        _state.update { it.copy(allowsDebtShower=debtOverride.isOn,debtShowerTurnOffUnstored=debtOverride.turnOffUnstored) }
        return stored
    }
    fun operateWater(finish:Boolean) = action("water") {
        _state.update { it.copy(waterError=null) }
        transactionAllowed(); check(!_state.value.busy.contains("verify"))
        if(!finish && _state.value.water.access!=null)ensureWaterAccess(_state.value.campus)
        var w=_state.value.water; require(w.configured || w.bleRoomBound) { "请先选择宿舍和水控" }
        check(w.access==null){"请登录学校账号并重新匹配宿舍，更新热水连接"}
        if(!finish && !w.configured && w.bleRoomBound) {
            val startedCampus=_state.value.campus
            require(startedCampus.configured) { "请先登录学校账号" }
            val (used,identity)=withAutoRenew(startedCampus) { campusApi.readDormIdentity(it,w.platform()) }
            transactionAllowed()
            val live=_state.value
            check((live.campus.sameDormSession(used) || live.campus.sameAccountAs(used)) && live.water==w) { "学校账号或宿舍已变化，请重试" }
            require(w.schoolId.isBlank() || identity.schoolId==w.schoolId) { "当前账号所属校区与已保存宿舍不一致，请重新选择宿舍" }
            val completed=w.copy(studentId=identity.studentId,schoolId=identity.schoolId)
            completed.profile().validate()
            saveSettings(live.campus,completed)
            w=completed
            _state.update { it.copy(water=completed) }
        }
        check(w.configured) { "请先补全学校热水身份后再操作" }
        if(!finish && !_state.value.allowsDebtShower)verifyShowerBalance(_state.value.campus)
        try {
            if(finish) waterController.finish(w.profile())
            else if(waterController.session?.stage?.let{it!=ShowerStage.SETTLED}==true)waterController.startNext(w.profile(),w.address,w.serverMac)
            else waterController.start(w.profile(),w.address,w.serverMac)
            notice(if(finish) "服务器已确认结算，请同时确认现场已停水" else "水控已确认授权，请按水控上的出水键")
        } finally { _state.update { it.copy(waterSession=waterController.session,pendingWaterHistory=waterController.archivedSessions.size) } }
    }
    /** Every new authorization uses this read, never a cached or previously positive balance. */
    private suspend fun verifyShowerBalance(c:CampusConfig) {
        require(c.configured) { "请先登录学校账号，核对校园卡余额" }
        val (used,read)=try { withAutoRenew(c) { campusApi.showerBalanceRead(it) } }
            catch(e:CancellationException){if(e !is TimeoutCancellationException)throw e;error("核验校园卡余额超时，请检查网络后重试")}
            catch(e:Exception){
                val detail=e.message?.takeIf { it.contains("重新登录") || it.contains("校园卡") }
                error(detail ?: "暂时无法核验校园卡余额，请检查网络或重新登录后再开始洗澡")
            }
        val current=_state.value.campus
        val updatedCampus=applyVerifiedShowerCustId(current,used,read.freshCustId)
        val next=_state.value.cache.copy(card=read.balance,cardAt=System.currentTimeMillis(),cardOwner=updatedCampus.cardOwner)
        if(updatedCampus!=current) saveSettings(updatedCampus,_state.value.water)
        write("campus.balance-cache",next.json()); CampusWidgetReader.markSessionExpired(getApplication(), false); CampusAppWidgetProvider.requestUpdate(getApplication())
        _state.update { it.copy(campus=updatedCampus,cache=next,cardError=null,schoolAccount=sessionRenewer.savedAccount()) }
        ShowerBalanceGate.requirePositive(read.balance)
    }
    fun manualSettleWater() = action("water") {
        _state.update { it.copy(waterError=null) }
        transactionAllowed(); check(!_state.value.busy.contains("verify"))
        val w=_state.value.water; require(w.configured) { "请先选择宿舍和水控" }
        check(w.access==null){"请登录学校账号并重新匹配宿舍，更新热水连接"}
        try {
            val receipt=waterController.manualSettle(w.profile())
            val fee=receipt.yuan?.let { "（¥$it）" }.orEmpty()
            notice("手动结算已完成$fee")
        } finally { _state.update { it.copy(waterSession=waterController.session,pendingWaterHistory=waterController.archivedSessions.size) } }
    }
    fun dismissUnresolvedWater() = action("water") {
        _state.update { it.copy(waterError=null) }
        transactionAllowed(); check(!_state.value.busy.contains("verify"))
        try {
            if(waterController.markManuallyClosed()) {
                notice("已归档旧记录并手动结束本次记录，实际扣费以校园卡账单为准")
            }
        } finally { _state.update { it.copy(waterSession=waterController.session,pendingWaterHistory=waterController.archivedSessions.size) } }
    }
    fun reviewWater() = action("water") {
        transactionAllowed();check("verify" !in _state.value.busy){"正在核对设备，请稍候"}
        val water=_state.value.water;require(water.configured && water.access==null){"请先完成本人宿舍配置"}
        val active=waterController.review(water.profile())
        notice(if(active)"水控当前返回使用中；本次只读取状态，未发送关水或结算" else "水控未返回使用中状态，请核对现场及官方用水记录")
    }
    fun waterDiagnosticReport()=WaterDiagnosticStore.report(getApplication<Application>(),waterController.session)
    fun syncCloudWaterBinding(preferred:CloudWaterGateway=CloudWaterGateway.GD,onBound:()->Unit={}) = action("cloudWater") {
        transactionAllowed()
        val s=_state.value
        check(!s.unresolvedWater) { "当前有未完成蓝牙热水会话，请先核对后再切换" }
        check(!s.cloudWater.statusUnconfirmed) { "请先核对当前水表状态" }
        check(s.cloudWater.status?.isUsing != true) { "当前水表正在出水，请先停水后再切换" }
        require(s.campus.configured) { "请先登录学校账号" }
        _state.update { it.copy(cloudWater=it.cloudWater.copy(progress="正在同步学校已绑定水表…",error=null,needsCampusLogin=false)) }
        try {
            val (afterQuery,binding)=withAutoRenew(s.campus) { cloudWaterApi.queryBinding(it,preferred) }
            if(!binding.bound || binding.gateway==null || binding.deviceCode.isBlank()) {
                _state.update { it.copy(cloudWater=it.cloudWater.copy(progress=null)) }
                notice("暂未查到学校已绑定的云端水表，请扫码或输入设备号绑定")
                return@action
            }
            var activeCampus=afterQuery
            val checked=try {
                val (usedForCheck,res)=withAutoRenew(activeCampus) { cloudWaterApi.checkStatus(it,binding.gateway,binding.deviceCode) }
                activeCampus=usedForCheck
                res
            } catch(e:CancellationException) { throw e } catch(e:CampusSessionExpiredException) { throw e } catch(_:Exception) { null }
            val billing=try {
                val (usedForBilling,res)=withAutoRenew(activeCampus) { cloudWaterApi.checkBilling(it,binding.gateway) }
                activeCampus=usedForBilling
                res
            } catch(e:CancellationException) { throw e } catch(e:CampusSessionExpiredException) { throw e } catch(_:Exception) { null }
            val current=_state.value
            check(current.campus.sameCardSession(activeCampus) || current.campus.sameAccountAs(activeCampus)) { "学校账号已变化，请重试" }
            val resolvedCode=checked?.deviceCode ?: binding.deviceCode
            val sameMeter=current.water.cloudGatewayEnum==binding.gateway && current.water.cloudDeviceCode==resolvedCode
            val nextWater=current.water.copy(
                cloudGateway=binding.gateway.code,
                cloudDeviceCode=resolvedCode,
                cloudDeviceName=checked?.deviceName?.takeIf(String::isNotBlank)
                    ?: if(sameMeter) current.water.cloudDeviceName else ""
            )
            saveSettings(current.campus,nextWater)
            val startedAt=reconcileCloudShowerClock(current,nextWater,checked?.status,sameMeter)
            _state.update {
                it.copy(
                    water=nextWater,
                    cloudWater=CloudWaterUiState(
                        status=checked?.status,
                        startedAt=startedAt,
                        billing=billing,
                        progress=null,
                        lastCheckedAt=if(checked!=null) System.currentTimeMillis() else 0L,
                        error=null
                    ),
                    message="已同步扫码水表 ${nextWater.cloudDeviceName.ifBlank { nextWater.cloudDeviceCode }}"
                )
            }
            onBound()
        } catch(e:Exception) {
            if(e is CancellationException && e !is TimeoutCancellationException) throw e
            _state.update { it.copy(cloudWater=it.cloudWater.copy(progress=null,error=message(e),needsCampusLogin=e is CampusSessionExpiredException)) }
            throw e
        }
    }
    fun bindCloudWater(rawInput:String,preferred:CloudWaterGateway=CloudWaterGateway.GD,onBound:()->Unit={}) = action("cloudWater") {
        transactionAllowed()
        val s=_state.value
        check(!s.unresolvedWater) { "当前有未完成蓝牙热水会话，请先核对后再绑定云端水表" }
        check(!s.cloudWater.statusUnconfirmed) { "请先核对当前水表状态" }
        check(s.cloudWater.status?.isUsing != true) { "当前水表正在出水，请先停水后再切换" }
        require(s.campus.configured) { "请先登录学校账号" }
        _state.update { it.copy(cloudWater=it.cloudWater.copy(progress="正在查询并绑定水表…",error=null,needsCampusLogin=false)) }
        try {
            val (afterBind,outcome)=withAutoRenew(s.campus) { cloudWaterApi.bindAndCheck(it,rawInput,preferred) }
            var activeCampus=afterBind
            val billing=try {
                val (usedForBilling,res)=withAutoRenew(activeCampus) { cloudWaterApi.checkBilling(it,outcome.gateway) }
                activeCampus=usedForBilling
                res
            } catch(e:CancellationException) { throw e } catch(e:CampusSessionExpiredException) { throw e } catch(_:Exception) { null }
            val current=_state.value
            check(current.campus.sameCardSession(activeCampus) || current.campus.sameAccountAs(activeCampus)) { "学校账号已变化，请重试" }
            val nextWater=current.water.copy(
                cloudGateway=outcome.gateway.code,
                cloudDeviceCode=outcome.deviceCode,
                cloudDeviceName=outcome.deviceName
            )
            saveSettings(current.campus,nextWater)
            val sameMeter=current.water.cloudGatewayEnum==outcome.gateway && current.water.cloudDeviceCode==outcome.deviceCode
            val startedAt=reconcileCloudShowerClock(current,nextWater,outcome.status,sameMeter)
            _state.update {
                it.copy(
                    water=nextWater,
                    cloudWater=CloudWaterUiState(
                        status=outcome.status,
                        startedAt=startedAt,
                        billing=billing,
                        progress=null,
                        lastCheckedAt=System.currentTimeMillis(),
                        error=null
                    ),
                    message="已绑定扫码水表 ${outcome.deviceName.ifBlank { outcome.deviceCode }}"
                )
            }
            onBound()
        } catch(e:Exception) {
            if(e is CancellationException && e !is TimeoutCancellationException) throw e
            _state.update { it.copy(cloudWater=it.cloudWater.copy(progress=null,error=message(e),needsCampusLogin=e is CampusSessionExpiredException)) }
            throw e
        }
    }
    private fun CampusUiState.hasSameCloudWaterBinding(started:CampusUiState):Boolean =
        (campus.sameCardSession(started.campus) || campus.sameAccountAs(started.campus)) &&
            water.cloudGateway == started.water.cloudGateway &&
            water.cloudDeviceCode == started.water.cloudDeviceCode

    // The display clock is independent of the command journal and never blocks stopping water.
    private fun clearCloudShowerClock() {
        runCatching { secure.remove(CLOUD_WATER_CLOCK) }
    }

    private fun saveCloudShowerClock(campus:CampusConfig, water:WaterSettings, startedAt:Long) {
        val gateway=water.cloudGatewayEnum ?: return
        val binding=PendingCloudWaterStatus(campus,gateway,water.cloudDeviceCode)
        runCatching { write(CLOUD_WATER_CLOCK,CloudShowerClock(binding,startedAt).json()) }
    }

    private fun reconcileCloudShowerClock(
        current:CampusUiState,
        water:WaterSettings,
        status:CloudWaterStatus?,
        sameMeter:Boolean
    ):Long? {
        if(!sameMeter || status==CloudWaterStatus.FREE) {
            if(current.cloudWater.startedAt!=null) clearCloudShowerClock()
            return null
        }
        val existing=current.cloudWater.startedAt ?: return null
        if(water.cloudDeviceCode!=current.water.cloudDeviceCode) saveCloudShowerClock(current.campus,water,existing)
        return existing
    }

    fun refreshCloudWater(deep:Boolean=false,includeBilling:Boolean=true) = action("cloudWater") {
        transactionAllowed()
        val s=_state.value
        val gw=s.water.cloudGatewayEnum ?: error("尚未绑定云端水表")
        val code=s.water.cloudDeviceCode.takeIf(String::isNotBlank) ?: error("尚未绑定云端水表")
        require(s.campus.configured) { "请先登录学校账号" }
        val pending=s.cloudWater.statusUnconfirmed
        val progress=if(pending) "正在核对水表状态…" else "正在查询水表与代扣状态…"
        _state.update { it.copy(cloudWater=it.cloudWater.copy(progress=progress,error=null,needsCampusLogin=false)) }
        try {
            val (used,checked)=withAutoRenew(s.campus) { cloudWaterApi.checkStatus(it,gw,code,deepDevPlat=deep) }
            // Status recovery must still complete if the optional billing service is unavailable.
            val billing=if(pending || !includeBilling) null else try {
                withAutoRenew(used) { cloudWaterApi.checkBilling(it,gw) }.second
            } catch(e:CancellationException) {
                throw e
            } catch(e:CampusSessionExpiredException) {
                throw e
            } catch(_:Exception) {
                null
            }
            val current=_state.value
            if(!current.hasSameCloudWaterBinding(s)) return@action
            val stillPending=pending && !checked.status.isConfirmed
            val updatedWater=current.water.copy(
                cloudDeviceCode=if(stillPending) code else checked.deviceCode,
                cloudDeviceName=checked.deviceName.ifBlank { current.water.cloudDeviceName }
            )
            if(updatedWater!=current.water || pending && !stillPending) saveSettings(current.campus,updatedWater)
            if(pending && !stillPending) secure.remove(CLOUD_WATER_PENDING)
            val startedAt=reconcileCloudShowerClock(current,updatedWater,checked.status,sameMeter=true)
            _state.update {
                it.copy(
                    water=updatedWater,
                    cloudWater=CloudWaterUiState(
                        status=checked.status,
                        billing=billing ?: it.cloudWater.billing,
                        lastCheckedAt=System.currentTimeMillis(),
                        statusUnconfirmed=stillPending,
                        startedAt=startedAt
                    )
                )
            }
        } catch(e:Exception) {
            if(e is CancellationException && e !is TimeoutCancellationException) throw e
            _state.update { it.copy(cloudWater=it.cloudWater.copy(progress=null,error=message(e),needsCampusLogin=e is CampusSessionExpiredException)) }
            throw e
        }
    }

    fun operateCloudWater(close:Boolean,forceWhenUnconfirmed:Boolean=false) = action("cloudWater") {
        transactionAllowed()
        val s=_state.value
        val gw=s.water.cloudGatewayEnum ?: error("尚未绑定云端水表")
        val code=s.water.cloudDeviceCode.takeIf(String::isNotBlank) ?: error("尚未绑定云端水表")
        require(s.campus.configured) { "请先登录学校账号" }
        check((close && forceWhenUnconfirmed) || !s.cloudWater.statusUnconfirmed) { "请先核对当前水表状态" }
        _state.update { it.copy(cloudWater=it.cloudWater.copy(progress=if(close) "正在发送停水指令…" else "正在核验代扣与水表状态…",error=null,needsCampusLogin=false)) }
        try {
            val used=if(close) s.campus else withAutoRenew(s.campus) { c ->
                val billing=cloudWaterApi.checkBilling(c,gw)
                _state.update { it.copy(cloudWater=it.cloudWater.copy(billing=billing)) }
                when(billing) {
                    is CloudWaterBilling.WeChatAutoDebit -> {
                        require(billing.signed) { "尚未开通微信校园代扣，请先在微信“e广工商大”热水页面完成一次签约" }
                        require(billing.unpaidOrderCount==0) { "您有 ${billing.unpaidOrderCount} 笔代扣失败的未缴水费，请先在微信“e广工商大”补缴后再开水" }
                    }
                    is CloudWaterBilling.CampusBalance -> {
                        require(billing.sufficient) { "校园卡余额不足预冻结金额（需 ¥${String.format(java.util.Locale.US, "%.2f", billing.freezeYuan)}），请先充值" }
                    }
                }
                val preCheck=cloudWaterApi.checkStatus(c,gw,code)
                val staleStarted=preCheck.status==CloudWaterStatus.FREE && _state.value.cloudWater.startedAt!=null
                if(staleStarted) clearCloudShowerClock()
                _state.update {
                    it.copy(
                        cloudWater=it.cloudWater.copy(
                            status=preCheck.status,
                            lastCheckedAt=System.currentTimeMillis(),
                            startedAt=if(staleStarted) null else it.cloudWater.startedAt
                        )
                    )
                }
                when(preCheck.status) {
                    CloudWaterStatus.OFFLINE -> error("水表当前离线，请检查宿舍水表供电后重试")
                    CloudWaterStatus.BUSY -> error("水表当前已处于使用中，如需停水请点击停止放水")
                    CloudWaterStatus.DEVICE_BUSY -> error("水表当前正忙，请稍候刷新重试")
                    CloudWaterStatus.FREE, CloudWaterStatus.UNKNOWN -> Unit
                }
            }.first
            val beforeCommand=_state.value
            check(beforeCommand.hasSameCloudWaterBinding(s)) { "学校账号或水表已变化，请重新核对" }
            // The widget can refresh campus settings independently of this operation.
            val pending=PendingCloudWaterStatus(beforeCommand.campus,gw,code)
            write(CLOUD_WATER_PENDING,pending.json())
            _state.update { it.copy(cloudWater=it.cloudWater.copy(status=null,lastCheckedAt=0,statusUnconfirmed=true)) }

            val result=cloudWaterApi.operateWithSessionRecovery(
                used,gw,code,close,
                onProgress={ tip -> _state.update { it.copy(cloudWater=it.cloudWater.copy(progress=tip)) } },
                renew={ expired ->
                    val fresh=renewCampusSession(used,expired)
                    check(_state.value.hasSameCloudWaterBinding(s)) { "学校账号或水表已变化，请重新核对" }
                    fresh
                }
            )
            val current=_state.value
            if(!current.hasSameCloudWaterBinding(s)) return@action
            val expected=if(close) CloudWaterStatus.FREE else CloudWaterStatus.BUSY
            val confirmed=result.status==expected
            if(confirmed) secure.remove(CLOUD_WATER_PENDING)
            val now=System.currentTimeMillis()
            val startedAt=when {
                !confirmed -> current.cloudWater.startedAt
                close -> {
                    clearCloudShowerClock()
                    null
                }
                else -> {
                    saveCloudShowerClock(current.campus,current.water,now)
                    now
                }
            }
            _state.update {
                it.copy(
                    cloudWater=it.cloudWater.copy(
                        status=result.status,
                        statusUnconfirmed=!confirmed,
                        progress=null,
                        lastCheckedAt=now,
                        startedAt=startedAt,
                        error=if(confirmed) null else "操作结果待确认，请刷新并核对现场出水情况"
                    ),
                    message=when {
                        !confirmed -> null
                        close -> "已停止用水，费用会自动结算"
                        else -> "水表已出水，可以开始洗澡"
                    }
                )
            }
        } catch(e:Exception) {
            if(e is CancellationException && e !is TimeoutCancellationException) throw e
            _state.update { it.copy(cloudWater=it.cloudWater.copy(progress=null,error=message(e),needsCampusLogin=e is CampusSessionExpiredException)) }
            throw e
        }
    }

    fun confirmCloudWaterStopped() = action("cloudWater") {
        transactionAllowed()
        val s=_state.value
        check(s.water.isCloudWater) { "尚未绑定云端水表" }
        check(s.cloudWater.statusUnconfirmed || (s.cloudWater.startedAt != null && s.cloudWater.status?.isConfirmed != true)) {
            "当前无需手动结束云端水表记录"
        }
        secure.remove(CLOUD_WATER_PENDING)
        clearCloudShowerClock()
        _state.update {
            it.copy(
                cloudWater=it.cloudWater.copy(
                    status=null,
                    statusUnconfirmed=false,
                    progress=null,
                    error=null,
                    startedAt=null,
                    lastCheckedAt=0L
                ),
                message="已确认停水并结束本次记录，实际扣费以官方账单为准"
            )
        }
    }
    fun clearCloudWaterBinding(onCleared:()->Unit={}) = action("saveDorm") {
        transactionAllowed()
        val s=_state.value
        check("cloudWater" !in s.busy && !s.cloudWater.statusUnconfirmed) { "请先核对当前水表状态" }
        check(s.cloudWater.status?.isUsing != true) { "当前水表正在出水，请先停水后再切换" }
        val nextWater=s.water.copy(cloudGateway="",cloudDeviceCode="",cloudDeviceName="")
        saveSettings(s.campus,nextWater)
        clearCloudShowerClock()
        _state.update { it.copy(water=nextWater,cloudWater=CloudWaterUiState(),message="已清除云端水表绑定，可重新选择热水类型") }
        onCleared()
    }
    fun clearLaundryLoginState() {
        _state.update { it.copy(laundryLoginError=null,laundrySmsSent=false) }
    }
    fun sendCode(phone:String,onSent:()->Unit={}) = action("sms") {
        _state.update { it.copy(laundryLoginError=null,laundrySmsSent=false) }
        try {
            laundryApi.sendCode(phone)
            _state.update { it.copy(laundrySmsSent=true,laundryLoginError=null,message="验证码已发送，请查看本人短信") }
            onSent()
        } catch(e:Exception) {
            if(e is CancellationException && e !is TimeoutCancellationException) throw e
            val err = if(e is TimeoutCancellationException) "操作超时，请检查网络后重试" else message(e)
            _state.update { it.copy(laundryLoginError=err) }
            throw e
        }
    }
    fun loginLaundry(phone:String,code:String,onSuccess:()->Unit={}) = action("laundryLogin") {
        _state.update { it.copy(laundryLoginError=null) }
        try {
            transactionAllowed(); val s=_state.value; check(!s.transactionBusy && !s.unresolvedLaundry) { "请先完成或核对当前洗衣订单" }
            val a=laundryApi.login(phone,code); write("ujing.account",a.json())
            _state.update { it.copy(account=a,washer=null,washerError=null,laundryLoginError=null,laundrySmsSent=false,message="U净登录成功，可扫描洗衣机") }
            onSuccess()
        } catch(e:Exception) {
            if(e is CancellationException && e !is TimeoutCancellationException) throw e
            val err = if(e is TimeoutCancellationException) "操作超时，请检查网络后重试" else message(e)
            _state.update { it.copy(laundryLoginError=err) }
            throw e
        }
    }
    fun selectedWasher()=_state.value.washers.firstOrNull { it.id==_state.value.selectedWasher }
    fun selectWasher(w:SavedWasher) = action("selectWasher") {
        if(w !in _state.value.washers || _state.value.transactionBusy) return@action
        write("ujing.selection",JSONObject().put("id",w.id)); _state.update { it.copy(selectedWasher=w.id,washer=null,washerError=null) }; refreshWasher(w,true)
    }
    fun scanWasher(qr:String) = action("washer") {
        val s=_state.value; val a=s.account ?: error("请先登录 U净")
        val snap=laundryApi.discoverAndRead(a,qr); check(_state.value.account==a)
        val saved=SavedWasher(snap.id,qr,snap.title,snap.number)
        val items=s.washers.filter { it.id!=saved.id }+saved; require(items.size<=100)
        write("ujing.washers",JSONObject().put("items",JSONArray(items.map { it.json() }))); write("ujing.selection",JSONObject().put("id",saved.id))
        _state.update { it.copy(washers=items,selectedWasher=saved.id,washer=snap,washerError=null,message="洗衣机已保存，下次直接打开") }
    }
    fun refreshWasher(w:SavedWasher?=selectedWasher(),force:Boolean=true) {
        w ?: return; val a=_state.value.account ?: return; val key="washer:${w.id}"; val now=System.currentTimeMillis()
        if(now-(attempts[key] ?: 0)<if(force) 3_000 else 30_000) return; attempts[key]=now
        action("washer") {
            try {
                val snap=laundryApi.discoverAndRead(a,w.qr); require(snap.id==w.id) { "二维码对应的设备已变化，请重新扫码" }
                if(_state.value.account==a && _state.value.selectedWasher==w.id) _state.update { it.copy(washer=snap,washerError=null) }
            } catch(e:Exception) { if(e is CancellationException) throw e; _state.update { it.copy(washerError=message(e)) } }
        }
    }
    fun createOrder(program:WasherProgram) = createLaundryOrder(program,false)
    fun createImmediateOrder(program:WasherProgram) = createLaundryOrder(program,true)
    private fun createLaundryOrder(program:WasherProgram,immediate:Boolean) = action("order") {
        transactionAllowed(); val s=_state.value; val a=s.account ?: error("请先登录 U净"); val previous=s.washer ?: error("请先刷新洗衣机")
        val w=selectedWasher() ?: error("请选择洗衣机")
        val fresh=laundryApi.discoverAndRead(a,w.qr); require(fresh.id==previous.id && fresh.programs.contains(program)) { "设备或价格已变化，请重新确认" }
        _state.update { it.copy(washer=fresh) }; val controller=checkoutController ?: error("订单存储不可用")
        controller.create(a,fresh,program,immediate); notice("预约已确认，请查看订单后前往支付宝付款")
    }
    fun refreshOrder(force:Boolean=true) {
        val a=_state.value.account ?: return; val r=_state.value.checkout ?: return
        if(r.accountId!=a.id || r.orderId==null || (!force && r.stage==CheckoutStage.COMPLETED)) return
        if("orderRefresh" in _state.value.busy || "payment" in _state.value.busy)return
        val now=System.currentTimeMillis(); if(now-(attempts["order"] ?: 0)<if(ImmediatePolling.needed(r))900 else 3_000) return; attempts["order"]=now
        action("orderRefresh") {
            checkoutController?.refresh(a)
            checkoutController?.record?.let { LaundryReminders(getApplication()).update(it) }
        }
    }
    fun payOrder(open:(PaymentDestination)->Unit) = action("payment") {
        transactionAllowed(); val a=_state.value.account ?: error("请登录创建订单的 U净账号")
        val dest=checkoutController?.payment(a) ?: error("订单记录不可用")
        open(dest)
    }
    fun cancelOrder() = action("cancel") {
        transactionAllowed(); val a=_state.value.account ?: error("请先登录 U净")
        checkoutController?.cancel(a); notice("已核对服务器返回的订单状态")
        checkoutController?.record?.let { LaundryReminders(getApplication()).update(it) }
    }
    fun loadCardRecords(force:Boolean=false) {
        val startedCampus=_state.value.campus
        if(!startedCampus.configured) return
        val cur=_state.value.cardRecords
        if(!force && (cur.hasLoaded || cur.loading)) return
        cardRecordsJob?.cancel()
        _state.update { it.copy(cardRecords=it.cardRecords.copy(loading=true,loadingMore=false,statsLoading=false,error=null)) }
        cardRecordsJob=viewModelScope.launch {
            try {
                val (usedCampus,activeId)=withAutoRenew(startedCampus) { campusApi.resolveActiveCardId(it) }
                if(!_state.value.campus.sameCardSession(usedCampus) && !_state.value.campus.sameAccountAs(usedCampus)) return@launch
                activeCardIdForRecords=activeId
                val now=System.currentTimeMillis()
                val firstLoad=CardHistory.loadMore(CardHistory(now)) { q ->
                    campusApi.cardRecords(usedCampus,activeId,q.begin,q.end,q.page,q.pageSize)
                }
                if(!_state.value.campus.sameCardSession(usedCampus) && !_state.value.campus.sameAccountAs(usedCampus)) return@launch
                if(firstLoad.failure!=null && firstLoad.history.records.isEmpty()) {
                    _state.update { it.copy(cardRecords=it.cardRecords.copy(loading=false,statsLoading=false,error=message(firstLoad.failure))) }
                    return@launch
                }
                var history=firstLoad.history
                cardHistory=history
                val snapSpan=_state.value.cardRecords.span
                val snapInc=_state.value.cardRecords.includedCategories
                val initialStats=computeStats(history,snapSpan,snapInc)
                val targetDay=SpendStats.firstDayNeeded(snapSpan,history.todayMillis,TermStart.start(history.todayMillis))
                val needMoreForStats=!history.hasRead(targetDay) && !history.reachedEnd && firstLoad.failure==null
                _state.update {
                    it.copy(cardRecords=it.cardRecords.copy(
                        loading=false,
                        hasLoaded=true,
                        error=firstLoad.failure?.let(::message),
                        days=CardDays.groups(history,now),
                        yesterdaySpend=CardDays.yesterdaySpend(history,now),
                        reachedEnd=history.reachedEnd,
                        stats=initialStats,
                        statsLoading=needMoreForStats
                    ))
                }
                if(needMoreForStats) {
                    val more=CardHistory.loadThrough(history,targetDay) { q ->
                        campusApi.cardRecords(usedCampus,activeId,q.begin,q.end,q.page,q.pageSize)
                    }
                    if(!_state.value.campus.sameCardSession(usedCampus) && !_state.value.campus.sameAccountAs(usedCampus)) return@launch
                    history=more.history
                    cardHistory=history
                    val curState=_state.value.cardRecords
                    _state.update {
                        it.copy(cardRecords=curState.copy(
                            days=CardDays.groups(history,now),
                            yesterdaySpend=CardDays.yesterdaySpend(history,now),
                            reachedEnd=history.reachedEnd,
                            stats=computeStats(history,curState.span,curState.includedCategories),
                            statsLoading=false,
                            error=more.failure?.let(::message) ?: curState.error
                        ))
                    }
                }
            } catch(e:CancellationException) {
                throw e
            } catch(e:Exception) {
                if(_state.value.campus.sameCardSession(startedCampus) || _state.value.campus.sameAccountAs(startedCampus)) {
                    _state.update { it.copy(cardRecords=it.cardRecords.copy(loading=false,statsLoading=false,error=message(e))) }
                }
            }
        }
    }
    fun loadMoreCardRecords() {
        val startedCampus=_state.value.campus
        val cur=_state.value.cardRecords
        val existing=cardHistory
        if(!startedCampus.configured || existing==null || cur.loading || cur.loadingMore || cur.statsLoading || cur.reachedEnd) return
        _state.update { it.copy(cardRecords=it.cardRecords.copy(loadingMore=true,error=null)) }
        cardRecordsJob=viewModelScope.launch {
            try {
                val (usedCampus,activeId)=activeCardIdForRecords?.let { startedCampus to it }
                    ?: withAutoRenew(startedCampus) { campusApi.resolveActiveCardId(it) }.also { activeCardIdForRecords=it.second }
                if(!_state.value.campus.sameCardSession(usedCampus) && !_state.value.campus.sameAccountAs(usedCampus)) return@launch
                val res=CardHistory.loadMore(existing) { q ->
                    campusApi.cardRecords(usedCampus,activeId,q.begin,q.end,q.page,q.pageSize)
                }
                if(!_state.value.campus.sameCardSession(usedCampus) && !_state.value.campus.sameAccountAs(usedCampus)) return@launch
                cardHistory=res.history
                val latest=_state.value.cardRecords
                val now=System.currentTimeMillis()
                _state.update {
                    it.copy(cardRecords=latest.copy(
                        loadingMore=false,
                        days=CardDays.groups(res.history,now),
                        yesterdaySpend=CardDays.yesterdaySpend(res.history,now),
                        reachedEnd=res.history.reachedEnd,
                        stats=computeStats(res.history,latest.span,latest.includedCategories),
                        error=res.failure?.let(::message)
                    ))
                }
            } catch(e:CancellationException) {
                throw e
            } catch(e:Exception) {
                if(_state.value.campus.sameCardSession(startedCampus) || _state.value.campus.sameAccountAs(startedCampus)) {
                    _state.update { it.copy(cardRecords=it.cardRecords.copy(loadingMore=false,error=message(e))) }
                }
            }
        }
    }
    fun setSpendSpan(span:SpendSpan) {
        recordsPrefs.edit().putString("records.statsSpan",span.rawValue).apply()
        val history=cardHistory
        val inc=_state.value.cardRecords.includedCategories
        val readyStats=computeStats(history,span,inc)
        val needMore=history!=null && !history.hasRead(SpendStats.firstDayNeeded(span,history.todayMillis,TermStart.start(history.todayMillis))) && !history.reachedEnd
        if(!needMore) {
            _state.update { it.copy(cardRecords=it.cardRecords.copy(span=span,stats=readyStats,statsLoading=false)) }
            return
        }
        val baseHistory=history ?: return
        val startedCampus=_state.value.campus
        if(!startedCampus.configured) {
            _state.update { it.copy(cardRecords=it.cardRecords.copy(span=span,stats=readyStats,statsLoading=false)) }
            return
        }
        cardRecordsJob?.cancel()
        _state.update { it.copy(cardRecords=it.cardRecords.copy(span=span,stats=readyStats,loading=false,loadingMore=false,statsLoading=true,error=null)) }
        cardRecordsJob=viewModelScope.launch {
            try {
                val (usedCampus,activeId)=activeCardIdForRecords?.let { startedCampus to it }
                    ?: withAutoRenew(startedCampus) { campusApi.resolveActiveCardId(it) }.also { activeCardIdForRecords=it.second }
                if(!_state.value.campus.sameCardSession(usedCampus) && !_state.value.campus.sameAccountAs(usedCampus)) return@launch
                val targetDay=SpendStats.firstDayNeeded(span,baseHistory.todayMillis,TermStart.start(baseHistory.todayMillis))
                val res=CardHistory.loadThrough(baseHistory,targetDay) { q ->
                    campusApi.cardRecords(usedCampus,activeId,q.begin,q.end,q.page,q.pageSize)
                }
                if(!_state.value.campus.sameCardSession(usedCampus) && !_state.value.campus.sameAccountAs(usedCampus)) return@launch
                cardHistory=res.history
                val latest=_state.value.cardRecords
                val now=System.currentTimeMillis()
                _state.update {
                    it.copy(cardRecords=latest.copy(
                        days=CardDays.groups(res.history,now),
                        yesterdaySpend=CardDays.yesterdaySpend(res.history,now),
                        reachedEnd=res.history.reachedEnd,
                        stats=computeStats(res.history,latest.span,latest.includedCategories),
                        statsLoading=false,
                        error=res.failure?.let(::message)
                    ))
                }
            } catch(e:CancellationException) {
                throw e
            } catch(e:Exception) {
                if(_state.value.campus.sameCardSession(startedCampus) || _state.value.campus.sameAccountAs(startedCampus)) {
                    _state.update { it.copy(cardRecords=it.cardRecords.copy(statsLoading=false,error=message(e))) }
                }
            }
        }
    }
    fun toggleSpendCategory(kind:CardRecordKind) {
        if(kind==CardRecordKind.TOP_UP) return
        val cur=_state.value.cardRecords.includedCategories
        if(kind in cur && cur.size<=1) {
            notice("至少保留一个统计分类")
            return
        }
        val next=if(kind in cur) cur-kind else cur+kind
        saveIncludedCategories(next)
        val span=_state.value.cardRecords.span
        _state.update { it.copy(cardRecords=it.cardRecords.copy(includedCategories=next,stats=computeStats(cardHistory,span,next))) }
    }
    override fun onCleared() { cardRecordsJob?.cancel(); transport.disconnect(); ammeterTransport.disconnect(); super.onCleared() }
}

fun message(e:Throwable):String = when(e) {
    is java.net.UnknownHostException -> "网络暂时不可用，已保留上次数据"
    is java.net.SocketTimeoutException -> "请求超时，请先刷新核对结果"
    is javax.net.ssl.SSLException -> "安全连接失败，请检查手机时间和网络"
    else -> e.message?.takeIf { it.length<=180 && !it.contains("http",true) && !it.contains("token",true) } ?: "操作暂未完成，请检查网络和配置后重试"
}
