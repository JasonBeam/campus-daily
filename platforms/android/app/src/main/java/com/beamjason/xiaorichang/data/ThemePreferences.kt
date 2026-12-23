package com.beamjason.xiaorichang.data

import android.content.Context
import com.beamjason.xiaorichang.ble.ShowerSession
import com.beamjason.xiaorichang.ble.ShowerStage
import com.beamjason.xiaorichang.net.CheckoutRecord
import com.beamjason.xiaorichang.net.CheckoutStage
import com.beamjason.xiaorichang.widget.CampusAppWidgetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppTheme(val raw: String, val title: String, val subtitle: String) {
    CLEAR("clear", "清爽", "通透蓝白 · 默认外观"),
    WARM("warm", "暖橙", "暖纸米色 · 琥珀橙调");

    companion object {
        fun fromRaw(raw: String?): AppTheme = entries.firstOrNull { it.raw == raw } ?: CLEAR
    }
}

enum class ThemeLock(val reason: String) {
    SHOWER("正在洗澡，结算以后再换主题。"),
    LAUNDRY("洗衣还有一笔订单没处理完，处理完再换主题。"),
    SHOWER_AND_LAUNDRY("先结算热水、处理完洗衣订单，再换主题。");

    companion object {
        fun evaluate(
            water: ShowerSession?,
            checkout: CheckoutRecord?,
            cloudWaterActive: Boolean = false
        ): ThemeLock? {
            val showerActive = cloudWaterActive || (water != null && water.stage != ShowerStage.SETTLED)
            val laundryActive = checkout != null && checkout.stage != CheckoutStage.COMPLETED
            return when {
                showerActive && laundryActive -> SHOWER_AND_LAUNDRY
                showerActive -> SHOWER
                laundryActive -> LAUNDRY
                else -> null
            }
        }
    }
}

class ThemeStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("campus.appearance.prefs", Context.MODE_PRIVATE)
    private val _theme = MutableStateFlow(AppTheme.fromRaw(prefs.getString("app_theme", null)))
    val theme: StateFlow<AppTheme> = _theme.asStateFlow()

    fun setTheme(next: AppTheme, lock: ThemeLock?): Boolean {
        if (lock != null) return false
        prefs.edit().putString("app_theme", next.raw).apply()
        _theme.value = next
        CampusAppWidgetProvider.requestUpdate(appContext)
        return true
    }
}
