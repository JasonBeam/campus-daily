package com.beamjason.xiaorichang.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Dp
import com.beamjason.xiaorichang.data.*
import com.beamjason.xiaorichang.net.*
import com.beamjason.xiaorichang.ble.BleCandidate
import com.beamjason.xiaorichang.ble.ShowerStage
import com.beamjason.xiaorichang.core.AmmeterProtocol
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun Page(padding:PaddingValues=PaddingValues(),modifier:Modifier=Modifier,spacing:Dp=18.dp,top:Dp=20.dp,content:@Composable ColumnScope.()->Unit) {
    // Put bottom inset inside contentPadding so scrolled cards glide behind the
    // floating glass tab bar instead of clipping to a solid dark band above it,
    // while keeping the final item fully scrollable above the capsule.
    LazyColumn(modifier.fillMaxSize(),contentPadding=PaddingValues(start=20.dp,end=20.dp,
        top=padding.calculateTopPadding()+top,bottom=padding.calculateBottomPadding()+24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        item { Column(Modifier.widthIn(max=560.dp).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(spacing),content=content) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RefreshablePage(
    isRefreshing:Boolean,
    onRefresh:()->Unit,
    padding:PaddingValues=PaddingValues(),
    spacing:Dp=18.dp,
    top:Dp=20.dp,
    content:@Composable ColumnScope.()->Unit
) {
    val pullState=rememberPullToRefreshState()
    val haptic=LocalHapticFeedback.current
    val reachedThreshold by remember { derivedStateOf { pullState.distanceFraction>=1f } }
    LaunchedEffect(reachedThreshold) {
        if(reachedThreshold && !isRefreshing) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }
    val density=LocalDensity.current
    val threshold=64.dp
    // Position the pull-to-refresh container below the opaque top bar so the
    // spinner slides out visibly instead of being hidden behind CampusHeader.
    Box(
        Modifier.fillMaxSize()
            .padding(top=padding.calculateTopPadding())
            .clipToBounds()
            .pullToRefresh(isRefreshing=isRefreshing,state=pullState,threshold=threshold,onRefresh=onRefresh)
    ) {
        Page(
            padding=PaddingValues(bottom=padding.calculateBottomPadding()),
            modifier=Modifier.graphicsLayer {
                val fraction=pullState.distanceFraction.coerceIn(0f,1.35f)
                translationY=fraction*with(density){48.dp.toPx()}
            },
            spacing=spacing,
            top=top,
            content=content
        )
        PullToRefreshDefaults.Indicator(
            state=pullState,
            isRefreshing=isRefreshing,
            modifier=Modifier.align(Alignment.TopCenter),
            containerColor=MaterialTheme.colorScheme.surface,
            color=MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
fun NavRow(title:String,detail:String,icon:ImageVector=Icons.Default.Settings,done:Boolean=false,enabled:Boolean=true,onClick:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled=enabled,onClick=onClick).padding(vertical=10.dp).heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
        Icon(if(done) Icons.Default.CheckCircle else icon,null,tint=if(enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.size(24.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) { NativeText(title,fontWeight=FontWeight.Medium,color=if(enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant); Hint(detail) }
        Icon(Icons.Default.ChevronRight,null,tint=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.size(14.dp))
    }
}

@Composable
fun HomeScreen(
    s:CampusUiState,
    padding:PaddingValues,
    navigate:(String)->Unit,
    refresh:()->Unit,
    refreshBlePower:()->Unit={},
    setupBannerDismissed:Boolean=false,
    onDismissSetupBanner:()->Unit={}
) {
    RefreshablePage(
        isRefreshing=s.busy.any {it in setOf("card","power","orderRefresh")},
        onRefresh=refresh,
        padding=padding,
        spacing=14.dp,
        top=4.dp
    ) {
            NativeText(s.campus.dorm.ifBlank { s.campus.bleMeterName.ifBlank { "尚未选择宿舍" } },style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Group(padding=PaddingValues(start=16.dp,end=16.dp,top=6.dp,bottom=16.dp),spacing=16.dp) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    NativeText("双余额",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                    if(s.campus.isBleAmmeter) {
                        TextButton(
                            onClick=refreshBlePower,
                            enabled=!s.storageIssue && !s.transactionBusy && "power" !in s.busy && "powerScan" !in s.busy,
                            contentPadding=PaddingValues(horizontal=8.dp,vertical=4.dp)
                        ) { NativeText("蓝牙查电") }
                        Spacer(Modifier.width(4.dp))
                    }
                    PlainAction(if(s.campus.buildingId.isBlank())"绑定电表" else "电表设置"){navigate("powerSetup")}
                }
                BoxWithConstraints {
                    val power:@Composable (Modifier)->Unit={ m -> Column(m,verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        NativeText(if(s.campus.isBleAmmeter) "电费余额" else "宿舍电量",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        if(s.campus.isBleAmmeter) {
                            MetricValue(s.cache.power?.balance?.let(::money) ?: "—","元")
                            Column(verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                Hint("表计读数 "+(s.cache.power?.remaining?.let { "$it 度" } ?: "未获取"))
                                Hint("蓝牙直连 · "+s.campus.bleMeterName.ifBlank { s.cache.power?.room ?: "电表" })
                            }
                        } else {
                            MetricValue(s.cache.power?.remaining?.let(::money) ?: "—","度")
                            Column(verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                Hint("电费 "+(s.cache.power?.balance?.let {"¥${money(it)}"} ?: "未获取"))
                                Hint("昨日 "+(s.cache.power?.yesterday?.let {"${money(it)} 度"} ?: "未返回"))
                            }
                        }
                        Hint(if("power" in s.busy)"正在更新…" else if(s.cache.powerAt>0)"${if(s.powerError!=null)"上次" else "查询"} ${clock(s.cache.powerAt)}" else "尚未查询")
                        s.powerError?.let {Hint(it,true)}
                    } }
                    val card:@Composable (Modifier)->Unit={m -> Column(m,verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        NativeText("校园卡",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        MetricValue(s.cache.card?.let(::money) ?: "—","元")
                        Column(verticalArrangement=Arrangement.spacedBy(5.dp)) {Hint("校园消费余额");Hint(if(s.cardError!=null)"上次数据" else if("card" in s.busy)"正在更新…" else if(s.cache.cardAt>0)"已更新" else "等待查询")}
                        Hint(if(s.cache.cardAt>0)"查询 ${clock(s.cache.cardAt)}" else "尚未查询")
                        s.cardError?.let {Hint(it,true)}
                    } }
                    if(maxWidth<286.dp || LocalDensity.current.fontScale>1.3f)Column(verticalArrangement=Arrangement.spacedBy(18.dp)){power(Modifier.fillMaxWidth());HorizontalDivider();card(Modifier.fillMaxWidth())}
                    else Row(horizontalArrangement=Arrangement.spacedBy(16.dp)){power(Modifier.weight(1f));card(Modifier.weight(1f))}
                }
                PlainAction("校园充值 ↗"){navigate("recharge")}
            }
            if(s.setupCount<2 && !setupBannerDismissed) Group(padding=PaddingValues(start=16.dp,end=4.dp,top=6.dp,bottom=6.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.fillMaxWidth().clickable(role=Role.Button){navigate("setup")}) {
                    Icon(Icons.Outlined.Tune,null,Modifier.size(20.dp),tint=MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                        NativeText("继续完成设置（${s.setupCount}/2）",style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.Medium)
                        Hint("学校账号与宿舍，洗衣机可稍后添加")
                    }
                    IconButton(onClick=onDismissSetupBanner) {
                        Icon(Icons.Outlined.Close,"隐藏提示",Modifier.size(18.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            BoxWithConstraints {
                val waterDetail = if(s.water.isCloudWater) {
                    s.water.cloudDeviceName.ifBlank { s.campus.dorm.ifBlank { "扫码水表" } }
                } else {
                    s.water.room.ifBlank { s.campus.dorm }
                }
                val waterStatus = if(s.water.isCloudWater) {
                    if(s.cloudWater.statusUnconfirmed) "待核对" else when(s.cloudWater.status) {
                        CloudWaterStatus.BUSY -> "正在洗澡"
                        CloudWaterStatus.FREE -> "可开水"
                        CloudWaterStatus.OFFLINE -> "水表离线"
                        CloudWaterStatus.DEVICE_BUSY -> "有人在用"
                        CloudWaterStatus.UNKNOWN, null -> "已绑定"
                    }
                } else if(!s.water.configured && !s.water.bleRoomBound) "待配置" else if(s.unresolvedWater) waterLabel(s) else "可连接"
                val water:@Composable (Modifier)->Unit={m->ServiceFeature(m,"热水洗澡",waterDetail,waterStatus,CampusSymbols.Drop){navigate("water")}}
                val laundry:@Composable (Modifier)->Unit={m->ServiceFeature(m,"洗衣机",s.washer?.let {"常用 · ${it.number}号"} ?: "登录与扫码绑定",s.washer?.label ?: "待配置",CampusSymbols.Washer){navigate("laundry")}}
                if(maxWidth<302.dp || LocalDensity.current.fontScale>1.3f)Column(verticalArrangement=Arrangement.spacedBy(12.dp)){water(Modifier.fillMaxWidth());laundry(Modifier.fillMaxWidth())}
                else Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){water(Modifier.weight(1f));laundry(Modifier.weight(1f))}
            }
            if(s.unresolvedLaundry)Group {NavRow("洗衣订单",s.checkout?.order?.label ?: "订单结果待核对",Icons.Default.History){navigate("orders")}}
            s.waterSession?.takeIf {it.stage==ShowerStage.SETTLED}?.let {last->Group(padding=PaddingValues(16.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        NativeText(if(last.manuallyClosed) "上次热水 · 已手动结束" else "上次热水 · 已结算",style=MaterialTheme.typography.bodyMedium)
                        last.endedAt?.let {Hint(if(last.manuallyClosed) "${time(it)} · 请以校园卡账单为准" else time(it))}
                    }
                    last.payFen?.let {NativeText("¥${moneyFen(it)}",style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.Medium)}
                }
            }}
            Hint("下拉刷新余额")
    }
}

@Composable
fun RechargeMenuScreen(padding:PaddingValues,open:(Boolean)->Unit) = Page(padding,spacing=16.dp) {
    Group {
        NativeText("前往学校官方微信服务",style=MaterialTheme.typography.titleMedium)
        NativeText("进入“e广工商大办事大厅”后，选择校园卡或电费充值；充值电费时请核对宿舍和金额。")
        Hint("校日常只负责打开学校入口。付款和到账以学校官方结果为准；返回后可刷新余额。")
        ActionButton("打开学校微信入口"){open(false)}
        TextButton({open(true)}){NativeText("使用学校官方中转页")}
        Hint("若入口失效，可在微信搜索“e广工商大办事大厅”，或使用学校官方小程序码。")
    }
}

@Composable
private fun MetricValue(value:String,unit:String) {
    Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        BasicText(value,Modifier.weight(1f,fill=false),style=TextStyle(color=MaterialTheme.colorScheme.onSurface,fontSize=34.sp,lineHeight=40.sp,fontWeight=FontWeight.SemiBold,platformStyle=PlatformTextStyle(includeFontPadding=false),lineHeightStyle=LineHeightStyle(LineHeightStyle.Alignment.Center,LineHeightStyle.Trim.None)),maxLines=1,autoSize=TextAutoSize.StepBased(minFontSize=23.sp,maxFontSize=34.sp))
        NativeText(unit,Modifier.padding(bottom=5.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ServiceFeature(modifier:Modifier,title:String,detail:String,status:String,icon:ImageVector,onClick:()->Unit) {
    Surface(modifier.clickable(onClick=onClick),shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Icon(icon,null,tint=MaterialTheme.colorScheme.primary,modifier=Modifier.size(24.dp))
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)){NativeText(title,style=MaterialTheme.typography.titleMedium);Hint(detail)}
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {NativeText(status,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant);Icon(CampusSymbols.ArrowUpRight,null,Modifier.size(12.dp),tint=MaterialTheme.colorScheme.primary)}
        }
    }
}

fun waterLabel(s:CampusUiState):String = if(s.waterSession?.waitingForRelease==true)"等待水控释放" else if(s.waterSession?.stateReviewRequired==true)"本次待核对" else when(s.waterSession?.stage) {
    null -> if(s.water.configured || s.water.bleRoomBound) "已就绪" else "先选择宿舍与水控"
    ShowerStage.ACTIVE -> "已授权 · 可用水"
    ShowerStage.SETTLED -> if(s.waterSession.manuallyClosed) "已手动结束" else "结算完成"
    ShowerStage.SETTLEMENT_PENDING -> "结算待核对"
    else -> "操作结果待核对"
}

@Composable
fun WaterScreen(
    s:CampusUiState,
    padding:PaddingValues,
    navigate:(String)->Unit,
    inspect:()->Unit={},
    review:()->Unit={},
    operate:(Boolean)->Unit,
    manualSettle:()->Unit={},
    dismissBle:()->Unit={},
    cloudRefresh:(()->Unit)?=null,
    cloudOperate:((Boolean)->Unit)?=null,
    cloudForceClose:(()->Unit)?=null,
    cloudConfirmStopped:(()->Unit)?=null,
    cloudScan:(()->Unit)?=null,
    cloudPickPhoto:(()->Unit)?=null,
    cloudBind:((String)->Unit)?=null,
    cloudSync:(()->Unit)?=null,
    cloudClear:(()->Unit)?=null
) {
    if(s.water.isCloudWater) {
        CloudWaterScreenContent(
            s=s,
            padding=padding,
            navigate=navigate,
            onRefresh={ cloudRefresh?.invoke() },
            onOperate={ close -> cloudOperate?.invoke(close) },
            onForceClose={ cloudForceClose?.invoke() },
            onConfirmStopped={ cloudConfirmStopped?.invoke() },
            onScan={ cloudScan?.invoke() },
            onPickPhoto={ cloudPickPhoto?.invoke() },
            onBind={ code -> cloudBind?.invoke(code) },
            onSync={ cloudSync?.invoke() },
            onClear={ cloudClear?.invoke() }
        )
        return
    }
    val stage=s.waterSession?.stage
    val finish=stage in setOf(ShowerStage.ACTIVE,ShowerStage.AUTHORIZATION_WRITE_PENDING) && s.waterSession?.stateReviewRequired!=true && s.waterSession?.waitingForRelease!=true
    val start=stage==null || stage==ShowerStage.SETTLED
    val manuallyClosed=stage==ShowerStage.SETTLED && s.waterSession?.manuallyClosed==true
    val hasSavedConsumption=stage==ShowerStage.SETTLEMENT_PENDING && !s.waterSession?.consumption.isNullOrBlank()
    val canManualSettle=!start && (hasSavedConsumption || stage in setOf(ShowerStage.ACTIVE,ShowerStage.AUTHORIZATION_WRITE_PENDING,ShowerStage.CLOSE_WRITE_PENDING))
    var expanded by rememberSaveable {mutableStateOf(false)}
    var confirmManualSettle by rememberSaveable {mutableStateOf(false)}
    var confirmDismiss by rememberSaveable {mutableStateOf(false)}
    LaunchedEffect(start, finish) {
        if(start) {
            confirmManualSettle=false
            confirmDismiss=false
        } else if(finish) {
            confirmDismiss=false
        }
    }
    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
        Page(modifier=Modifier.weight(1f),spacing=24.dp) {
            Row {NativeText("宿舍热水",Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant);NativeText(s.water.room.ifBlank {s.campus.dorm},style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            Column(verticalArrangement=Arrangement.spacedBy(13.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                    if("water" in s.busy)CircularProgressIndicator(Modifier.size(17.dp),strokeWidth=2.dp)
                    else Box(Modifier.size(7.dp).background(MaterialTheme.colorScheme.primary,RoundedCornerShape(50)))
                    NativeText(if("water" in s.busy)"正在连接水控…" else waterLabel(s),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                }
                NativeText(when{s.waterSession?.stateReviewRequired==true->"上一笔费用待核对。确认机身已停水后，可检查并开始下一次洗澡。";finish->"水控已确认授权。结束后请确认现场停水。";manuallyClosed->"已手动结束本次记录，请以校园卡账单为准";stage==ShowerStage.SETTLED->"服务器已确认结算";start->"靠近水控并打开蓝牙，即可开始本次用水。";else->"上一笔记录已保留。下一次使用会重新检查水控并向学校申请授权。"},style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Group {Row(verticalAlignment=Alignment.CenterVertically) {
                NativeText("本次费用",Modifier.weight(1f),color=MaterialTheme.colorScheme.onSurfaceVariant)
                NativeText(if(manuallyClosed) "以校园卡账单为准" else if(stage==ShowerStage.SETTLED) s.waterSession?.payFen?.let {"¥${moneyFen(it)}"} ?: "金额未返回" else "结算后显示",style=if(stage==ShowerStage.SETTLED && !manuallyClosed)MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium)
            }}
            s.waterSession?.takeIf {it.endedAt!=null}?.let {last->Group {
                NativeText("最近一次用水",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){NativeText(if(last.manuallyClosed) "已手动结束" else "已结算",style=MaterialTheme.typography.bodyMedium);Hint(time(last.endedAt!!))}
                    last.payFen?.let {NativeText("¥${moneyFen(it)}",style=MaterialTheme.typography.bodyMedium)}
                }
            }}
            if(!s.water.configured && !s.water.bleRoomBound) {
                TextButton({navigate("dorm")}) {NativeText("设置校园账号与宿舍（支持蓝牙或云端扫码水表）")}
            } else Group {
                Row(Modifier.fillMaxWidth().heightIn(min=26.dp).clickable {expanded=!expanded},verticalAlignment=Alignment.CenterVertically) {NativeText("连接检查与设备信息",Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.primary);Icon(if(expanded)Icons.Default.ExpandMore else CampusSymbols.ChevronForward,null,Modifier.size(16.dp),tint=MaterialTheme.colorScheme.onSurface)}
                if(expanded) {
                    if(finish) {
                        OutlinedButton(review,enabled=!s.storageIssue && !s.transactionBusy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {NativeText("只读检查本次水控状态")}
                        Hint("仅查询当前会话的设备，不开水、不关水、不结算。")
                    }
                    val canInspect=!s.storageIssue && !s.transactionBusy && !s.unresolvedWater
                    OutlinedButton(inspect,enabled=canInspect,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                        NativeText(if("verify" in s.busy)"正在核对…" else "扫描并核对本宿舍水控",
                            color=if(canInspect)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    s.waterInspection?.let{Hint(it)}
                    Hint("只读取设备编号，不会出水。")
                    Hint("水控编号 ${s.water.machineId}")
                    Hint(if(s.water.address!=null)"已保存核对结果；开始洗澡时会再次连接。" else "已保存宿舍配置，连接时仍需核对设备编号。")
                    TextButton({navigate("dorm")},enabled=!s.unresolvedWater) { NativeText("改用云端扫码水表") }
                }
            }
            if(!start) {
                if(canManualSettle) {
                    OutlinedButton({ if(hasSavedConsumption) manualSettle() else confirmManualSettle=true },enabled=!s.storageIssue && !s.transactionBusy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                        NativeText(if(hasSavedConsumption)"重试提交结算" else "水表已自关？手动结算本次用水")
                    }
                }
                OutlinedButton({operate(false)},enabled=!s.storageIssue && !s.transactionBusy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {NativeText("已按机身键停水？开始下一次洗澡")}
                if(!finish) {
                    TextButton({confirmDismiss=true},enabled=!s.storageIssue && !s.transactionBusy,modifier=Modifier.fillMaxWidth()) {NativeText("确认已停水，手动结束本次记录")}
                }
                Hint("先检查水控是否可用，再向学校申请本次授权。上一笔费用记录会保留，到账以学校为准。")
            }
            if(s.pendingWaterHistory>0)Hint("已保留 ${s.pendingWaterHistory} 笔费用待核对记录，可到学校官方热水消费明细核对。")
        }
        Column(Modifier.widthIn(max=560.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(horizontal=20.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            s.waterError?.let { Hint(it, error=true) }
            val bleReady = s.water.configured || s.water.bleRoomBound
            ActionButton(if(!bleReady)"配置宿舍与水控" else if(finish)"结束并结算" else if(start)"开始洗澡" else "开始下一次洗澡",enabled=!s.storageIssue && !s.transactionBusy,busy="water" in s.busy,aligned=true) {if(!bleReady)navigate("dorm") else operate(finish)}
            Hint(if(finish)"结算完成前，请留在水控附近。" else "授权后，按水控上的出水键。")
        }
    }
    if(confirmManualSettle) AlertDialog(onDismissRequest={confirmManualSettle=false},title={NativeText("手动结算本次用水？")},text={NativeText("将连接本宿舍水控读取当前状态并向学校提交结算；如果水控仍显示「使用中」，将不会误操作。")},confirmButton={TextButton({confirmManualSettle=false;manualSettle()},enabled=!s.storageIssue && !s.transactionBusy){NativeText("确认结算")}},dismissButton={TextButton({confirmManualSettle=false}){NativeText("取消")}})
    if(confirmDismiss) AlertDialog(onDismissRequest={confirmDismiss=false},title={NativeText("手动结束本次记录？")},text={NativeText(if(hasSavedConsumption) "本机已保存本次用水数据，建议优先点「重试提交结算」完成正式结算。如确认要手动结束，旧记录会归档保留，实际扣费以校园卡账单为准。" else "旧记录会安全归档保留在历史中，仅解除待核对拦截，实际扣费以校园卡账单为准。")},confirmButton={TextButton({confirmDismiss=false;dismissBle()},enabled=!s.storageIssue && !s.transactionBusy){NativeText("确认结束")}},dismissButton={TextButton({confirmDismiss=false}){NativeText("取消")}})
}

@Composable
private fun CloudWaterScreenContent(
    s: CampusUiState,
    padding: PaddingValues,
    navigate: (String) -> Unit,
    onRefresh: () -> Unit,
    onOperate: (Boolean) -> Unit,
    onForceClose: () -> Unit,
    onConfirmStopped: () -> Unit,
    onScan: () -> Unit,
    onPickPhoto: () -> Unit,
    onBind: (String) -> Unit,
    onSync: () -> Unit,
    onClear: () -> Unit
) {
    val cw = s.cloudWater
    val busy = "cloudWater" in s.busy
    val pending = s.cloudWater.statusUnconfirmed
    val isUsing = !pending && cw.status?.isUsing == true
    val billing = cw.billing
    val billingProblem = when (billing) {
        is CloudWaterBilling.WeChatAutoDebit -> !billing.ready
        is CloudWaterBilling.CampusBalance -> !billing.sufficient
        null -> false
    }
    val hasProblem = pending || billingProblem || cw.status == CloudWaterStatus.OFFLINE || cw.status == CloudWaterStatus.DEVICE_BUSY || cw.error != null
    val tokens = LocalCampusTokens.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var manualCode by rememberSaveable { mutableStateOf("") }
    var confirmForceClose by rememberSaveable { mutableStateOf(false) }
    var confirmStopped by rememberSaveable { mutableStateOf(false) }
    val actionBlocked = busy || s.storageIssue || s.transactionBusy
    val rebindBlocked = actionBlocked || pending || isUsing
    LaunchedEffect(pending) {
        if (!pending) {
            confirmForceClose = false
            confirmStopped = false
        }
    }

    val headline = when {
        busy -> cw.progress ?: "正在联系水表…"
        pending -> "用水状态待核对"
        isUsing -> "正在洗澡"
        cw.status == CloudWaterStatus.OFFLINE -> "水表离线"
        cw.status == CloudWaterStatus.DEVICE_BUSY -> "水表有人在用"
        else -> "准备洗澡"
    }
    val subtitle = when {
        busy -> "正在与学校水控通信，稍等一下。"
        pending -> "请刷新水表状态，并核对现场是否仍在出水。"
        isUsing -> "水表已出水。洗完点「结束用水」，费用会自动结算。"
        cw.status == CloudWaterStatus.OFFLINE -> "水表目前离线，点下面刷新看看，或检查宿舍水表供电。"
        cw.status == CloudWaterStatus.DEVICE_BUSY -> "水表正有人在用，等它空了再刷新试试。"
        billing is CloudWaterBilling.WeChatAutoDebit && !billing.signed -> "需先在微信「e广工商大」热水页完成一次代扣签约，签完回来点刷新即可。"
        billing is CloudWaterBilling.WeChatAutoDebit && billing.unpaidOrderCount > 0 -> "有 ${billing.unpaidOrderCount} 笔代扣未缴账单，请先在微信「e广工商大」补缴后再开水。"
        billing is CloudWaterBilling.CampusBalance && !billing.sufficient -> "校园卡余额不足预冻结金额，先充值再开水。"
        else -> "无需打开蓝牙，点下方「开始洗澡」即可出水。"
    }
    val roomLabel = s.water.cloudDeviceName.ifBlank { s.campus.dorm.ifBlank { "扫码水表" } }

    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
        Page(modifier = Modifier.weight(1f), spacing = 24.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NativeText("宿舍热水", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                NativeText(roomLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    if (busy) CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp)
                    else Box(
                        Modifier.size(8.dp).background(
                            if (hasProblem) tokens.notice else MaterialTheme.colorScheme.primary,
                            RoundedCornerShape(50)
                        )
                    )
                    NativeText(headline, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                NativeText(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (hasProblem && !busy) tokens.notice else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Group {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NativeText("扣费方式", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val billingBadge = when (billing) {
                        is CloudWaterBilling.WeChatAutoDebit -> when {
                            !billing.signed -> "需先在微信签约"
                            billing.unpaidOrderCount > 0 -> "有待补缴账单"
                            else -> "微信校园代扣"
                        }
                        is CloudWaterBilling.CampusBalance -> "校园卡余额"
                        null -> "等待核对"
                    }
                    NativeText(
                        billingBadge,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (billingProblem) tokens.notice else MaterialTheme.colorScheme.onSurface
                    )
                }
                when (billing) {
                    is CloudWaterBilling.WeChatAutoDebit -> if (billing.ready) {
                        Hint("免充值，停水后自动结算。")
                    }
                    is CloudWaterBilling.CampusBalance -> {
                        val bal = billing.balanceYuan?.let { "当前余额 ¥${money(it)}" } ?: "余额未返回"
                        Hint("$bal · 预冻结 ¥${money(billing.freezeYuan.toString())}", error = !billing.sufficient)
                    }
                    null -> Hint("刷新状态后自动核对扣费方式与水表状态。")
                }
            }

            Group {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 26.dp).clickable { expanded = !expanded },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NativeText("水表状态与设备信息", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    Icon(if (expanded) Icons.Default.ExpandMore else CampusSymbols.ChevronForward, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurface)
                }
                if (expanded) {
                    OutlinedButton(onRefresh, enabled = !actionBlocked && s.campus.configured, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        NativeText(if (busy) "正在刷新…" else "刷新水表状态")
                    }
                    Hint("水表编号 ${s.water.cloudDeviceCode}")
                    if (cw.lastCheckedAt > 0) Hint("上次核对 ${clockSeconds(cw.lastCheckedAt)}")
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onScan, enabled = !rebindBlocked, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                            NativeText("扫码换绑")
                        }
                        OutlinedButton(onPickPhoto, enabled = !rebindBlocked, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                            NativeText("相册选图")
                        }
                    }
                    OutlinedTextField(
                        value = manualCode,
                        onValueChange = { manualCode = it },
                        label = { NativeText("或输入水表编号") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (manualCode.isNotBlank()) {
                        OutlinedButton(
                            onClick = { val trimmed = manualCode.trim(); if (trimmed.isNotBlank()) { onBind(trimmed); manualCode = "" } },
                            enabled = !rebindBlocked,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) {
                            NativeText("查询并绑定")
                        }
                    }
                    TextButton(onSync, enabled = !rebindBlocked, modifier = Modifier.fillMaxWidth()) {
                        NativeText("同步学校已绑定的水表")
                    }
                    TextButton(onClear, enabled = !rebindBlocked, modifier = Modifier.fillMaxWidth()) {
                        NativeText("切换热水类型")
                    }
                    if (pending) {
                        HorizontalDivider()
                        OutlinedButton({ confirmForceClose = true }, enabled = !actionBlocked && s.campus.configured, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            NativeText("手动停水并结算")
                        }
                        TextButton({ confirmStopped = true }, enabled = !actionBlocked, modifier = Modifier.fillMaxWidth()) {
                            NativeText("水表已关？手动结束本次记录")
                        }
                    }
                }
            }
        }

        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            cw.error?.let { Hint(it, error = true) }
            ActionButton(
                text = when {
                    !s.campus.configured -> "先登录学校账号"
                    pending -> "核对水表状态"
                    isUsing -> "结束用水"
                    else -> "开始洗澡"
                },
                enabled = !s.storageIssue && !s.transactionBusy && (pending || !billingProblem || isUsing || !s.campus.configured),
                busy = busy,
                aligned = true
            ) {
                if (!s.campus.configured) navigate("login")
                else if (pending) onRefresh()
                else onOperate(isUsing)
            }
            if (pending && cw.needsCampusLogin && s.campus.configured) {
                TextButton(onClick = { navigate("login") }, enabled = !s.transactionBusy) {
                    NativeText("重新登录学校账号")
                }
            }
            if (!pending && !isUsing && s.campus.configured) {
                TextButton(onClick = { onOperate(true) }, enabled = !s.storageIssue && !s.transactionBusy) {
                    NativeText("水表已在出水？尝试停水", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (!pending) Hint(if (isUsing) "结束确认前，请稍等状态刷新。" else "无需开蓝牙，点按即可远程出水。")
        }
    }
    if (confirmForceClose) {
        AlertDialog(
            onDismissRequest = { confirmForceClose = false },
            title = { NativeText("手动停水并结算？") },
            text = { NativeText("将向云端水表发送停水并结算指令，请确认当前是你本人或宿舍内正在使用的水表。") },
            confirmButton = {
                TextButton(
                    enabled = !s.storageIssue && !s.transactionBusy && s.campus.configured,
                    onClick = {
                        confirmForceClose = false
                        onForceClose()
                    }
                ) { NativeText("确认结算") }
            },
            dismissButton = { TextButton(onClick = { confirmForceClose = false }) { NativeText("取消") } }
        )
    }
    if (confirmStopped) {
        AlertDialog(
            onDismissRequest = { confirmStopped = false },
            title = { NativeText("手动结束本次记录？") },
            text = { NativeText("将清除本次待核对状态并回到「准备洗澡」，实际扣费以官方缴费记录为准。") },
            confirmButton = {
                TextButton(
                    enabled = !s.storageIssue && !s.transactionBusy,
                    onClick = {
                        confirmStopped = false
                        onConfirmStopped()
                    }
                ) { NativeText("确认结束") }
            },
            dismissButton = { TextButton(onClick = { confirmStopped = false }) { NativeText("取消") } }
        )
    }
}

@Composable
private fun FormLabel(text:String) {Box(Modifier.fillMaxWidth().height(40.dp).padding(horizontal=20.dp),contentAlignment=Alignment.CenterStart){NativeText(text,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}}

@Composable
private fun FormRow(title:String,value:String?=null,action:(()->Unit)?=null,blue:Boolean=false,enabled:Boolean=true) {
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).then(if(action!=null)Modifier.clickable(enabled=enabled,onClick=action)else Modifier).padding(horizontal=20.dp,vertical=14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        NativeText(title,Modifier.weight(1f),style=MaterialTheme.typography.bodyLarge,color=if(!enabled)MaterialTheme.colorScheme.onSurfaceVariant else if(blue)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        if(value!=null)NativeText(value,style=MaterialTheme.typography.bodyLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(action!=null && !blue)Icon(CampusSymbols.ChevronForward,null,Modifier.size(12.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DebtShowerUnlockDialog(open:Boolean,code:String,onCodeChange:(String)->Unit,onDismiss:()->Unit,onConfirm:()->Unit) {
    if(!open)return
    AlertDialog(
        onDismissRequest=onDismiss,
        title={NativeText("输入口令")},
        text={
            OutlinedTextField(
                value=code,
                onValueChange=onCodeChange,
                singleLine=true,
                label={NativeText("口令")},
                keyboardOptions=KeyboardOptions(capitalization=KeyboardCapitalization.Characters,autoCorrectEnabled=false,keyboardType=KeyboardType.Ascii)
            )
        },
        confirmButton={TextButton(onClick=onConfirm) {NativeText("确定")}},
        dismissButton={TextButton(onClick=onDismiss) {NativeText("取消")}}
    )
}

@Composable
private fun DebtShowerSectionCard(allowsDebt:Boolean,turnOffUnstored:Boolean,onSetAllowsDebt:(Boolean)->Unit,rounded:Boolean) {
    val noticeColor=LocalCampusTokens.current.notice
    if(rounded) {
        Spacer(Modifier.height(17.dp))
        Surface(shape=RoundedCornerShape(26.dp),color=MaterialTheme.colorScheme.surface) {
            Row(Modifier.fillMaxWidth().heightIn(min=52.dp).padding(horizontal=20.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                NativeText("允许欠费洗澡",Modifier.weight(1f),style=MaterialTheme.typography.bodyLarge)
                Switch(allowsDebt,onSetAllowsDebt)
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            if(turnOffUnstored) {
                NativeText("已关闭，但未能保存；重新打开 App 后可能恢复开启，请重试",style=MaterialTheme.typography.bodySmall,color=noticeColor)
                TextButton(onClick={onSetAllowsDebt(false)},contentPadding=PaddingValues(0.dp)) {NativeText("重试")}
            } else {
                Hint("校园卡余额为负时仍可开始洗澡；欠费需后续充值补足；仅对本机有效")
            }
        }
    } else {
        Group {
            Row(verticalAlignment=Alignment.CenterVertically) {
                NativeText("允许欠费洗澡",Modifier.weight(1f))
                Switch(allowsDebt,onSetAllowsDebt)
            }
            if(turnOffUnstored) {
                NativeText("已关闭，但未能保存；重新打开 App 后可能恢复开启，请重试",style=MaterialTheme.typography.bodySmall,color=noticeColor)
                TextButton(onClick={onSetAllowsDebt(false)},contentPadding=PaddingValues(0.dp)) {NativeText("重试")}
            } else {
                Hint("校园卡余额为负时仍可开始洗澡；欠费需后续充值补足；仅对本机有效")
            }
        }
    }
}

@Composable
fun DevicesScreen(s:CampusUiState,padding:PaddingValues,navigate:(String)->Unit,remindersEnabled:Boolean=false,hasUpdate:Boolean=false,onUnlockDebtShower:(String)->Boolean={false},themeStore:ThemeStore?=null,onNotice:(String)->Unit={},onSetAllowsDebtShower:(Boolean)->Unit={}) {
    val visit=remember { DebtShowerVisit() }
    val haptic=LocalHapticFeedback.current
    var rowShown by remember { mutableStateOf(s.allowsDebtShower || s.debtShowerTurnOffUnstored) }
    var asking by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { visit.appeared(s.allowsDebtShower,s.debtShowerTurnOffUnstored); rowShown=visit.shows(s.debtShowerTurnOffUnstored) }
    LaunchedEffect(s.allowsDebtShower,s.debtShowerTurnOffUnstored) { visit.changed(s.allowsDebtShower); rowShown=visit.shows(s.debtShowerTurnOffUnstored) }
    Page(padding,spacing=0.dp,top=20.dp) {
        themeStore?.let { ThemeSelectorCard(s, it, onNotice) }
        Spacer(Modifier.height(17.dp));FormLabel("账号与设备")
        Surface(shape=RoundedCornerShape(26.dp),color=MaterialTheme.colorScheme.surface){Column {
            val autoStatus=s.schoolAccount?.autoLogin(System.currentTimeMillis())
            val autoRefused=autoStatus==SchoolAccount.AutoLogin.PAUSED_REFUSED
            val campusValue=when {
                !s.campus.configured -> "去登录"
                autoRefused -> "需重新登录"
                s.campus.dorm.isNotBlank() -> s.campus.dorm
                else -> s.schoolAccount?.masked ?: "已登录"
            }
            FormRow("校园账号与宿舍",campusValue,{navigate(if(s.campus.configured && !autoRefused)"dorm" else "login")})
            HorizontalDivider(Modifier.padding(horizontal=20.dp));FormRow("常用洗衣机",if(s.account!=null)"${s.washers.size} 台" else "去设置",{navigate(if(s.account==null)"laundryLogin" else "washerSetup")})
            HorizontalDivider(Modifier.padding(horizontal=20.dp));FormRow("设置向导",action={navigate("setup")})
        }}
        Spacer(Modifier.height(17.dp));FormLabel("日常使用")
        Surface(shape=RoundedCornerShape(26.dp),color=MaterialTheme.colorScheme.surface){Column {
            FormRow("洗衣提醒",if(remindersEnabled)"已开启" else "已关闭",{navigate("reminders")})
            HorizontalDivider(Modifier.padding(horizontal=20.dp));FormRow("版本与更新",if(hasUpdate)"有新版本" else "",{navigate("updates")})
            HorizontalDivider(Modifier.padding(horizontal=20.dp));FormRow("快捷使用",action={navigate("usage")})
        }}
        Spacer(Modifier.height(17.dp));FormLabel("帮助")
        Surface(shape=RoundedCornerShape(26.dp),color=MaterialTheme.colorScheme.surface){FormRow("高级设置与故障排查",action={navigate("advanced")})}
        if(rowShown) DebtShowerSectionCard(s.allowsDebtShower,s.debtShowerTurnOffUnstored,onSetAllowsDebtShower,rounded=true)
        Spacer(Modifier.height(24.dp))
        val tapSource=remember { MutableInteractionSource() }
        Box(Modifier.fillMaxWidth().clickable(interactionSource=tapSource,indication=null) {
            if(visit.tapVersion(SystemClock.elapsedRealtime(),on=s.allowsDebtShower)) { code=""; asking=true }
        }.padding(vertical=6.dp),contentAlignment=Alignment.Center) {
            Hint("校日常 ${com.beamjason.xiaorichang.BuildConfig.VERSION_NAME} (${com.beamjason.xiaorichang.BuildConfig.VERSION_CODE})")
        }
    }
    DebtShowerUnlockDialog(
        open=asking,
        code=code,
        onCodeChange={code=it},
        onDismiss={code=""; visit.dismiss(); asking=false},
        onConfirm={
            val unlocked=onUnlockDebtShower(code)
            code=""
            visit.confirmed(unlocked)
            asking=visit.asking
            rowShown=visit.shows(s.debtShowerTurnOffUnstored)
            if(unlocked)haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    )
}

@Composable
fun ReminderSettingsScreen(padding:PaddingValues,enabled:Boolean,onChange:(Boolean)->Unit,test:()->Unit) = Page(padding) {
    Group {
        Row(verticalAlignment=Alignment.CenterVertically){NativeText("洗衣结束提醒",Modifier.weight(1f));Switch(enabled,onChange)}
        Hint("付款后返回校日常更新订单，按剩余时间安排预计结束提醒。实际完成以机器和订单为准。")
        TextButton(test,enabled=enabled){NativeText("测试提醒（10 秒）")}
    }
}

@Composable
fun UpdateSettingsScreen(padding:PaddingValues,s:UpdateState,onChange:(Boolean)->Unit,check:()->Unit,open:()->Unit,download:()->Unit={},allowsDebtShower:Boolean=false,debtTurnOffUnstored:Boolean=false,onUnlockDebtShower:(String)->Boolean={false},onSetAllowsDebtShower:(Boolean)->Unit={},onDownload:()->Unit={},onInstall:()->Unit={}) {
    val visit=remember { DebtShowerVisit() }
    val haptic=LocalHapticFeedback.current
    var rowShown by remember { mutableStateOf(allowsDebtShower || debtTurnOffUnstored) }
    var asking by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { visit.appeared(allowsDebtShower,debtTurnOffUnstored); rowShown=visit.shows(debtTurnOffUnstored) }
    LaunchedEffect(allowsDebtShower,debtTurnOffUnstored) { visit.changed(allowsDebtShower); rowShown=visit.shows(debtTurnOffUnstored) }
    Page(padding) {
        val tapSource=remember { MutableInteractionSource() }
        Group(Modifier.clickable(interactionSource=tapSource,indication=null) {
            if(visit.tapVersion(SystemClock.elapsedRealtime(),on=allowsDebtShower)) { code=""; asking=true }
        }) {NativeText("当前版本");Hint("${com.beamjason.xiaorichang.BuildConfig.VERSION_NAME} (${com.beamjason.xiaorichang.BuildConfig.VERSION_CODE})")}
        if(rowShown) DebtShowerSectionCard(allowsDebtShower,debtTurnOffUnstored,onSetAllowsDebtShower,rounded=false)
        Group {
            Row(verticalAlignment=Alignment.CenterVertically){NativeText("版本更新提醒",Modifier.weight(1f));Switch(s.enabled,onChange)}
            TextButton(check,enabled=!s.checking && !s.downloading){NativeText(if(s.checking)"正在检查…" else "检查更新")}
            if(s.message!="仅检查 GitHub 正式版，不会自动安装。")Hint(s.message)
            // 自托管更新：可直接下载安装的应用内升级。
            when {
                s.downloading -> { LinearProgressIndicator(progress={s.progress/100f},modifier=Modifier.fillMaxWidth()); Hint("正在下载安装包… ${s.progress}%") }
                s.readyToInstall -> { ActionButton("安装新版本",onClick=onInstall); Hint("安装包已下载并完成完整性与签名校验。") }
                s.packageUrl!=null -> ActionButton("下载并安装",onClick=onDownload)
            }
            s.downloadError?.let{Hint(it,true); if(s.packageUrl!=null && !s.downloading) TextButton(onDownload){NativeText("重试下载")}}
            if(s.url!=null && s.packageUrl==null)TextButton(open){NativeText("查看更新说明与安装包")}
            if(s.failed)TextButton(download){NativeText("直接打开下载页")}
            Hint("联网检查正式版与自托管更新通道；自托管版本可直接在应用内下载安装，GitHub 版本仅提供说明。")
        }
    }
    DebtShowerUnlockDialog(
        open=asking,
        code=code,
        onCodeChange={code=it},
        onDismiss={code=""; visit.dismiss(); asking=false},
        onConfirm={
            val unlocked=onUnlockDebtShower(code)
            code=""
            visit.confirmed(unlocked)
            asking=visit.asking
            rowShown=visit.shows(debtTurnOffUnstored)
            if(unlocked)haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    )
}

@Composable
fun AdvancedSettingsScreen(s:CampusUiState,padding:PaddingValues,navigate:(String)->Unit,glassEnabled:Boolean,onGlassChange:(Boolean)->Unit,exportDiagnostics:()->Unit,review:()->Unit,exportPassive:()->Unit,exportWaterConfig:()->Unit={}) = Page(padding) {
    Group {
        NativeText("热水核对",style=MaterialTheme.typography.titleMedium)
        FormRow("只读检查本次水控状态",action=review,blue=true,enabled=!s.storageIssue && !s.transactionBusy && s.waterSession?.stage in setOf(ShowerStage.ACTIVE,ShowerStage.AUTHORIZATION_WRITE_PENDING))
        FormRow("导出热水诊断",action=exportDiagnostics,blue=true)
        Hint("仅含版本、时间、操作阶段及设备回复类型，不含账号、密钥或设备编号。")
        if(com.beamjason.xiaorichang.BuildConfig.WATER_PASSIVE_DIAGNOSTICS){FormRow("导出机身关水原始记录",action=exportPassive,blue=true);Hint("原始记录可能含设备标识，仅供本人现场诊断。")}
    }
    Group {
        NativeText("手动配置",style=MaterialTheme.typography.titleMedium)
        FormRow("重新登录学校账号",action={navigate("login")},blue=true)
        FormRow("导入内测热水配置",action={navigate("import")},blue=true)
        FormRow("导出个人热水配置备份",action=exportWaterConfig,blue=true,enabled=!s.storageIssue && !s.transactionBusy && s.water.configured && s.water.access==null)
        Hint("仅导出本人热水身份与宿舍水控绑定（不含平台密钥），请仅保存在本机私密目录切勿分享；重装后可在上方导入恢复。")
        FormRow("宿舍电表",action={navigate("powerSetup")},blue=true)
        Hint("通常使用账号与设备设置即可。有未确认交易时，请先核对官方记录，保留本机数据。")
    }
    Group {Row(verticalAlignment=Alignment.CenterVertically){NativeText("液态玻璃",Modifier.weight(1f));Switch(glassEnabled,onGlassChange)};Hint("省电或低内存设备会自动简化显示效果。")}
}

@Composable
fun SetupScreen(s:CampusUiState,padding:PaddingValues,navigate:(String)->Unit) = Page(padding,spacing=24.dp) {
    Column(verticalArrangement=Arrangement.spacedBy(11.dp)) {
        NativeText("已完成 ${s.setupCount} / 2",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        NativeText(if(s.setupCount==2)"都准备好了" else "完成首次设置",fontSize=26.sp,lineHeight=34.sp,fontWeight=FontWeight.Bold)
        NativeText(if(!s.campus.configured)"先登录学校账号，再选择宿舍。洗衣机可以稍后添加。" else if(!s.water.anyWaterConfigured)"学校账号已登录，接着配置你的宿舍水控。" else "宿舍水控已保存，可以开始使用；洗衣机按需添加。",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        LinearProgressIndicator(progress={s.setupCount/2f},modifier=Modifier.fillMaxWidth(),trackColor=MaterialTheme.colorScheme.primary.copy(alpha=.12f))
    }
    Group(padding=PaddingValues(horizontal=16.dp),spacing=0.dp) {
        NavRow("学校账号",if(s.campus.configured)"已登录，可查询校园卡余额" else "登录后自动同步校园卡余额",Icons.Outlined.AccountCircle,s.campus.configured){navigate("login")}
        HorizontalDivider(Modifier.padding(start=40.dp))
        NavRow(
            "选择宿舍与水控",
            if(s.water.isCloudWater) "云端水表 · ${s.water.cloudDeviceName.ifBlank { s.water.cloudDeviceCode }}" else s.water.room.ifBlank {"支持蓝牙水控或云端扫码水表"},
            Icons.Outlined.Apartment,
            s.water.anyWaterConfigured
        ){navigate("dorm")}
        HorizontalDivider(Modifier.padding(start=40.dp))
        NavRow("洗衣机（可选）",if(s.washers.isEmpty())"可以跳过，需要时再登录 U净并扫码添加" else "已保存 ${s.washers.size} 台机器",CampusSymbols.Washer,s.account!=null && s.washers.isNotEmpty()){navigate(if(s.account==null)"laundryLogin" else "washerSetup")}
    }
    ActionButton(if(s.setupCount==2) {if(s.washers.isEmpty())"完成设置，暂不绑定洗衣机" else "完成设置"} else if(!s.campus.configured)"登录并连接校园卡" else "继续选择宿舍") {
        navigate(if(s.setupCount==2)"" else if(!s.campus.configured)"login" else "dorm")
    }
    Surface(onClick={navigate("powerSetup")},shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.surface){
        Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){NativeText("宿舍电费",style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.Medium);Hint(if(s.campus.buildingId.isNotBlank())"电表已绑定，可更换" else "可选，完成后也能设置")}
            Icon(CampusSymbols.ChevronForward,null,Modifier.size(12.dp),tint=MaterialTheme.colorScheme.onSurface)
        }
    }
    Hint("这里只读取和保存配置，不会出水、下单或付款。")
}

data class DormActions(val reload:()->Unit={},val choose:(Option,Int)->Unit={_,_->},val select:(DormWater)->Unit={},val verify:(com.beamjason.xiaorichang.ble.BleCandidate)->Unit={},val save:()->Unit={},val provision:()->Unit={})

data class CloudWaterSetupActions(
    val onScan: () -> Unit = {},
    val onPickPhoto: () -> Unit = {},
    val onBind: (String) -> Unit = {},
    val onSync: () -> Unit = {},
    val onClear: () -> Unit = {}
)

@Composable
fun DormScreen(
    s:CampusUiState,
    padding:PaddingValues,
    vm:CampusViewModel,
    requestScan:()->Unit,
    import:()->Unit,
    navigate:(String)->Unit,
    onSaved:()->Unit={},
    cloudWaterActions:CloudWaterSetupActions?=null
) {
    DormSetupContent(
        s,
        padding,
        DormActions(vm::loadDorm,vm::chooseDorm,vm::selectMachine,vm::verifyWater,{vm.saveDorm(onSaved)},vm::resume),
        requestScan,
        import,
        navigate,
        powerChoice=vm::choosePowerApartment,
        powerRetry={vm.matchPowerAutomatically(true)},
        cloudWaterActions=cloudWaterActions
    )
}

@Composable
fun DormSetupContent(
    s:CampusUiState,
    padding:PaddingValues,
    actions:DormActions,
    requestScan:()->Unit={},
    import:()->Unit={},
    navigate:(String)->Unit={},
    powerChoice:(CampusPowerCandidate)->Unit={},
    powerRetry:()->Unit={},
    cloudWaterActions:CloudWaterSetupActions?=null
) = Page(padding) {
    var expandedLevel by rememberSaveable { mutableIntStateOf(-1) }
    var showManualDorm by rememberSaveable {mutableStateOf(false)}
    var showOtherRadios by rememberSaveable { mutableStateOf(false) }
    var waterMode by rememberSaveable(s.water.isCloudWater, s.water.configured, s.water.bleRoomBound) {
        mutableStateOf(
            when {
                cloudWaterActions == null -> "ble"
                s.water.isCloudWater -> "cloud"
                s.water.configured || s.water.bleRoomBound -> "ble"
                else -> null
            }
        )
    }
    var cloudManualCode by rememberSaveable { mutableStateOf("") }
    Group {
        val acc=s.schoolAccount
        val autoLabel=acc?.autoLogin(System.currentTimeMillis())?.statusLabel ?: "未开启"
        val detail=if(acc!=null) "${acc.masked} · 自动续期：$autoLabel" else "使用学号密码登录以支持自动续期"
        NavRow("学校账号与自动续期",detail,Icons.Outlined.AccountCircle,done=s.campus.configured){navigate("login")}
    }
    if(s.campus.portalDormAddress.isNotBlank()) Group {
        NativeText("学校登记宿舍",style=MaterialTheme.typography.titleMedium)
        Hint(s.campus.portalDormAddress)
        if(waterMode=="ble" && s.dormSetup.autoMatched)Hint("已匹配热水宿舍，请核对后保存。")
    }
    AutomaticPowerContent(s,powerChoice,powerRetry,onManualSetup={navigate("powerSetup")})
    if(cloudWaterActions!=null && waterMode==null) {
        Group {
            NativeText("选择热水类型",style=MaterialTheme.typography.titleMedium)
            Hint("请按所在宿舍楼使用的热水方式二选一：")
            NavRow(
                "蓝牙水控",
                "匹配宿舍房间并核对机身编号，靠近打开蓝牙出水",
                Icons.Default.Bluetooth,
                s.water.configured || s.water.bleRoomBound
            ) {
                waterMode="ble"
            }
            NavRow(
                "扫码水表",
                "无需蓝牙，扫码或同步已绑水表，支持微信校园代扣",
                CampusSymbols.Drop,
                s.water.isCloudWater
            ) {
                waterMode="cloud"
            }
        }
        return@Page
    }
    if(waterMode=="cloud" && cloudWaterActions!=null) {
        val cloudBusy="cloudWater" in s.busy
        val cloudLocked=s.storageIssue || s.transactionBusy || s.unresolvedWater || s.cloudWater.statusUnconfirmed || s.cloudWater.status?.isUsing==true
        Group {
            Row(verticalAlignment=Alignment.CenterVertically) {
                NativeText("扫码水表",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                PlainAction("切换类型") { if(!cloudLocked) waterMode=null }
            }
            Hint("无需打开蓝牙，联网即可远程开停水。")
            if(!s.campus.configured) {
                ActionButton("先登录学校账号") { navigate("login") }
            } else {
                if(s.water.isCloudWater) {
                    NavRow(
                        s.water.cloudDeviceName.ifBlank { "已绑定水表" },
                        "编号 ${s.water.cloudDeviceCode} · 点此去洗澡",
                        CampusSymbols.Drop,
                        done=true
                    ) { navigate("water") }
                }
                ActionButton(
                    if(cloudBusy) "正在同步…" else "同步学校已绑定的水表",
                    enabled=!cloudBusy && !cloudLocked,
                    busy=cloudBusy,
                    onClick=cloudWaterActions.onSync
                )
                Hint("如果已在微信「e广工商大」绑过水表，点上面直接同步即可。")
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(cloudWaterActions.onScan,enabled=!cloudBusy && !cloudLocked,modifier=Modifier.weight(1f).heightIn(min=48.dp)) {
                        NativeText("扫码绑定")
                    }
                    OutlinedButton(cloudWaterActions.onPickPhoto,enabled=!cloudBusy && !cloudLocked,modifier=Modifier.weight(1f).heightIn(min=48.dp)) {
                        NativeText("相册选图")
                    }
                }
                OutlinedTextField(
                    value=cloudManualCode,
                    onValueChange={ cloudManualCode=it },
                    label={ NativeText("或手动输入水表编号") },
                    singleLine=true,
                    modifier=Modifier.fillMaxWidth()
                )
                if(cloudManualCode.isNotBlank()) {
                    OutlinedButton(
                        onClick={
                            val code=cloudManualCode.trim()
                            if(code.isNotBlank()) {
                                cloudWaterActions.onBind(code)
                                cloudManualCode=""
                            }
                        },
                        enabled=!cloudBusy && !cloudLocked,
                        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)
                    ) {
                        NativeText("查询并绑定")
                    }
                }
                if(s.cloudWater.statusUnconfirmed || s.cloudWater.status?.isUsing==true) {
                    Hint("当前水表正在出水或状态待核对，请先在热水页核对或停水后再更换。",error=true)
                }
                s.cloudWater.progress?.let { Hint(it) }
                s.cloudWater.error?.let { Hint(it,error=true) }
            }
        }
        Hint("若该楼栋走微信校园代扣，首次使用需先在微信「e广工商大」热水页完成一次签约。")
        return@Page
    }
    if(cloudWaterActions!=null) {
        Group {
            Row(verticalAlignment=Alignment.CenterVertically) {
                NativeText("蓝牙水控",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                PlainAction("切换类型") { if(!s.storageIssue && !s.transactionBusy && !s.unresolvedWater && !s.cloudWater.statusUnconfirmed && s.cloudWater.status?.isUsing!=true) waterMode=null }
            }
            Hint("按宿舍楼栋房间选择水控，靠近打开蓝牙核对编号。")
        }
    }
    var search by rememberSaveable { mutableStateOf("") }
    var backupAccess by rememberSaveable {mutableStateOf(false)}
    val d=s.dormSetup; val busy="dorm" in s.busy || "verify" in s.busy || "saveDorm" in s.busy
    if(!d.autoMatched)Hint("登录学校账号后匹配本人宿舍；信息缺失时可手动选择。")
    if(d.serviceEnabled==false)Hint("在线身份和宿舍可配置；开始用水仍在验收，暂未开放。",true)
    if(!s.water.hasPlatform) Group {
        NativeText("自动连接热水",style=MaterialTheme.typography.titleMedium)
        Hint("完成学校登录后直接读取本人宿舍与水控，无需导入配置文件。")
        if(s.campus.configured)ActionButton("重试自动连接",enabled=!busy && !s.unresolvedWater,onClick=actions.reload)
        TextButton({backupAccess=!backupAccess}){NativeText("备用接入方式")}
        if(backupAccess){Hint("仅用于旧版迁移和开发排查，正常使用无需导入文件。");OutlinedButton(import){NativeText("导入热水接入文件")}}
    }
    if(!s.campus.configured) ActionButton("先登录学校账号") { navigate("login") }
    else if(s.water.hasPlatform) {
        OutlinedButton(actions.reload,enabled=!busy && !s.unresolvedWater,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { NativeText(if(d.levels.isEmpty()) "读取我的宿舍信息" else "重新选择宿舍") }
        if(s.unresolvedWater) Hint("请先结束或核对当前热水会话，再更换水控。",true)
        if(d.autoMatched)Group(padding=PaddingValues(horizontal=16.dp),spacing=0.dp) {
            Row(Modifier.fillMaxWidth().heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically){NativeText("已匹配宿舍",Modifier.weight(1f));NativeText(PortalDormAddress.parse(s.campus.portalDormAddress)?.shortRoom ?: s.campus.dorm,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            HorizontalDivider()
            TextButton({showManualDorm=!showManualDorm},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){NativeText(if(showManualDorm)"收起宿舍选择" else "更换宿舍")}
        }
        if(!d.autoMatched || showManualDorm)d.levels.forEachIndexed { level,options ->
            Group {
                val selected=d.path.getOrNull(level)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {Hint(listOf("校区","楼栋","楼层","房间")[level]);if(selected!=null)NativeText(selected.name,fontWeight=FontWeight.Medium)}
                    if(selected!=null)TextButton({expandedLevel=if(expandedLevel==level)-1 else level;search=""},enabled=!busy){NativeText("更改")}
                }
                if(selected==null || expandedLevel==level) {
                    if(options.size>8)OutlinedTextField(search,{search=it},label={NativeText("搜索")},singleLine=true,modifier=Modifier.fillMaxWidth())
                    options.filter {search.isBlank() || it.name.contains(search,true)}.forEach {o->
                        ChoiceRow(o.name,selected==o,enabled=!busy){expandedLevel=-1;search="";actions.choose(o,level)}
                    }
                }
            }
        }
        if(d.path.size==4) Group {
            NativeText("选择自己的水控",style=MaterialTheme.typography.titleMedium)
            if(d.machines.isEmpty()) Hint("未返回设备，请核对宿舍后重新读取。")
            if(d.autoMatched && d.machines.size==1) {
                NativeText(d.machines.single().name,style=MaterialTheme.typography.bodyLarge)
                Hint("水控编号 ${d.machines.single().machineId}")
            } else d.machines.forEach { m -> ChoiceRow("${m.name} · ${m.machineId}",d.selected==m,enabled=!busy) { actions.select(m) } }
        }
        if(d.selected!=null) Group {
            NativeText("蓝牙核对",style=MaterialTheme.typography.titleMedium)
            Hint("靠近水控后自动读取编号，匹配本宿舍设备。")
            ActionButton(if(d.verifiedAddress!=null)"重新查找水控" else "查找本宿舍水控",
                enabled=!busy && !s.unresolvedWater,busy="verify" in s.busy,onClick=requestScan)
            if(d.checkingAddress!=null)Hint("正在核对附近设备 ${d.checkingIndex}/${d.candidates.size.coerceAtMost(16)}，请保持靠近水控…")
            val own=d.candidates.firstOrNull{it.address==d.verifiedAddress}
            if(own!=null) {
                NavRow("本宿舍水控","${d.selected.name} · 编号已核对",Icons.Default.Bluetooth,true){}
                val others=d.candidates.filter{it.address!=d.verifiedAddress}
                if(others.isNotEmpty())TextButton({showOtherRadios=!showOtherRadios}){NativeText(if(showOtherRadios)"收起其他附近设备" else "其他附近设备（${others.size}）")}
                if(showOtherRadios)others.forEach{c->Hint(if(d.readIdentities.containsKey(c.address))"其他水控 · 与本宿舍编号不匹配" else "其他附近设备 · 无需选择")}
            } else if(!busy)d.candidates.forEach { c ->
                if(d.readIdentities[c.address]?.equals(d.selected.machineId,true)==false)Hint("其他宿舍水控 · 编号不匹配")
                else NavRow("待确认的水控","信号 ${c.rssi} dBm · 点按重新核对",Icons.Default.Bluetooth){if(!busy)actions.verify(c)}
            }
            val previous = if(d.path.size==4 && d.identity!=null) previouslyVerifiedAddress(s.water,d.identity.studentId,d.identity.schoolId,d.selected.machineId,d.path[1].name+d.path[3].name) else null
            if(d.verifiedAddress==null && !busy) Hint(if(previous!=null) "已保留上次核对记录；连接时会再次核对编号。" else "尚未找到本宿舍水控。也可以先保存宿舍，稍后靠近设备再核对。")
            ActionButton(if(d.verifiedAddress!=null) "保存宿舍与已核对水控" else if(previous!=null) "保存并保留上次核对" else "保存宿舍，稍后核对",enabled=!busy && !s.unresolvedWater, onClick=actions.save)
        }
    }
    if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun AutomaticPowerContent(
    s:CampusUiState,
    choose:(CampusPowerCandidate)->Unit,
    retry:()->Unit,
    onManualSetup:(()->Unit)?=null
) {
    val showCard = s.matchingPower || s.powerChoices.isNotEmpty() || s.powerMatchIssue!=null ||
        s.campus.buildingId.isNotBlank() || s.campus.isBleAmmeter || (onManualSetup!=null && s.campus.configured)
    if(showCard) Group {
        NativeText("宿舍电表",style=MaterialTheme.typography.titleMedium)
        when {
            s.matchingPower-> {LinearProgressIndicator(Modifier.fillMaxWidth());Hint("正在匹配电表，可以先保存热水宿舍。")}
            s.powerChoices.isNotEmpty()-> {
                Hint("学校目录里有同名楼栋，只需确认一次公寓。")
                s.powerChoices.forEach{candidate->OutlinedButton({choose(candidate)},enabled=!s.storageIssue,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){NativeText(candidate.label)}}
            }
            s.campus.isBleAmmeter->Hint("已绑定蓝牙电表：${s.campus.bleMeterName.ifBlank { s.cache.power?.room ?: s.campus.meterId }}")
            s.campus.buildingId.isNotBlank()->Hint("一卡通电表已保存")
            else->Hint("可自动匹配一卡通电表，或手动切换为乐校通蓝牙电表。")
        }
        s.powerMatchIssue?.let{Hint(it)}
        if(s.powerMatchIssue!=null || onManualSetup!=null) {
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                if(s.powerMatchIssue!=null) TextButton(retry){NativeText("重试匹配电表")}
                if(onManualSetup!=null) TextButton(onManualSetup){
                    NativeText(if(s.campus.buildingId.isNotBlank() || s.campus.isBleAmmeter) "更换电表" else "手动绑定 / 蓝牙电表")
                }
            }
        }
    }
}

@Composable
fun PowerSetupScreen(
    s:CampusUiState,
    padding:PaddingValues,
    vm:CampusViewModel,
    navigate:(String)->Unit,
    onScanBle:()->Unit={},
    onReadBle:(BleCandidate)->Unit={},
    onRefreshBle:()->Unit={}
) = Page(padding) {
    var search by rememberSaveable { mutableStateOf("") }
    var selectedMode by rememberSaveable(s.campus.buildingId) {
        mutableStateOf(
            when {
                s.campus.isBleAmmeter -> "ble"
                s.campus.buildingId.isNotBlank() -> "ecard"
                else -> null
            }
        )
    }
    val p=s.powerSetup; val busy="powerSetup" in s.busy || "saveMeter" in s.busy
    val bleBusy="powerScan" in s.busy || "power" in s.busy
    val bleBlocked=bleBusy || busy || s.storageIssue || s.transactionBusy || "water" in s.busy || "verify" in s.busy
    val mutateBlocked=busy || s.storageIssue
    val expectedBleName=remember(s.campus.portalDormAddress) {
        AmmeterProtocol.expectedBleMeterName(s.campus.portalDormAddress)
    }

    LaunchedEffect(selectedMode,s.campus.configured) {
        if(selectedMode=="ecard" && s.campus.configured && p.options.isEmpty() && p.meters.isEmpty() && !busy) {
            vm.loadPower()
        }
    }

    when(selectedMode) {
        null -> {
            Group {
                NativeText("选择电表类型",style=MaterialTheme.typography.titleMedium)
                Hint("宿舍电表与热水水控分别绑定，请先选择你所在宿舍使用的电表类型：")
                NavRow(
                    "一卡通在线电表",
                    "联网匹配或手动选择楼栋与房间，可后台同步电量与余额",
                    Icons.Outlined.Apartment,
                    s.campus.buildingId.isNotBlank() && !s.campus.isBleAmmeter,
                    enabled=!s.storageIssue
                ) {
                    search = ""
                    selectedMode = "ecard"
                }
                NavRow(
                    "乐校通蓝牙电表",
                    "近距离蓝牙直连读取余额与表计读数，无需在线目录",
                    Icons.Outlined.Bolt,
                    s.campus.isBleAmmeter,
                    enabled=!s.storageIssue
                ) {
                    selectedMode = "ble"
                }
            }
        }
        "ble" -> {
            Group {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    NativeText("乐校通蓝牙电表",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                    TextButton(
                        onClick={ selectedMode = null },
                        enabled=!s.storageIssue && !bleBusy && !busy,
                        contentPadding=PaddingValues(horizontal=8.dp,vertical=4.dp)
                    ) { NativeText("切换类型") }
                }
                Hint(buildString {
                    append("无需联网和校园网在线目录，靠近宿舍电表即可直连读取。")
                    if(expectedBleName!=null) append(" 根据宿舍推测表号：$expectedBleName。")
                })
                if(s.campus.isBleAmmeter) {
                    val label=s.campus.bleMeterName.ifBlank { s.cache.power?.room ?: "已绑定蓝牙电表" }
                    val bal=s.cache.power?.balance?.let { "余额 ¥${money(it)}" } ?: "尚未读取"
                    val kwh=s.cache.power?.remaining?.let { " · 表计读数 $it 度" } ?: ""
                    NativeText("当前绑定：$label（$bal$kwh）",style=MaterialTheme.typography.bodyMedium,fontWeight=FontWeight.Medium)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onRefreshBle,enabled=!bleBlocked,modifier=Modifier.weight(1f).heightIn(min=48.dp)) {
                            NativeText(if("power" in s.busy) "读取中…" else "立即蓝牙查电")
                        }
                        TextButton({ vm.unbindBleAmmeter() },enabled=!bleBlocked,modifier=Modifier.heightIn(min=48.dp)) {
                            NativeText("解绑")
                        }
                    }
                }
                ActionButton(
                    if("powerScan" in s.busy) "正在扫描附近电表…" else "扫描附近蓝牙电表",
                    enabled=!bleBlocked,
                    busy="powerScan" in s.busy,
                    onClick=onScanBle
                )
                if("power" in s.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                s.powerError?.let { Hint(it,true) }
                if(p.bleCandidates.isNotEmpty()) {
                    Hint("点击下方扫描到的电表，将连接并读取实时余额：")
                    p.bleCandidates.forEach { cand ->
                        val isExpected = expectedBleName != null && cand.name.equals(expectedBleName, ignoreCase = true)
                        val isBound = s.campus.isBleAmmeter && s.campus.meterId.equals(cand.address, ignoreCase = true)
                        val tag = buildList {
                            if(isExpected) add("匹配本寝")
                            if(isBound) add("已绑定")
                            add("${cand.rssi} dBm")
                        }.joinToString(" · ")
                        NavRow(cand.name, "$tag · ${cand.address}", Icons.Outlined.Bolt, isBound, enabled=!bleBlocked) {
                            if(!bleBlocked) onReadBle(cand)
                        }
                    }
                }
            }
        }
        else -> {
            Group {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    NativeText("一卡通在线电表",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                    TextButton(
                        onClick={ selectedMode = null },
                        enabled=!mutateBlocked,
                        contentPadding=PaddingValues(horizontal=8.dp,vertical=4.dp)
                    ) { NativeText("切换类型") }
                }
                Hint("从学校一卡通目录选择楼栋与房间，可在后台自动同步余额与电量。")
            }
            AutomaticPowerContent(s,vm::choosePowerApartment,retry={vm.matchPowerAutomatically(true)})
            if(!s.campus.configured) ActionButton("先登录学校账号") { navigate("login") }
            else {
                OutlinedButton({ search=""; vm.loadPower() },enabled=!mutateBlocked,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { NativeText("重新读取位置列表") }
                if(p.path.isNotEmpty()) NativeText(p.path.joinToString(" · "){it.name},style=MaterialTheme.typography.titleSmall)
                OutlinedTextField(search,{search=it},label={NativeText("搜索楼栋或房间")},modifier=Modifier.fillMaxWidth(),singleLine=true)
                if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if(p.options.isNotEmpty()) Group { p.options.filter { it.name.contains(search,true) }.forEach { o ->
                    NavRow(o.name,"继续选择",Icons.Outlined.Apartment,enabled=!mutateBlocked) { if(!mutateBlocked) { search=""; vm.choosePower(o) } }
                } }
                if(p.meters.isNotEmpty()) Group { p.meters.filter { it.room.contains(search,true) }.forEach { m ->
                    NavRow(m.room,"剩余 ${m.remaining} 度 · ¥${money(m.balance)} · 点击保存",Icons.Outlined.Bolt,s.campus.meterId==m.id,enabled=!mutateBlocked) { if(!mutateBlocked) vm.saveMeter(m) }
                } }
            }
        }
    }
}

@Composable
fun LaundryLoginScreen(s:CampusUiState,padding:PaddingValues,vm:CampusViewModel,onSuccess:()->Unit={}) = Page(padding) {
    // Do not put phone numbers or one-time codes in savedInstanceState.
    var phone by remember { mutableStateOf("") }; var code by remember { mutableStateOf("") }
    var cooldown by rememberSaveable { mutableLongStateOf(0L) }; var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val loginBusy = "laundryLogin" in s.busy
    val smsBusy = "sms" in s.busy
    val tokens = LocalCampusTokens.current
    LaunchedEffect(cooldown) { while(System.currentTimeMillis()<cooldown) { delay(1000); now=System.currentTimeMillis() } }
    Group {
        NativeText(if(s.account!=null) "U净已登录" else "登录 U净",style=MaterialTheme.typography.titleLarge)
        Hint("使用你本人的手机号和短信验证码，登录后即可保存多台常用洗衣机。")
        OutlinedTextField(phone,{phone=it.filter(Char::isDigit).take(11)},label={NativeText("手机号")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone),singleLine=true,enabled=!loginBusy,modifier=Modifier.fillMaxWidth())
        OutlinedTextField(code,{code=it.filter(Char::isDigit).take(8)},label={NativeText("短信验证码")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.NumberPassword),singleLine=true,enabled=!loginBusy,modifier=Modifier.fillMaxWidth())
        OutlinedButton(
            onClick={
                vm.sendCode(phone) {
                    cooldown=System.currentTimeMillis()+60_000
                    now=System.currentTimeMillis()
                }
            },
            enabled=phone.length==11 && now>=cooldown && !smsBusy && !loginBusy && !s.unresolvedLaundry,
            modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)
        ) {
            NativeText(if(smsBusy) "发送中…" else if(now<cooldown) "${((cooldown-now)/1000).coerceAtLeast(1)} 秒后重试" else "获取验证码")
        }
        if(s.laundrySmsSent) Hint("验证码已发送，请查看短信。")
        s.laundryLoginError?.let {
            NativeText(it,style=MaterialTheme.typography.bodySmall,color=tokens.notice)
        }
        ActionButton(
            text=if(loginBusy) "正在验证…" else "登录并保存",
            enabled=phone.length==11 && code.length in 4..8 && !loginBusy && !s.transactionBusy && !s.unresolvedLaundry,
            busy=loginBusy
        ) {
            val submittedCode = code
            vm.loginLaundry(phone,submittedCode) {
                code=""
                onSuccess()
            }
        }
    }
    if(s.unresolvedLaundry) Hint("当前有待处理洗衣订单，请完成或核对后再重新登录。",true)
    Hint("若官方要求额外验证，请先在 U净完成本人认证。")
}

@Composable
fun LaundryScreen(s:CampusUiState,padding:PaddingValues,actions:LaundryActions,navigate:(String)->Unit,scan:()->Unit,pickPhoto:()->Unit={}) {
    var qr by remember {mutableStateOf("")}
    var selectedProgram by rememberSaveable(s.washer?.id) {mutableIntStateOf(-1)}
    var confirm by remember {mutableStateOf<WasherProgram?>(null)}
    var immediate by rememberSaveable {mutableStateOf(false)}
    var manage by rememberSaveable {mutableStateOf(false)}
    val w=s.washer;val busy=s.transactionBusy || "washer" in s.busy
    val program=w?.programs?.firstOrNull {it.id==selectedProgram} ?: w?.programs?.firstOrNull()
    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
        Page(modifier=Modifier.weight(1f),spacing=20.dp) {
            if(s.account==null) Group {
                NativeText("尚未配置洗衣机",style=MaterialTheme.typography.titleLarge)
                Hint("先登录 U净，再扫码添加常用机器")
                ActionButton("登录 U净"){navigate("laundryLogin")}
            } else {
                if(w!=null) Group {
                    Row(horizontalArrangement=Arrangement.spacedBy(14.dp),verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.size(52.dp).background(MaterialTheme.colorScheme.primary.copy(alpha=.08f),RoundedCornerShape(16.dp)),contentAlignment=Alignment.Center){Icon(CampusSymbols.Washer,null,Modifier.size(29.dp),tint=MaterialTheme.colorScheme.primary)}
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){NativeText("${w.number}号 · ${w.title}",style=MaterialTheme.typography.titleMedium);NativeText(w.store,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        NativeText("●  ${w.label}",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
                        Hint(if("washer" in s.busy)"正在更新…" else if(s.washerError!=null)"上次状态" else "已更新")
                    }
                    Hint("查询于 ${clockSeconds(w.fetchedAt)}")
                    s.washerError?.let {Hint(it,true)}
                    if(w.state==1 && s.checkout?.deviceId!=w.id)Hint("这台机器正在使用，暂未取得剩余时间。")
                } else Group {
                    NativeText("等待设备信息",style=MaterialTheme.typography.titleLarge)
                    Hint("扫码或选图保存常用机器，以后直接打开。")
                    ActionButton("添加洗衣机",onClick=scan)
                    OutlinedButton(onClick=pickPhoto,enabled=!busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { NativeText("从相册选二维码照片") }
                }
                if(s.checkout!=null && !s.unresolvedLaundry)Group(padding=PaddingValues(16.dp)){Row {NativeText(s.checkout.order?.label ?: "上次订单已结束",Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium);Hint(if(s.checkout.order?.unpaid==true)"未支付" else "已付款")}}
                if(s.checkout!=null && s.unresolvedLaundry)LaundryOrderCard(s,actions.refreshOrder,actions.cancel,actions.pay,actions.openUjingApp)
                if(w!=null && !s.unresolvedLaundry) {
                    Row(verticalAlignment=Alignment.CenterVertically) {NativeText("选择程序",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge);Hint("按当前价格")}
                    Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        w.programs.forEach {p ->
                            val active=program?.id==p.id
                            Surface(onClick={selectedProgram=p.id},enabled=!busy && w.available,shape=RoundedCornerShape(16.dp),color=if(active)MaterialTheme.colorScheme.primary.copy(alpha=.08f)else MaterialTheme.colorScheme.surface,border=if(active)BorderStroke(1.dp,MaterialTheme.colorScheme.primary.copy(alpha=.5f))else null) {
                                Row(Modifier.fillMaxWidth().heightIn(min=82.dp).padding(18.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                                    Icon(if(active)Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,null,Modifier.size(22.dp),tint=if(active)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){NativeText(p.name,style=MaterialTheme.typography.titleMedium);NativeText("${p.minutes}分钟",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
                                    NativeText("¥${moneyFen(p.priceFen.toLong())}",style=MaterialTheme.typography.titleLarge)
                                }
                            }
                        }
                    }
                    Hint("先放好衣物。确认机器与程序后再下单，付款可能使设备开始运行。")
                }
                if(w==null)Group {
                    NavRow("常用洗衣机","扫码、相册选图或粘贴机身二维码",Icons.Default.QrCodeScanner,onClick=scan)
                    var manual by rememberSaveable {mutableStateOf(false)}
                    TextButton({manual=!manual}){NativeText("粘贴二维码链接")}
                    if(manual){OutlinedTextField(qr,{qr=it},label={NativeText("U净机身二维码链接")},modifier=Modifier.fillMaxWidth());OutlinedButton({actions.read(qr)},enabled=!busy && qr.isNotBlank()){NativeText("读取并保存")}}
                }
            }
        }
        if(w!=null && !s.unresolvedLaundry)Column(Modifier.widthIn(max=560.dp).fillMaxWidth().align(Alignment.CenterHorizontally).padding(horizontal=20.dp,vertical=12.dp)) {
            ActionButton(if(program!=null)"确认程序" else "选择洗衣程序",aligned=true,trailing=program?.let {"¥${moneyFen(it.priceFen.toLong())}"},enabled=!s.storageIssue && !busy && w.available && program!=null && s.washerError==null,busy="order" in s.busy){confirm=program}
        }
    }
    confirm?.let {p->AlertDialog(onDismissRequest={confirm=null},title={NativeText("核对订单")},text={Column {
        NativeText("${w?.store} · ${w?.number}号\n${p.name} · ¥${moneyFen(p.priceFen.toLong())}")
        ChoiceRow("正常洗衣",!immediate){immediate=false}
        ChoiceRow("立刻洗衣（试用）",immediate){immediate=true}
        Hint(if(immediate)"先放好衣物、投放洗衣液并关紧门盖。付款后返回校日常，核对已付款后为本单发送启动指令。" else "预约后另行确认付款。付款可能使机器运行，请先放好衣物。")
    }},confirmButton={TextButton({confirm=null;if(immediate)actions.createImmediate(p)else actions.create(p);navigate("laundry")}){NativeText("确认预约")}},dismissButton={TextButton({confirm=null}){NativeText("再看看")}})}
}

data class LaundryActions(val select:(SavedWasher)->Unit={},val read:(String)->Unit={},val refresh:()->Unit={},val create:(WasherProgram)->Unit={},val refreshOrder:()->Unit={},val cancel:()->Unit={},val pay:()->Unit={},val createImmediate:(WasherProgram)->Unit={},val openUjingApp:(()->Unit)?=null)

@Composable
fun OrdersScreen(
    s:CampusUiState,
    padding:PaddingValues,
    navigate:(String)->Unit,
    refresh:()->Unit,
    cancel:()->Unit,
    pay:()->Unit,
    onRefreshRecords:()->Unit={},
    onLoadMoreRecords:()->Unit={},
    onSelectSpan:(SpendSpan)->Unit={},
    onToggleCategory:(CardRecordKind)->Unit={}
) = RefreshablePage(
    isRefreshing="orderRefresh" in s.busy || s.cardRecords.loading,
    onRefresh=refresh,
    padding=padding,
    spacing=0.dp,
    top=0.dp
) {
    val r=s.checkout
    if(!s.campus.configured && r==null && s.waterSession==null)Group {Icon(Icons.Default.History,null,tint=MaterialTheme.colorScheme.onSurfaceVariant);NativeText("还没有使用记录",style=MaterialTheme.typography.titleLarge);Hint("在本 App 使用热水或洗衣后，最近记录会显示在这里。")}
    if(r!=null){
        FormLabel("最近洗衣订单")
        Surface(onClick={navigate("laundry")},shape=RoundedCornerShape(26.dp),color=MaterialTheme.colorScheme.surface){
            Row(Modifier.fillMaxWidth().padding(20.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)){NativeText(r.order?.label ?: "订单待核对",style=MaterialTheme.typography.titleMedium);NativeText(r.programName,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant);NativeText("¥${r.order?.priceYuan?.let(::money) ?: moneyFen(r.priceFen.toLong())}")}
                Icon(Icons.Default.ChevronRight,null,tint=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    s.waterSession?.let {water->
        if(r!=null)Spacer(Modifier.height(17.dp))
        FormLabel(if(water.stage==ShowerStage.SETTLED) { if(water.manuallyClosed) "最近热水记录" else "最近热水结算" } else "当前热水记录")
        Surface(onClick={navigate("water")},shape=RoundedCornerShape(26.dp),color=MaterialTheme.colorScheme.surface){
            Row(Modifier.fillMaxWidth().padding(20.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(6.dp)){NativeText(if(water.stage==ShowerStage.SETTLED) { if(water.manuallyClosed) "热水已手动结束" else "热水已结算" } else "热水洗澡");Hint(water.endedAt?.let(::time) ?: waterLabel(s))}
                if(water.stage==ShowerStage.SETTLED)NativeText(if(water.manuallyClosed) "以校园卡账单为准" else water.payFen?.let {"¥${moneyFen(it)}"} ?: "金额未返回",style=MaterialTheme.typography.bodyMedium)
                Icon(Icons.Default.ChevronRight,null,tint=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if(r!=null || s.waterSession!=null) Spacer(Modifier.height(17.dp))
    CardRecordsSection(
        configured=s.campus.configured,
        state=s.cardRecords,
        onLogin={navigate("login")},
        onRefresh=onRefreshRecords,
        onLoadMore=onLoadMoreRecords,
        onSelectSpan=onSelectSpan,
        onToggleCategory=onToggleCategory
    )
}

@Composable
fun ChoiceRow(text:String,selected:Boolean,enabled:Boolean=true,onClick:()->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).clickable(enabled=enabled,onClick=onClick),verticalAlignment=Alignment.CenterVertically) {
        RadioButton(selected,onClick=null,enabled=enabled)
        NativeText(text,Modifier.padding(start=10.dp).weight(1f),color=if(enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable
private fun Countdown(seconds:Int,at:Long,running:Boolean) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(seconds,at) { while(true) { delay(1000); now=System.currentTimeMillis() } }
    val remaining=(seconds-((now-at)/1000).coerceAtLeast(0)).coerceAtLeast(0)
    Hint(if(remaining==0L) "等待服务器确认状态" else if(running) "剩余约 ${(remaining+59)/60} 分钟" else "%02d:%02d 后预约超时".format(Locale.ROOT,remaining/60,remaining%60))
}
fun time(at:Long):String = SimpleDateFormat("yyyy年M月d日 HH:mm",Locale.CHINA).format(Date(at))
fun money(raw:String):String = runCatching { java.math.BigDecimal(raw).setScale(2,java.math.RoundingMode.HALF_UP).toPlainString() }.getOrDefault(raw)
fun moneyFen(fen:Long):String = java.math.BigDecimal(fen).movePointLeft(2).setScale(2).toPlainString()

fun clock(at:Long):String = SimpleDateFormat("HH:mm",Locale.CHINA).format(Date(at))

@Composable
private fun LaundryOrderCard(s:CampusUiState,refresh:()->Unit,cancel:()->Unit,pay:()->Unit,openUjingApp:(()->Unit)?=null) {
    val r=s.checkout ?: return
    var confirm by rememberSaveable {mutableStateOf("")}
    Group {
        Hint("当前洗衣订单")
        NativeText(r.order?.label ?: "预约结果待核对",style=MaterialTheme.typography.titleLarge)
        NativeText("¥${r.order?.priceYuan?.let(::money) ?: moneyFen(r.priceFen.toLong())}",fontSize=36.sp,fontWeight=FontWeight.SemiBold)
        NativeText(r.programName); Hint("${time(r.createdAt)} · ${r.deviceId.takeLast(8)}")
        if(r.immediateStart)Hint("立刻洗衣 · 本单已开启。付款后返回校日常，超过下单后10分钟请在U净核对并启动。")
        r.startMessage?.let{Hint(it,true)}
        r.order?.let { order ->
            val seconds=if(order.running) order.remainSeconds else if(order.unpaid) order.countDown else null
            if(seconds!=null) Countdown(seconds,r.updatedAt,order.running)
        }
        if(r.stage==CheckoutStage.CREATING) Hint("预约结果未确认，已保留本机记录。请刷新或到官方 U净核对，勿重复下单。",true)
        if(r.stage==CheckoutStage.PAYMENT_REQUESTED) Hint("已经请求付款，请刷新核对服务器状态；退出支付宝不会自动取消预约。")
        if(r.stage==CheckoutStage.CANCELLATION_REQUESTED) Hint("取消结果尚未确认，请刷新订单。",true)
        if(r.stage==CheckoutStage.CREATED && r.order?.unpaid==true) {
            Hint("付款可能启动洗衣机，请先放好衣物并核对金额。")
            ActionButton("前往支付宝",enabled=!s.transactionBusy && !s.storageIssue) { confirm="pay" }
        }
        if(openUjingApp!=null && mayOpenUjingAppForPayment(r,s.account)) {
            OutlinedButton({confirm="ujing"},enabled=!s.transactionBusy && !s.storageIssue,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { NativeText("打开 U净 付款（支持微信）") }
        }
        OutlinedButton(refresh,enabled=!s.transactionBusy && r.orderId!=null,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { NativeText(if("orderRefresh" in s.busy) "正在核对…" else "刷新订单状态") }
        if(r.order?.unpaid==true && r.stage in setOf(CheckoutStage.CREATED,CheckoutStage.PAYMENT_REQUESTED)) TextButton({confirm="cancel"},enabled=!s.transactionBusy && !s.storageIssue) { NativeText("取消未支付订单",color=MaterialTheme.colorScheme.error) }
    }
    if(confirm.isNotEmpty()) AlertDialog(onDismissRequest={confirm=""},title={NativeText(when(confirm) {"pay"->"前往支付宝付款？";"ujing"->"打开 U净 App 付款？";else->"取消这笔未支付订单？"})},
        text={NativeText(when(confirm) {
            "pay"->"${r?.programName} · ¥${r?.priceFen?.toLong()?.let(::moneyFen)}\n付款可能启动洗衣机，请确认衣物已放好。"
            "ujing"->"${r?.programName} · ¥${r?.priceFen?.toLong()?.let(::moneyFen)}\n将打开官方 U净 App，在「订单」中找到本单即可使用微信付款；付款可能启动洗衣机，请确认衣物已放好，付完返回校日常核对。"
            else->"将先核对订单仍未付款，再申请取消。"
        })},
        confirmButton={TextButton({val action=confirm;confirm="";when(action) {"pay"->pay();"ujing"->openUjingApp?.invoke();else->cancel()}}) { NativeText("确认") }},dismissButton={TextButton({confirm=""}){NativeText("返回")}})
}

fun clockSeconds(at:Long):String=SimpleDateFormat("HH:mm:ss",Locale.CHINA).format(Date(at))


@Composable
fun WasherSetupScreen(s:CampusUiState,padding:PaddingValues,actions:LaundryActions,navigate:(String)->Unit,scan:()->Unit,pickPhoto:()->Unit={})=Page(padding) {
    var qr by remember {mutableStateOf("")}
    val busy=s.transactionBusy || "washer" in s.busy
    Group {
        NavRow("U净账号",if(s.account!=null)"已登录" else "使用本人手机号登录",Icons.Default.AccountCircle,done=s.account!=null){navigate("laundryLogin")}
    }
    Group {
        NativeText("常用洗衣机",style=MaterialTheme.typography.titleMedium)
        if(s.washers.isEmpty())Hint("扫描机身二维码，或从相册选二维码照片保存后即可直接使用。")
        s.washers.forEach {item->ChoiceRow("${item.name} · ${item.number}",s.selectedWasher==item.id,!busy){actions.select(item)}}
        ActionButton("扫描洗衣机二维码",enabled=s.account!=null && !busy,onClick=scan)
        OutlinedButton(onClick=pickPhoto,enabled=s.account!=null && !busy,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { NativeText("从相册选二维码照片") }
    }
    if(s.account!=null)Group {
        NativeText("也可以粘贴二维码链接",style=MaterialTheme.typography.bodyMedium)
        OutlinedTextField(qr,{qr=it},label={NativeText("U净机身二维码链接")},modifier=Modifier.fillMaxWidth(),minLines=2)
        ActionButton("读取并保存",enabled=!busy && qr.isNotBlank()){actions.read(qr)}
    }
}


@Composable
fun ThemeSelectorCard(s: CampusUiState, themeStore: ThemeStore, onBlocked: (String) -> Unit) {
    val current by themeStore.theme.collectAsState()
    val lock = ThemeLock.evaluate(s.waterSession, s.checkout, cloudWaterActive = s.activeCloudWater)
    Group {
        NativeText("主题外观", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AppTheme.entries.forEach { option ->
                val selected = option == current
                val swatch = if (option == AppTheme.WARM) Color(0xFFF2600C) else Color(0xFF185ECC)
                val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            if (!themeStore.setTheme(option, lock)) {
                                lock?.let { onBlocked(it.reason) }
                            }
                        },
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    border = androidx.compose.foundation.BorderStroke(if (selected) 1.5.dp else 0.5.dp, borderColor)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.size(12.dp).background(swatch, androidx.compose.foundation.shape.CircleShape))
                            NativeText(
                                option.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (lock != null && !selected) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                            )
                        }
                        NativeText(option.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (lock != null) {
            Hint(lock.reason)
        }
    }
}
