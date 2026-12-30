package com.beamjason.xiaorichang

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.content.Intent
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.beamjason.xiaorichang.data.*
import com.beamjason.xiaorichang.widget.CampusAppWidgetProvider
import com.beamjason.xiaorichang.widget.CampusWidgetWorker
import com.beamjason.xiaorichang.ble.mayResumeBleAction
import com.beamjason.xiaorichang.ui.*
import com.beamjason.xiaorichang.net.PaymentDestination
import com.beamjason.xiaorichang.net.ImmediatePolling
import com.beamjason.xiaorichang.net.SchoolEndpoints
import com.beamjason.xiaorichang.net.TimetableCredentialsRejectedException
import com.beamjason.xiaorichang.net.TimetableSync
import com.beamjason.xiaorichang.net.TimetableRequest
import com.beamjason.xiaorichang.net.WasherPhotoCodes
import com.beamjason.xiaorichang.security.SecureStore
import com.beamjason.xiaorichang.net.mayOpenPendingPayment
import com.beamjason.xiaorichang.net.mayOpenUjingAppForPayment
import kotlinx.coroutines.*
import org.json.JSONObject

class MainActivity:ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if(Build.VERSION.SDK_INT>=29) window.isNavigationBarContrastEnforced=false
        setContent { val themeStore = remember { ThemeStore(this) }; val appTheme by themeStore.theme.collectAsStateWithLifecycle(); NativeTheme(appTheme = appTheme) { CampusApp(this, themeStore = themeStore) } }
    }
}
private data class PendingPayment(val destination:PaymentDestination.Checkout,val accountId:String,val orderId:String)
private data class PendingInstall(val file:java.io.File,val versionCode:Int,val sha256:String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CampusApp(activity:ComponentActivity,themeStore:ThemeStore,vm:CampusViewModel=viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val backdrop=rememberLayerBackdrop()
    val appearance=remember {activity.getSharedPreferences("appearance",android.content.Context.MODE_PRIVATE)}
    var glassEnabled by remember {mutableStateOf(appearance.getBoolean("glass",true))}
    var mode by remember {mutableStateOf(glassMode(activity,glassEnabled))}
    val initialRoute = remember {
        activity.intent?.getStringExtra(CampusAppWidgetProvider.EXTRA_OPEN_ROUTE)?.takeIf { it in setOf("campus", "login", "setup") }
    }
    var tab by rememberSaveable { mutableStateOf(if (initialRoute == null) CampusTab.TODAY else CampusTab.CAMPUS) }
    var lastTimetableTab by rememberSaveable { mutableStateOf(CampusTab.TODAY) }
    fun chooseTab(next: CampusTab) {
        tab = if (next == CampusTab.TIMETABLE) lastTimetableTab else next
        if (tab == CampusTab.TODAY || tab == CampusTab.WEEK) lastTimetableTab = tab
    }
    val timetableTab = tab == CampusTab.TODAY || tab == CampusTab.WEEK
    val tabs = if (timetableTab) timetableTabs else campusServiceTabs
    var page by rememberSaveable { mutableStateOf(initialRoute?.takeUnless { it == "campus" }.orEmpty()) }
    val warmTheme = LocalCampusTokens.current.theme == AppTheme.WARM
    val warmHome = warmTheme && tab == CampusTab.CAMPUS && page.isEmpty()
    val warmWater = warmTheme && page == "water"
    val timetableHome = page.isEmpty() && timetableTab
    val restoreWarmCloudClock = (warmHome || warmWater) && state.campus.configured &&
        !state.storageIssue && state.warmCloudNeedsCheck() && state.cloudWater.startedAt != null
    LaunchedEffect(Unit) { CampusWidgetWorker.schedule(activity) }
    val scope=rememberCoroutineScope();val snackbar=remember { SnackbarHostState() }
    val timetableStore = remember { TimetableStore(SecureStore(activity.applicationContext)) }
    val examStore = remember { ExamStore(SecureStore(activity.applicationContext)) }
    val timetablePreferencesStore = remember { TimetablePreferencesStore(activity.applicationContext) }
    var timetablePreferences by remember { mutableStateOf(timetablePreferencesStore.read()) }
    var exactTimetableReminders by remember { mutableStateOf(TimetableReminders.exactAllowed(activity)) }
    fun setTimetablePreferences(next: TimetablePreferences) {
        if (timetablePreferencesStore.write(next)) timetablePreferences = next
        else vm.notice("暂时无法保存课表设置")
    }
    var showDormPrompt by rememberSaveable { mutableStateOf(false) }
    var pendingDormPromptAfterPermission by rememberSaveable { mutableStateOf(false) }
    var syncAfterLogin by rememberSaveable { mutableStateOf(false) }
    val timetableNotificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) setTimetablePreferences(timetablePreferences.copy(reminderEnabled = true))
        else vm.notice("请在系统设置允许校日常发送课前通知")
        if (pendingDormPromptAfterPermission) {
            pendingDormPromptAfterPermission = false
            val s = vm.state.value
            if (!s.water.anyWaterConfigured && !timetablePreferences.dormPromptDismissed && !s.storageIssue && !s.transactionBusy) {
                showDormPrompt = true
            }
        }
    }
    fun setTimetableReminder(enabled: Boolean): Boolean {
        if (enabled && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            timetableNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return true
        } else if (enabled && !androidx.core.app.NotificationManagerCompat.from(activity).areNotificationsEnabled()) {
            vm.notice("请在系统设置允许校日常发送通知")
        } else setTimetablePreferences(timetablePreferences.copy(reminderEnabled = enabled))
        return false
    }
    var calendarStatus by remember { mutableStateOf<CalendarReminderStatus?>(null) }
    var calendarRefresh by remember { mutableIntStateOf(0) }
    var enableCalendarOnPermission by rememberSaveable { mutableStateOf(false) }
    val calendarPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (TimetableCalendar.hasPermission(activity)) {
            if (enableCalendarOnPermission) setTimetablePreferences(timetablePreferences.copy(calendarReminderEnabled = true))
            calendarRefresh++
        } else vm.notice("请在系统设置允许校日常访问日历")
        enableCalendarOnPermission = false
    }
    fun requestCalendarAccess(enableOnGrant: Boolean) {
        enableCalendarOnPermission = enableOnGrant
        calendarPermission.launch(TimetableCalendar.permissions.toTypedArray())
    }
    fun setCalendarReminder(enabled: Boolean) {
        if (enabled && !TimetableCalendar.hasPermission(activity)) requestCalendarAccess(true)
        else setTimetablePreferences(timetablePreferences.copy(calendarReminderEnabled = enabled))
    }
    val timetableUiState = rememberSaveableStateHolder()
    val timetableAccount = state.schoolAccount?.account
    var timetable by remember(timetableAccount) { mutableStateOf<TimetableSnapshot?>(null) }
    var exams by remember(timetableAccount) { mutableStateOf<ExamsSnapshot?>(null) }
    var timetableError by remember(timetableAccount) { mutableStateOf<String?>(null) }
    var examError by remember(timetableAccount) { mutableStateOf<String?>(null) }
    var timetableProgress by remember { mutableStateOf("正在连接学校 WebVPN") }
    var legacySyncRequested by remember { mutableStateOf(false) }
    var timetableRequest by rememberSaveable { mutableStateOf(TimetableRequest.COURSES) }
    var timetableReturnPage by rememberSaveable { mutableStateOf("") }
    var examBackPage by rememberSaveable { mutableStateOf("") }
    var academicSyncRunning by rememberSaveable { mutableStateOf(false) }
    var showOnboarding by rememberSaveable { mutableStateOf(false) }
    var pendingReminderEnable by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.accountSwitchNonce) {
        if (state.accountSwitchNonce == 0) return@LaunchedEffect
        timetable = null
        exams = null
        timetableError = null
        examError = null
        showDormPrompt = false
        pendingDormPromptAfterPermission = false
        timetablePreferences = timetablePreferencesStore.resetAccountScoped()
        runCatching {
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            android.webkit.CookieManager.getInstance().flush()
            android.webkit.WebStorage.getInstance().deleteAllData()
        }
        withContext(Dispatchers.IO) {
            TimetableReminders.clear(activity.applicationContext)
            TimetableCalendar.clearManaged(activity.applicationContext)
        }
        calendarRefresh++
    }
    LaunchedEffect(timetableAccount) {
        val cached = withContext(Dispatchers.IO) {
            timetableAccount?.let { owner ->
                runCatching { timetableStore.read(owner) }.getOrNull() to runCatching { examStore.read(owner) }.getOrNull()
            }
        }
        timetable = cached?.first
        exams = cached?.second
    }
    LaunchedEffect(timetablePreferences, timetableAccount, timetable?.syncedAt) {
        withContext(Dispatchers.IO) { TimetableReminders.refresh(activity.applicationContext) }
    }
    LaunchedEffect(timetablePreferences, timetableAccount, timetable?.syncedAt, calendarRefresh) {
        calendarStatus = withContext(Dispatchers.IO) { TimetableCalendar.refresh(activity.applicationContext) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        exactTimetableReminders = TimetableReminders.exactAllowed(activity)
        calendarRefresh++
        scope.launch(Dispatchers.IO) { TimetableReminders.refresh(activity.applicationContext) }
    }
    fun reportAcademicError(kind: TimetableRequest, text: String?) {
        if (kind == TimetableRequest.EXAMS) examError = text else timetableError = text
    }
    suspend fun saveAcademicSync(account: String, kind: TimetableRequest, result: JSONObject) {
        if (account != vm.state.value.schoolAccount?.account) return
        try {
            when (kind) {
                TimetableRequest.COURSES -> {
                    val wasEmpty = timetable == null
                    val snapshot = withContext(Dispatchers.IO) { TimetableSnapshot.read(result).also { timetableStore.write(account, it) } }
                    if (wasEmpty && tab == CampusTab.TODAY && page.isEmpty()) chooseTab(CampusTab.WEEK)
                    timetable = snapshot
                    vm.notice("已同步 ${snapshot.courses.size} 条排课，${snapshot.unscheduled.size} 条无固定时间课程")
                    val launchedPermission = if (pendingReminderEnable) {
                        pendingReminderEnable = false
                        setTimetableReminder(true)
                    } else false
                    val s = vm.state.value
                    if (wasEmpty && !s.water.anyWaterConfigured && !timetablePreferences.dormPromptDismissed && !s.storageIssue && !s.transactionBusy) {
                        if (launchedPermission) pendingDormPromptAfterPermission = true else showDormPrompt = true
                    }
                }
                TimetableRequest.EXAMS -> {
                    val snapshot = withContext(Dispatchers.IO) { ExamsSnapshot.read(result).also { examStore.write(account, it) } }
                    exams = snapshot
                    vm.notice("已同步 ${snapshot.items.size} 场考试")
                }
            }
            reportAcademicError(kind, null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            reportAcademicError(kind, "未能保存${kind.title}，请重试")
        }
    }
    val launchTimetable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        academicSyncRunning = false
        val data = result.data ?: return@rememberLauncherForActivityResult
        val kind = TimetableRequest.read(data.getStringExtra(TimetableSyncActivity.REQUEST_KIND))
        val account = data.getStringExtra(TimetableSyncActivity.RESULT_ACCOUNT)
        val encoded = data.getStringExtra(TimetableSyncActivity.RESULT_DATA)
        if (result.resultCode == android.app.Activity.RESULT_OK && account != null && encoded != null) {
            scope.launch {
                val payload = withContext(Dispatchers.Default) { runCatching { JSONObject(encoded) }.getOrNull() }
                if (payload != null) saveAcademicSync(account, kind, payload) else reportAcademicError(kind, "未能读取同步结果，请重试")
            }
        } else {
            if (data.getBooleanExtra(TimetableSyncActivity.RESULT_REJECTED, false)) {
                vm.pauseSavedSchoolAccount(data.getStringExtra(TimetableSyncActivity.RESULT_ACCOUNT))
            }
            reportAcademicError(kind, data.getStringExtra(TimetableSyncActivity.RESULT_ERROR))
        }
    }
    fun syncAcademic(kind: TimetableRequest) {
        if (academicSyncRunning) return
        timetableRequest = kind
        timetableReturnPage = page
        reportAcademicError(kind, null)
        val account = vm.state.value.schoolAccount
        if (account?.password.isNullOrEmpty() || account?.paused == true) {
            syncAfterLogin = true
            page = "timetableLogin"
            vm.notice("请登录学校账号并勾选在本机保存密码")
        } else if (Build.VERSION.SDK_INT >= 28) {
            academicSyncRunning = true
            launchTimetable.launch(Intent(activity, TimetableSyncActivity::class.java).putExtra(TimetableSyncActivity.REQUEST_KIND, kind.name))
        } else {
            timetableProgress = "正在连接学校 WebVPN"
            legacySyncRequested = true
            page = "timetableSync"
        }
    }
    fun syncTimetable() = syncAcademic(TimetableRequest.COURSES)
    fun syncTimetableWithOnboarding() {
        if (timetable == null && !timetablePreferences.onboardingDone) showOnboarding = true
        else syncTimetable()
    }
    fun syncExams() = syncAcademic(TimetableRequest.EXAMS)
    fun openExams() {
        examBackPage = if (page == "timetableSettings") page else ""
        page = "timetableExams"
    }
    LaunchedEffect(page, timetableAccount) {
        if (page != "timetableSync") return@LaunchedEffect
        if (!legacySyncRequested || Build.VERSION.SDK_INT >= 28) {
            page = timetableReturnPage
            return@LaunchedEffect
        }
        legacySyncRequested = false
        val saved = vm.state.value.schoolAccount
        if (saved == null || saved.password.isNullOrEmpty() || saved.paused) {
            page = "timetableLogin"
            return@LaunchedEffect
        }
        try {
            val result = TimetableSync.sync(activity, saved, timetableRequest) { timetableProgress = it }
            result.fold(onSuccess = { snapshot ->
                val current = vm.state.value.schoolAccount
                if (current?.account == saved.account && current.password == saved.password) {
                    saveAcademicSync(saved.account, timetableRequest, snapshot)
                }
            }, onFailure = {
                if (it is TimetableCredentialsRejectedException) vm.pauseSavedSchoolAccount(saved.account)
                reportAcademicError(timetableRequest, it.message ?: "同步失败，请重试")
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            reportAcademicError(timetableRequest, "同步暂不可用，请稍后重试")
        }
        page = timetableReturnPage
    }
    val laundryReminders=remember {LaundryReminders(activity)}
    var remindersEnabled by remember {mutableStateOf(laundryReminders.enabled)}
    val notificationPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        laundryReminders.setEnabled(granted);remindersEnabled=granted
        if(granted)vm.refreshOrder() else vm.notice("通知未获允许，请在系统设置中允许校日常发送通知")
    }
    fun setLaundryReminders(value:Boolean) {
        if(value && Build.VERSION.SDK_INT>=33 && ContextCompat.checkSelfPermission(activity,Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else {
            val allowed=!value || androidx.core.app.NotificationManagerCompat.from(activity).areNotificationsEnabled()
            laundryReminders.setEnabled(value && allowed);remindersEnabled=value && allowed
            if(!allowed)vm.notice("系统通知已关闭，请在设置中允许校日常发送通知")
            else if(value)vm.refreshOrder()
        }
    }
    fun navigate(target:String) { if(target=="orders") {tab=CampusTab.ORDERS;page=""} else page=target }
    val permissions=remember { if(Build.VERSION.SDK_INT>=31) arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION) }
    // A recreated Activity must not replay a previously requested transaction.
    var pendingBle by remember { mutableStateOf("") }
    var pendingBleCandidate by remember { mutableStateOf<com.beamjason.xiaorichang.ble.BleCandidate?>(null) }
    fun runBleAction(action:String) {
        when(action) {
            "scan"->vm.scanWater()
            "inspect"->vm.inspectConfiguredWater()
            "review"->vm.reviewWater()
            "start"->vm.operateWater(false)
            "finish"->vm.operateWater(true)
            "scanPower"->vm.scanBleAmmeters()
            "readPower"->{ pendingBleCandidate?.let { cand -> pendingBleCandidate=null; vm.bindAndReadBleAmmeter(cand) } }
            "refreshPower"->vm.refreshBleAmmeter()
            "manualSettle"->vm.manualSettleWater()
        }
    }
    val bleLauncher=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val allowed=permissions.all { p -> ContextCompat.checkSelfPermission(activity,p)==PackageManager.PERMISSION_GRANTED }
        val operation=pendingBle;pendingBle=""
        if(allowed && mayResumeBleAction(operation,page)) runBleAction(operation)
        else {
            if(operation=="readPower") pendingBleCandidate=null
            if(allowed) vm.notice("权限已更新，请回到原页面重新操作")
            else vm.notice(if(Build.VERSION.SDK_INT>=31) "需要附近设备权限才能使用蓝牙设备，可在系统设置中允许" else "此安卓版本需要定位权限来查找蓝牙设备，可在系统设置中允许")
        }
    }
    fun withBle(action:String) {
        if(permissions.any { ContextCompat.checkSelfPermission(activity,it)!=PackageManager.PERMISSION_GRANTED }) { pendingBle=action;bleLauncher.launch(permissions) }
        else runBleAction(action)
    }
    fun openWarmShower(startRequested:Boolean) {
        val current=vm.state.value
        val action=current.warmShowerAction()
        page=when(action) {
            WarmShowerAction.SIGN_IN -> "login"
            WarmShowerAction.SET_UP -> "dorm"
            else -> "water"
        }
        if(startRequested && current.canStartShowerFromHome()) {
            if(current.water.isCloudWater) vm.operateCloudWater(false)
            else withBle("start")
        }
    }
    fun exportDiagnostics() {scope.launch {
        try {
            val report=vm.waterDiagnosticReport()
            val uri=withContext(Dispatchers.IO) {
                val directory=File(activity.cacheDir,"water-diagnostics").apply{mkdirs()}
                val file=File(directory,"CampusDaily-water-diagnostics.json").apply{writeText(report)}
                FileProvider.getUriForFile(activity,"${BuildConfig.APPLICATION_ID}.fileprovider",file)
            }
            val send=Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM,uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.startActivity(Intent.createChooser(send,"分享热水诊断"))
        } catch(_:Exception){vm.notice("诊断文件暂时无法分享，请稍后重试")}
    }}
    var confirmExportWaterConfig by rememberSaveable { mutableStateOf(false) }
    val exportWaterConfigLauncher=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if(uri==null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val payload=vm.exportPersonalWaterConfigJson()
                withContext(Dispatchers.IO) {
                    (activity.contentResolver.openOutputStream(uri, "wt")
                        ?: activity.contentResolver.openOutputStream(uri))?.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                        ?: error("无法写入目标文件")
                }
                vm.notice("个人热水配置已保存，请妥善保管切勿外传")
            } catch(e:Exception) {
                vm.notice(message(e))
            }
        }
    }
    fun exportWaterConfig() {
        val s=vm.state.value
        val w=s.water
        when {
            s.storageIssue || s.transactionBusy -> vm.notice("当前状态暂不可导出，请稍后重试")
            !w.configured || w.access!=null -> vm.notice("尚未保存完整个人热水身份，请先在余额正常时读取并保存宿舍")
            else -> confirmExportWaterConfig=true
        }
    }
    fun exportPassive() {scope.launch {
        try {
            val uri=withContext(Dispatchers.IO) {
                val report=com.beamjason.xiaorichang.ble.WaterPassiveCapture.report(activity)
                val directory=File(activity.cacheDir,"water-diagnostics").apply{mkdirs()}
                val file=File(directory,"CampusDaily-water-passive-private.json").apply{writeText(report)}
                FileProvider.getUriForFile(activity,"${BuildConfig.APPLICATION_ID}.fileprovider",file)
            }
            val send=Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM,uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.startActivity(Intent.createChooser(send,"导出机身关水原始记录"))
        } catch(_:Exception){vm.notice("原始记录暂未生成，请完成现场操作后再导出")}
    }}
    var pendingCameraTarget by rememberSaveable { mutableStateOf("scanner") }
    var waterScanReturn by rememberSaveable { mutableStateOf("dorm") }
    val cameraLauncher=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if(granted) page=pendingCameraTarget
        else vm.notice(if(pendingCameraTarget=="waterScanner") "需要相机权限才能扫描水表二维码，也可以从相册选图或手动输入编号" else "需要相机权限才能扫描机身二维码，也可以从相册选图或粘贴二维码链接")
    }
    fun scan() {
        if(state.account==null) {page="laundryLogin";return}
        pendingCameraTarget="scanner"
        if(ContextCompat.checkSelfPermission(activity,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)page="scanner" else cameraLauncher.launch(Manifest.permission.CAMERA)
    }
    fun scanCloudWater(returnTo:String) {
        if(!state.campus.configured) {page="login";return}
        waterScanReturn=returnTo
        pendingCameraTarget="waterScanner"
        if(ContextCompat.checkSelfPermission(activity,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) page="waterScanner" else cameraLauncher.launch(Manifest.permission.CAMERA)
    }
    var decodingWasherPhoto by remember { mutableStateOf(false) }
    var photoScanMode by rememberSaveable { mutableStateOf("washer") }
    val washerPhotoPicker=rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if(uri==null || decodingWasherPhoto) return@rememberLauncherForActivityResult
        decodingWasherPhoto=true
        val modeSnapshot=photoScanMode
        scope.launch {
            try {
                if(modeSnapshot=="water") {
                    val qr=scanSingleQrCodeFromImage(activity,uri)
                    if(page=="waterScanner") page=waterScanReturn
                    vm.bindCloudWater(qr) { page="water" }
                } else {
                    when(val result=scanQrCodesFromImage(activity,uri)) {
                        is WasherPhotoCodes.One -> {
                            if(page=="scanner") page="laundry"
                            vm.scanWasher(result.qr)
                        }
                        else -> vm.notice(result.message)
                    }
                }
            } catch(e:CancellationException) {
                throw e
            } catch(e:Exception) {
                vm.notice(message(e))
            } finally {
                decodingWasherPhoto=false
            }
        }
    }
    fun pickWasherPhoto() {
        if(state.account==null) {page="laundryLogin";return}
        if(decodingWasherPhoto) return
        photoScanMode="washer"
        runCatching {
            washerPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }.onFailure {
            vm.notice("未能打开系统相册，可以尝试扫码或粘贴二维码链接")
        }
    }
    fun pickWaterPhoto(returnTo:String) {
        if(!state.campus.configured) {page="login";return}
        if(decodingWasherPhoto) return
        waterScanReturn=returnTo
        photoScanMode="water"
        runCatching {
            washerPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }.onFailure {
            vm.notice("未能打开系统相册，可以尝试扫码或手动输入水表编号")
        }
    }
    var platformOnlyImport by rememberSaveable {mutableStateOf(false)}
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null)scope.launch {
            try {
                val text=withContext(Dispatchers.IO) { activity.contentResolver.openInputStream(uri)?.use { input ->
                    val out=java.io.ByteArrayOutputStream();val buf=ByteArray(4096)
                    while(true) {val n=input.read(buf);if(n<0)break;require(out.size()+n<=65536){"配置文件超过大小限制"};out.write(buf,0,n)}
                    out.toString("UTF-8") } ?: error("无法读取所选文件") }
                vm.importConfig(text,platformOnlyImport)
            } catch(e:Exception) {vm.notice(message(e))}
        }
    }
    // Payment URLs are held only in this Activity's memory and are never restored
    // across recreation. A user explicitly selects one handoff for the same order.
    var pendingPayment by remember { mutableStateOf<PendingPayment?>(null) }
    var handoffError by remember { mutableStateOf(false) }
    fun handoff(destination:PaymentDestination,browser:Boolean=false,offer:PendingPayment?=null) {scope.launch {
        try {
            if(offer!=null) {
                val current=vm.state.value
                if(!mayOpenPendingPayment(current.checkout,current.account,offer.accountId,offer.orderId)) {
                    vm.notice("订单状态已变化，请刷新核对后再付款");return@launch
                }
            }
            val result=launchPayment(activity,destination,browser)
            if(result.noHandler && offer!=null && !browser) {
                handoffError=true;pendingPayment=offer
            } else vm.notice(result.message)
            vm.refreshOrder()
        } catch(e:Exception){vm.notice(message(e))}
    }}
    var ujingAppInstalled by remember { mutableStateOf(isUjingAppInstalled(activity)) }
    fun openUjingAppForPayment() {
        val current=vm.state.value
        if(current.storageIssue || current.transactionBusy) {
            vm.notice("当前正在处理订单或加密记录未核对，请稍后再试");return
        }
        if(!mayOpenUjingAppForPayment(current.checkout,current.account)) {
            vm.notice("订单状态已变化，请刷新核对后再付款");return
        }
        val result=launchUjingApp(activity)
        vm.notice(result.message)
        if(!result.noHandler) vm.refreshOrder()
    }
    fun payOrder() {vm.payOrder {destination->
        if(destination is PaymentDestination.Checkout){
            val record=vm.state.value.checkout
            val id=record?.orderId
            if(record==null || id==null)vm.notice("订单状态已变化，请刷新核对后再付款")
            else {handoffError=false;pendingPayment=PendingPayment(destination,record.accountId,id)}
        }
        else handoff(destination)
    }}
    fun import() {platformOnlyImport=false;importer.launch(arrayOf("application/json","application/octet-stream","*/*"))}
    fun importPlatform() {platformOnlyImport=true;importer.launch(arrayOf("application/json","application/octet-stream","*/*"))}
    pendingPayment?.let { offer ->
        AlertDialog(onDismissRequest={pendingPayment=null},title={Text("选择付款打开方式")},
            text={Text(if(handoffError) "系统没有打开支付宝。可尝试浏览器中转；卓易通能否唤起鸿蒙支付宝需视设备而定。" else "可直接打开支付宝。鸿蒙卓易通用户也可尝试浏览器中转。付款后请返回核对订单。")},
            confirmButton={TextButton(onClick={pendingPayment=null;handoff(offer.destination,offer=offer)}){Text("打开支付宝")}},
            dismissButton={Row {
                TextButton(onClick={pendingPayment=null;handoff(offer.destination,true,offer)}){Text("浏览器中转")}
                TextButton(onClick={pendingPayment=null}){Text("关闭")}
            }})
    }
    val apkInstaller=remember{ApkInstaller(activity.applicationContext)}
    val updates=remember{AppUpdates(activity.applicationContext,hasValidDownload={code,sha->apkInstaller.downloadedApk(code,sha)!=null},clearDownloads={apkInstaller.clearDownloads()})}
    val updateState by updates.state.collectAsStateWithLifecycle()
    // 记录一次待安装（绑定版本号与 SHA-256）：从“未知来源”设置返回后再次校验状态与安装包身份，避免安装旧包。
    var pendingInstall by remember{mutableStateOf<PendingInstall?>(null)}
    val installSettingsIntent=remember{Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:${activity.packageName}"))}
    fun launchVerifiedInstall(target:PendingInstall){scope.launch{
        val current=updates.state.value
        if(!current.readyToInstall || current.latestCode!=target.versionCode || !current.packageSha256.equals(target.sha256,ignoreCase=true) || !target.file.exists()) {
            updates.invalidateDownload("安装包状态已更新，请重新下载")
            apkInstaller.clearDownloads()
            vm.notice("安装包已失效，请重新下载")
            return@launch
        }
        runCatching{apkInstaller.verifyArchive(target.file,target.versionCode)}
            .onFailure{
                updates.invalidateDownload(message(it))
                apkInstaller.clearDownloads()
                vm.notice(message(it))
                return@launch
            }
        runCatching{apkInstaller.install(target.file)}.onFailure{vm.notice("无法打开安装器：${it.message}")}
    }}
    val installPermission=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        val target=pendingInstall;pendingInstall=null
        if(target!=null && apkInstaller.canInstall())launchVerifiedInstall(target)
        else if(target!=null)vm.notice("仍未允许“安装未知应用”，更新已下载，授权后可再次点击安装")
    }
    fun installApk(target:PendingInstall){
        if(apkInstaller.canInstall()||Build.VERSION.SDK_INT<26)launchVerifiedInstall(target)
        else {pendingInstall=target;runCatching{installPermission.launch(installSettingsIntent)}.onFailure{pendingInstall=null;vm.notice("请到系统设置允许“安装未知应用”后重试")}}
    }
    fun downloadUpdate(){scope.launch{
        val current=updates.state.value
        if(current.downloading) { return@launch }
        val url=current.packageUrl;val sha=current.packageSha256;val size=current.packageSize;val code=current.latestCode
        if(url==null || sha==null || code<=0){vm.notice("当前没有可下载的安装包");return@launch}
        pendingInstall=null
        updates.markDownloading()
        try {
            val result=apkInstaller.download(url,code,sha,size){pct->updates.updateProgress(pct)}
            if(updates.markReadyToInstall(code,result.sha256)) installApk(PendingInstall(result.file,code,result.sha256))
            else apkInstaller.clearDownloads()
        } catch(e:CancellationException){
            updates.markDownloadCancelled()
            apkInstaller.clearDownloads()
            throw e
        } catch(e:Exception){
            updates.markDownloadFailed(message(e))
        }
    }}
    fun openUpdate(){if(updates.state.value.packageUrl!=null){navigate("updates");downloadUpdate()}else updates.state.value.url?.let{activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(it)))}}
    if(updateState.prompt)AlertDialog(onDismissRequest=updates::dismiss,title={Text("发现新版本")},text={Text(updateState.message)},confirmButton={TextButton({updates.dismiss();if(updates.state.value.packageUrl!=null){navigate("updates");downloadUpdate()} else openUpdate()}){Text(if(updateState.packageUrl!=null)"立即更新" else "查看更新")}},dismissButton={TextButton(updates::dismiss){Text("稍后再说")}})
    val immediateKey=state.checkout?.let{if(ImmediatePolling.needed(it))"${it.orderId}:${it.startAttempt}" else "regular"} ?: "regular"
    LaunchedEffect(immediateKey) {
        var activeSince=System.currentTimeMillis();var wasActive=false
        while(isActive && ImmediatePolling.needed(vm.state.value.checkout)) {
            val active=activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if(active){if(!wasActive)activeSince=System.currentTimeMillis();vm.refreshOrder(false)}
            wasActive=active;delay(ImmediatePolling.interval(vm.state.value.checkout,activeSince))
        }
    }
    LaunchedEffect(Unit) {vm.resume()}
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {scope.launch{updates.check()};vm.resume();laundryReminders.restore();mode=glassMode(activity,glassEnabled);ujingAppInstalled=isUjingAppInstalled(activity)}
    LaunchedEffect(page,tab,state.campus.owner,state.water.hasPlatform,state.water.isCloudWater,state.storageIssue) {
        if(page=="dorm" && state.campus.configured && state.water.hasPlatform && !state.water.isCloudWater && state.dormSetup.levels.isEmpty())vm.loadDorm()
        if(page=="water" && !restoreWarmCloudClock && !state.storageIssue && state.campus.configured && state.water.isCloudWater && System.currentTimeMillis()-state.cloudWater.lastCheckedAt>5_000L)vm.refreshCloudWater(false)
        if(page=="laundry")vm.refreshWasher()
        if(tab==CampusTab.ORDERS && page.isBlank() && state.campus.configured)vm.loadCardRecords(false)
        while(isActive) {
            delay(30_000)
            if(!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))continue
            if(page=="laundry")vm.refreshWasher(force=false)
            if(tab==CampusTab.ORDERS || page=="laundry" || laundryReminders.enabled)vm.refreshOrder(false)
        }
    }
    LaunchedEffect(warmHome, page, state.campus.cardOwner, state.campus.configured) {
        if ((warmHome || page == "cardRecords") && state.campus.configured) vm.loadCardRecords()
    }
    LaunchedEffect(restoreWarmCloudClock, warmWater, state.campus.owner, state.water.cloudDeviceCode) {
        if (restoreWarmCloudClock) vm.refreshCloudWater(includeBilling=warmWater)
    }
    LaunchedEffect(state.message) {state.message?.let {snackbar.showSnackbar(it);vm.notice(null)}}
    fun closePage() {
        if (page == "login" || page == "timetableLogin") vm.clearLoginError()
        if (page == "laundryLogin") vm.clearLaundryLoginState()
        page = when (page) {
            "scanner" -> "laundry"
            "waterScanner" -> waterScanReturn
            "webLogin" -> "login"
            "timetableLogin", "timetableSync" -> timetableReturnPage
            "timetableExams" -> examBackPage
            "rechargeCard", "rechargePower" -> "recharge"
            else -> ""
        }
    }
    BackHandler(page.isNotBlank() || tab != CampusTab.TODAY) {
        if (page.isNotBlank()) closePage() else chooseTab(if (timetableTab) CampusTab.TODAY else CampusTab.TIMETABLE)
    }
    if(page=="scanner") {BarcodeCamera(onFound={page="laundry";vm.scanWasher(it)},onClose={page="laundry"},onError=vm::notice,onPickPhoto=::pickWasherPhoto,notice=state.message,onDismissNotice={vm.notice(null)});return}
    if(page=="waterScanner") {BarcodeCamera(onFound={qr->page=waterScanReturn;vm.bindCloudWater(qr){page="water"}},onClose={page=waterScanReturn},onError=vm::notice,onPickPhoto={pickWaterPhoto(waterScanReturn)},notice=state.message,onDismissNotice={vm.notice(null)},prompt="对准水表二维码");return}
    val titles=mapOf("settings" to "设备与设置","cardRecords" to "校园卡记录","water" to "热水洗澡","laundry" to "洗衣机","setup" to "首次配置","dorm" to "宿舍与水控","powerSetup" to "绑定宿舍电表","login" to "连接校园卡","timetableLogin" to "登录学校账号","timetableSync" to "同步${timetableRequest.title}","timetableSettings" to "课表设置","timetableExams" to "考试安排","webLogin" to "学校网页登录","laundryLogin" to "U净登录","recharge" to "校园充值","rechargeCard" to "校园卡充值","rechargePower" to "宿舍电费充值","import" to "导入热水配置","washerSetup" to "常用洗衣机","reminders" to "洗衣提醒","updates" to "版本与更新","advanced" to "故障排查","usage" to "快捷使用")
    // WebView draws through Android's native view hierarchy. Do not record its
    // content into the Compose glass backdrop; vendor GPU paths can retain a
    // blank frame while the DOM continues loading normally.
    val nativeBrowserPage=page in setOf("webLogin","rechargeCard","rechargePower")
    fun refreshHome() {
        if (!state.campus.configured && !state.campus.isBleAmmeter && state.checkout?.orderId == null) {
            vm.notice("请先登录学校账号")
            return
        }
        if (state.campus.configured) {
            vm.refresh(true)
            if (warmHome) vm.loadCardRecords(true)
        }
        if (state.campus.isBleAmmeter && permissions.all {
            ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
        }) vm.refreshBleAmmeter()
        if (state.checkout?.orderId != null) vm.refreshOrder(true)
    }
    val isSettingsPage = page == "timetableSettings" || page == "settings" || (page.isEmpty() && tab == CampusTab.DEVICES)
    val showCampusAurora = !nativeBrowserPage && !timetableHome && !isSettingsPage && page != "timetableSync" && page !in setOf("scanner", "waterScanner")
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
    val auroraClock by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000L)
            value = System.currentTimeMillis()
        }
    }
    val activeCourseAccent = remember(timetable, timetablePreferences, auroraClock) {
        activeTimetableAccent(timetable, timetablePreferences, auroraClock)
    }
    if (showCampusAurora) {
        CampusAuroraBackground(
            colorStops = kekeAuroraPalette(activeCourseAccent),
            modifier = Modifier.fillMaxSize(),
            heightFraction = 0.46f,
            opacity = 0.92f,
            lightScale = 0.54f
        )
    }
    Scaffold(containerColor=Color.Transparent,contentColor=MaterialTheme.colorScheme.onBackground,contentWindowInsets=WindowInsets.safeDrawing,
        topBar={if(!warmHome && !timetableHome) CampusHeader(titles[page] ?: tab.title,large=page.isBlank() && tab!=CampusTab.DEVICES,back=if(page.isNotBlank()) ::closePage else null,settings=if(page.isEmpty() && tab==CampusTab.CAMPUS)({tab=CampusTab.DEVICES})else null,refresh=if(page=="laundry")({vm.refreshWasher()})else null)},
        bottomBar={
            if(!warmWater && page!="timetableSync") RefinedTabBar(tabs.indexOf(tab),{closePage();chooseTab(tabs[it]);page=""},backdrop,if(nativeBrowserPage)GlassMode.SOLID else mode,tabs)
        },
        snackbarHost={SnackbarHost(snackbar)}) {padding ->
        val contentModifier=Modifier.fillMaxSize().then(if(nativeBrowserPage || warmWater)Modifier else Modifier.layerBackdrop(backdrop))
        Box(if (nativeBrowserPage) contentModifier.background(MaterialTheme.colorScheme.background) else contentModifier) {
        when(if(page.isEmpty() && tab==CampusTab.DEVICES) "settings" else page) {
            "timetableSync" -> TimetableSyncScreen(timetableProgress, ::closePage, isExam = timetableRequest == TimetableRequest.EXAMS)
            "timetableExams" -> TimetableExamsScreen(exams, examError, padding, ::syncExams)
            "timetableSettings" -> TimetableSettingsScreen(
                padding = padding,
                settings = timetablePreferences,
                snapshot = timetable,
                exactReminders = exactTimetableReminders,
                courseSync = timetable?.let { "上次同步 ${SchoolCalendar.dayTitle(it.syncedAt)}" } ?: "尚未同步课表",
                examSync = exams?.let { "已缓存 ${it.items.size} 场考试，点击查看或刷新" } ?: "查看或同步本学期考表",
                savedAccountMasked = state.schoolAccount?.takeIf { !it.password.isNullOrEmpty() && !it.paused }?.masked,
                updateState = updateState,
                update = ::setTimetablePreferences,
                setReminder = { setTimetableReminder(it) },
                openExactSettings = {
                    if (Build.VERSION.SDK_INT >= 31) runCatching {
                        activity.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${activity.packageName}")))
                    }.onFailure { vm.notice("请在系统设置中允许校日常安排闹钟和提醒") }
                },
                testReminder = { vm.notice(if (TimetableReminders.test(activity)) "已发送测试提醒" else "请在系统设置允许课前通知") },
                calendarStatus = calendarStatus,
                setCalendarReminder = ::setCalendarReminder,
                retryCalendar = {
                    if (TimetableCalendar.hasPermission(activity)) calendarRefresh++ else requestCalendarAccess(false)
                },
                testCalendar = {
                    scope.launch {
                        val seconds = withContext(Dispatchers.IO) { TimetableCalendar.test(activity.applicationContext) }
                        vm.notice(if (seconds != null) "已写入测试日程，约 ${seconds} 秒后由系统日历提醒" else "无法写入测试日程，请检查日历权限")
                    }
                },
                syncCourses = ::syncTimetable,
                openExams = ::openExams,
                onClearSavedPassword = vm::clearSavedPassword,
                onOpenLogin = {
                    syncAfterLogin = false
                    timetableReturnPage = page
                    page = "timetableLogin"
                },
                onClearTimetableData = {
                    scope.launch {
                        val calendarCleared = withContext(Dispatchers.IO) {
                            runCatching { timetableStore.clear() }
                            runCatching { examStore.clear() }
                            TimetableReminders.clear(activity.applicationContext)
                            TimetableCalendar.clearManaged(activity.applicationContext)
                        }
                        timetable = null
                        exams = null
                        setTimetablePreferences(timetablePreferences.copy(customFirstMonday = null, exemptCourseNames = emptySet()))
                        calendarRefresh++
                        vm.notice(if (calendarCleared) "已清空本机课表与考试数据" else "已清空本机课表与考试数据，但缺少日历权限未能清理系统日历日程")
                    }
                },
                onCheckUpdate = {
                    scope.launch {
                        updates.check(true)
                        val s = updates.state.value
                        if (s.url != null) navigate("updates") else vm.notice(s.message)
                    }
                },
                onOpenUpdatesPage = { navigate("updates") },
                onReplayOnboarding = { showOnboarding = true },
                onMessage = vm::notice
            )
            "settings" -> DevicesScreen(state,padding,::navigate,remindersEnabled,updateState.url!=null,vm::unlockDebtShower,themeStore,vm::notice){vm.setAllowsDebtShower(it)}
            "cardRecords" -> RefreshablePage(
                isRefreshing=state.cardRecords.loading,
                onRefresh={vm.loadCardRecords(true)},
                padding=padding,
                spacing=0.dp
            ) {
                CardRecordsSection(
                    configured=state.campus.configured,
                    state=state.cardRecords,
                    onLogin={navigate("login")},
                    onRefresh={vm.loadCardRecords(true)},
                    onLoadMore=vm::loadMoreCardRecords,
                    onSelectSpan=vm::setSpendSpan,
                    onToggleCategory=vm::toggleSpendCategory
                )
            }
            "reminders"->ReminderSettingsScreen(padding,remindersEnabled,::setLaundryReminders){runCatching{laundryReminders.test()}.onSuccess{vm.notice("已安排10秒测试提醒，请切到后台查看")}.onFailure{vm.notice(message(it))}}
            "updates"->UpdateSettingsScreen(padding,updateState,{updates.setEnabled(it)},{scope.launch{updates.check(true)}},::openUpdate,{activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://jasonbeam.github.io/campus-daily/")))},state.allowsDebtShower,state.debtShowerTurnOffUnstored,vm::unlockDebtShower,{vm.setAllowsDebtShower(it)},{downloadUpdate()},{val s=updates.state.value;val sha=s.packageSha256;val file=if(s.readyToInstall && sha!=null)apkInstaller.downloadedApk(s.latestCode,sha) else null;if(file!=null && sha!=null)installApk(PendingInstall(file,s.latestCode,sha)) else {updates.invalidateDownload("安装包已失效或被清理，请重新下载");apkInstaller.clearDownloads()}})
            "advanced"->AdvancedSettingsScreen(state,padding,::navigate,glassEnabled,{enabled->glassEnabled=enabled;appearance.edit().putBoolean("glass",enabled).apply();mode=glassMode(activity,enabled)},::exportDiagnostics,{navigate("water");withBle("review")},::exportPassive,::exportWaterConfig)
            "usage"->Page(padding){Group{NativeText("在日常页打开热水或洗衣机，使用已保存的配置。");Hint("更换宿舍、重新登录或添加机器，可进入账号与设备设置。")}}
            "recharge"->RechargeMenuScreen(padding){browser->
                val target=if(browser)"https://wxmpurl.cn/I0xUgrvZt1g" else "weixin://dl/business/?t=I0xUgrvZt1g"
                try { activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(target))) }
                catch(_:android.content.ActivityNotFoundException){vm.notice("未能打开微信，请确认已安装微信，或使用官方中转页。")}
                catch(_:SecurityException){vm.notice("系统阻止打开入口，请在微信搜索学校官方服务。")}
            }
            "water"->if(warmWater) WarmShowerScreen(
                state,
                padding,
                ::navigate,
                operate={finish ->
                    if(state.water.isCloudWater) vm.operateCloudWater(finish)
                    else withBle(if(finish)"finish" else "start")
                },
                inspectBle={withBle("inspect")},
                reviewBle={withBle("review")},
                manualSettleBle={
                    val saved=state.waterSession?.let{it.stage==com.beamjason.xiaorichang.ble.ShowerStage.SETTLEMENT_PENDING && !it.consumption.isNullOrBlank()}==true
                    if(saved) vm.manualSettleWater() else withBle("manualSettle")
                },
                dismissBle={vm.dismissUnresolvedWater()},
                refreshCloud={vm.refreshCloudWater(deep=state.water.cloudGatewayEnum==com.beamjason.xiaorichang.net.CloudWaterGateway.DEVPLAT)},
                forceCloseCloud={vm.operateCloudWater(close=true,forceWhenUnconfirmed=true)},
                confirmStoppedCloud={vm.confirmCloudWaterStopped()},
                clearCloud={vm.clearCloudWaterBinding { page="dorm" }}
            ) else WaterScreen(
                state,
                padding,
                ::navigate,
                inspect={withBle("inspect")},
                review={withBle("review")},
                operate={finish->withBle(if(finish)"finish" else "start")},
                manualSettle={
                    val saved=state.waterSession?.let{it.stage==com.beamjason.xiaorichang.ble.ShowerStage.SETTLEMENT_PENDING && !it.consumption.isNullOrBlank()}==true
                    if(saved) vm.manualSettleWater() else withBle("manualSettle")
                },
                dismissBle={vm.dismissUnresolvedWater()},
                cloudRefresh={ vm.refreshCloudWater(deep=state.water.cloudGatewayEnum==com.beamjason.xiaorichang.net.CloudWaterGateway.DEVPLAT) },
                cloudOperate={ close -> vm.operateCloudWater(close) },
                cloudForceClose={ vm.operateCloudWater(close=true,forceWhenUnconfirmed=true) },
                cloudConfirmStopped={ vm.confirmCloudWaterStopped() },
                cloudScan={ scanCloudWater("water") },
                cloudPickPhoto={ pickWaterPhoto("water") },
                cloudBind={ code -> vm.bindCloudWater(code) { page="water" } },
                cloudSync={ vm.syncCloudWaterBinding { page="water" } },
                cloudClear={ vm.clearCloudWaterBinding { page="dorm" } }
            )
            "setup"->SetupScreen(state,padding,::navigate)
            "dorm"->DormScreen(
                state,
                padding,
                vm,
                {withBle("scan")},
                ::importPlatform,
                ::navigate,
                onSaved={if(page=="dorm"){tab=CampusTab.CAMPUS;page=""}},
                cloudWaterActions=CloudWaterSetupActions(
                    onScan={ scanCloudWater("dorm") },
                    onPickPhoto={ pickWaterPhoto("dorm") },
                    onBind={ code -> vm.bindCloudWater(code) { page="water" } },
                    onSync={ vm.syncCloudWaterBinding { page="water" } },
                    onClear={ vm.clearCloudWaterBinding() }
                )
            )
            "powerSetup"->PowerSetupScreen(
                state,
                padding,
                vm,
                ::navigate,
                onScanBle={ withBle("scanPower") },
                onReadBle={ candidate -> pendingBleCandidate=candidate; withBle("readPower") },
                onRefreshBle={ withBle("refreshPower") }
            )
            "washerSetup"->WasherSetupScreen(state,padding,LaundryActions(vm::selectWasher,vm::scanWasher,{vm.refreshWasher()},vm::createOrder),::navigate,::scan,::pickWasherPhoto)
            "laundryLogin"->LaundryLoginScreen(state,padding,vm,onSuccess={ if(page=="laundryLogin") page="laundry" })
            "laundry"->LaundryScreen(state,padding,LaundryActions(vm::selectWasher,vm::scanWasher,{vm.refreshWasher()},vm::createOrder,{vm.refreshOrder()},vm::cancelOrder,::payOrder,vm::createImmediateOrder,if(ujingAppInstalled)::openUjingAppForPayment else null),::navigate,::scan,::pickWasherPhoto)
            "login", "timetableLogin"->SchoolLoginScreen(
                s=state,
                padding=padding,
                onLogin={account,password,savePassword->
                    val fromTimetable = page == "timetableLogin"
                    vm.loginWithPassword(account,password,savePassword) { saved ->
                        if (fromTimetable && page == "timetableLogin") {
                            val shouldSync = syncAfterLogin
                            syncAfterLogin = false
                            page = timetableReturnPage
                            if (savePassword && shouldSync) syncAcademic(timetableRequest)
                        } else if (!fromTimetable) {
                            page=if(vm.state.value.water.anyWaterConfigured) "" else if(saved.portalDormAddress.isNotBlank()) "dorm" else "setup"
                        }
                    }
                },
                onClearSavedPassword=vm::clearSavedPassword,
                onOpenSchoolSite={
                    runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(SchoolEndpoints.CAS_SITE_URL))) }
                        .onFailure { vm.notice("无法打开浏览器，请手动访问学校官网登录") }
                },
                onUseWebLogin={ vm.clearLoginError(); page="webLogin" },
                onDismissError=vm::clearLoginError,
                fromTimetable = page == "timetableLogin"
            )
            "webLogin"->Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).padding(horizontal=12.dp)) {OfficialBrowser(onLogin={value->vm.acceptLogin(value){page=if(vm.state.value.water.anyWaterConfigured)"" else if(value.portalDormAddress.isNotBlank())"dorm" else "setup"}},onError=vm::notice)}
            "import"->Page(padding){Group {Text("导入一次热水配置",style=MaterialTheme.typography.titleLarge);Hint("选择开发者提供的平台配置，或你本人的 waterconfig 文件。之后通过学校账号选择自己的宿舍。");ActionButton("选择配置文件",onClick=::import)}}
            else->when(tab) {
                CampusTab.TODAY, CampusTab.WEEK -> timetableUiState.SaveableStateProvider("timetable") {
                    TimetableScreen(timetable, exams, timetablePreferences, tab==CampusTab.WEEK, padding, timetableError, ::syncTimetableWithOnboarding,
                        {chooseTab(CampusTab.WEEK)}, {page="timetableSettings"}, ::openExams,
                        onToggleExempt = { courseName ->
                            val current = timetablePreferences.exemptCourseNames
                            val next = if (courseName in current) current - courseName else current + courseName
                            setTimetablePreferences(timetablePreferences.copy(exemptCourseNames = next))
                            vm.notice(if (courseName in current) "已恢复「$courseName」" else "已将「$courseName」设为免听")
                        })
                }
                CampusTab.CAMPUS -> if (warmHome) {
                    WarmHomeScreen(
                        state,
                        padding,
                        ::navigate,
                        ::refreshHome,
                        ::openWarmShower,
                        showSetupBanner = !timetablePreferences.setupBannerDismissed,
                        onDismissSetupBanner = { setTimetablePreferences(timetablePreferences.copy(setupBannerDismissed = true)) }
                    )
                } else {
                    HomeScreen(
                        state,
                        padding,
                        ::navigate,
                        ::refreshHome,
                        refreshBlePower={withBle("refreshPower")},
                        setupBannerDismissed = timetablePreferences.setupBannerDismissed,
                        onDismissSetupBanner = { setTimetablePreferences(timetablePreferences.copy(setupBannerDismissed = true)) }
                    )
                }
                else->OrdersScreen(state,padding,::navigate,{
                    if(state.checkout?.orderId!=null) vm.refreshOrder(true)
                    if(state.campus.configured) vm.loadCardRecords(true)
                },vm::cancelOrder,::payOrder,{vm.loadCardRecords(true)},vm::loadMoreCardRecords,vm::setSpendSpan,vm::toggleSpendCategory)
            }
        }
        }
    }
    if (showOnboarding) {
        KekeOnboardingDialog(
            initial = timetablePreferences,
            alreadySignedIn = !state.schoolAccount?.password.isNullOrEmpty() && state.schoolAccount?.paused != true,
            onDismiss = { showOnboarding = false },
            onComplete = { outcome ->
                showOnboarding = false
                val hasNotifPermission = Build.VERSION.SDK_INT < 33 ||
                    ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                val notificationsAllowed = androidx.core.app.NotificationManagerCompat.from(activity).areNotificationsEnabled()
                val enableNow = outcome.reminderEnabled && hasNotifPermission && notificationsAllowed
                pendingReminderEnable = outcome.reminderEnabled && !enableNow
                setTimetablePreferences(
                    timetablePreferences.copy(
                        campus = outcome.campus,
                        leadMinutes = outcome.leadMinutes,
                        reminderEnabled = if (outcome.reminderEnabled) enableNow else false,
                        onboardingDone = true
                    )
                )
                if (outcome.syncNow) syncTimetable()
            }
        )
    }
    if (confirmExportWaterConfig) {
        AlertDialog(
            onDismissRequest = { confirmExportWaterConfig = false },
            title = { Text("导出个人热水配置备份？") },
            text = { Text("备份文件包含你的个人热水身份与宿舍水控编号（不含平台密钥），请仅保存在本机私密目录，切勿分享给他人或上传云端。") },
            confirmButton = {
                TextButton(
                    enabled = !state.storageIssue && !state.transactionBusy && state.water.configured && state.water.access == null,
                    onClick = {
                        confirmExportWaterConfig = false
                        exportWaterConfigLauncher.launch("waterconfig.json")
                    }
                ) { Text("继续导出") }
            },
            dismissButton = { TextButton(onClick = { confirmExportWaterConfig = false }) { Text("取消") } }
        )
    }
    if (showDormPrompt && page.isEmpty() && timetableTab && !state.water.anyWaterConfigured && !state.storageIssue && !state.transactionBusy) {
        DormQuickSetupSheet(
            portalDormAddress = state.campus.portalDormAddress,
            onConfigureDorm = {
                showDormPrompt = false
                setTimetablePreferences(timetablePreferences.copy(dormPromptDismissed = true))
                page = "dorm"
            },
            onDismiss = {
                showDormPrompt = false
                setTimetablePreferences(timetablePreferences.copy(dormPromptDismissed = true))
            }
        )
    }
    }
}
