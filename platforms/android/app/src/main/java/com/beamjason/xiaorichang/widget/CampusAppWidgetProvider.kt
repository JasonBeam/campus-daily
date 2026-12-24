package com.beamjason.xiaorichang.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.beamjason.xiaorichang.MainActivity
import com.beamjason.xiaorichang.R
import com.beamjason.xiaorichang.data.AppTheme

class CampusAppWidgetProvider : AppWidgetProvider() {

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        CampusWidgetWorker.schedule(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        CampusWidgetWorker.cancel(context)
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val snapshot = CampusWidgetReader.load(context)
        for (id in appWidgetIds) {
            val options = appWidgetManager.getAppWidgetOptions(id)
            appWidgetManager.updateAppWidget(id, buildRemoteViews(context, snapshot, options))
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        val snapshot = CampusWidgetReader.load(context)
        appWidgetManager.updateAppWidget(appWidgetId, buildRemoteViews(context, snapshot, newOptions))
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH_NOW) {
            CampusWidgetWorker.triggerNow(context)
        }
    }

    companion object {
        const val ACTION_REFRESH_NOW = "com.beamjason.xiaorichang.WIDGET_REFRESH"
        const val EXTRA_OPEN_ROUTE = "open_route"

        fun requestUpdate(context: Context) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val ids = manager.getAppWidgetIds(ComponentName(appCtx, CampusAppWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val snapshot = CampusWidgetReader.load(appCtx)
            for (id in ids) {
                val options = manager.getAppWidgetOptions(id)
                manager.updateAppWidget(id, buildRemoteViews(appCtx, snapshot, options))
            }
        }

        private fun buildRemoteViews(
            context: Context,
            snap: CampusWidgetSnapshot,
            options: Bundle
        ): RemoteViews {
            val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 220)
            val compact = minWidth < 190
            val layoutId = if (compact) R.layout.widget_campus_compact else R.layout.widget_campus_wide
            val views = RemoteViews(context.packageName, layoutId)
            val warm = snap.theme == AppTheme.WARM

            val bgRes = if (warm) R.drawable.widget_bg_warm else R.drawable.widget_bg_clear
            views.setInt(R.id.widget_root, "setBackgroundResource", bgRes)

            val ink = ContextCompat.getColor(context, if (warm) R.color.widget_warm_ink else R.color.widget_clear_ink)
            val ink2 = ContextCompat.getColor(context, if (warm) R.color.widget_warm_ink2 else R.color.widget_clear_ink2)
            val ink3 = ContextCompat.getColor(context, if (warm) R.color.widget_warm_ink3 else R.color.widget_clear_ink3)
            val hairline = ContextCompat.getColor(context, if (warm) R.color.widget_warm_hairline else R.color.widget_clear_hairline)
            val iconColor = ContextCompat.getColor(context, if (warm) R.color.widget_warm_accent else R.color.widget_clear_accent_text)
            val warn = ContextCompat.getColor(context, if (warm) R.color.widget_warm_red else R.color.widget_red_large)
            val notice = ContextCompat.getColor(context, if (warm) R.color.widget_warm_accent_text else R.color.widget_clear_notice)

            val expired = snap.freshness == WidgetFreshness.EXPIRED
            val showNoticeOnly = snap.freshness == WidgetFreshness.NEVER || snap.freshness == WidgetFreshness.FIRST_READ

            if (showNoticeOnly) {
                views.setViewVisibility(R.id.widget_notice_box, View.VISIBLE)
                views.setViewVisibility(R.id.widget_content_box, View.GONE)
                if (compact) {
                    views.setViewVisibility(R.id.widget_compact_expired_box, View.GONE)
                }
                views.setTextColor(R.id.widget_brand_text, ink2)
                views.setTextColor(R.id.widget_notice_title, ink)
                views.setTextColor(R.id.widget_notice_subtitle, ink2)
                if (snap.freshness == WidgetFreshness.NEVER) {
                    views.setTextViewText(R.id.widget_notice_title, if (compact) "登录后显示\n余额和电量" else "登录后显示余额和电量")
                    views.setTextViewText(R.id.widget_notice_subtitle, if (compact) "打开 App 登录" else "打开 App，登录学校账号")
                } else {
                    views.setTextViewText(R.id.widget_notice_title, "打开 App 更新")
                    views.setTextViewText(R.id.widget_notice_subtitle, if (compact) "暂未读到电量和余额" else "还没有读到电量和余额")
                }
            } else if (compact && expired) {
                views.setViewVisibility(R.id.widget_notice_box, View.GONE)
                views.setViewVisibility(R.id.widget_content_box, View.GONE)
                views.setViewVisibility(R.id.widget_compact_expired_box, View.VISIBLE)

                views.setInt(R.id.widget_expired_card_icon, "setColorFilter", iconColor)
                views.setTextColor(R.id.widget_expired_card_label, ink2)
                if (snap.cardNumber != null) {
                    views.setViewVisibility(R.id.widget_expired_card_yen, View.VISIBLE)
                    views.setTextColor(R.id.widget_expired_card_yen, withAlpha(ink3, 0.72f))
                    views.setTextColor(R.id.widget_expired_card_value, ink3)
                    views.setTextViewText(R.id.widget_expired_card_value, snap.cardNumber)
                } else {
                    views.setViewVisibility(R.id.widget_expired_card_yen, View.GONE)
                    views.setTextColor(R.id.widget_expired_card_value, ink2)
                    views.setTextViewText(R.id.widget_expired_card_value, "—")
                }
                views.setTextColor(R.id.widget_expired_lead, notice)
                views.setTextColor(R.id.widget_expired_tail, ink2)
            } else {
                views.setViewVisibility(R.id.widget_notice_box, View.GONE)
                views.setViewVisibility(R.id.widget_content_box, View.VISIBLE)
                if (compact) {
                    views.setViewVisibility(R.id.widget_compact_expired_box, View.GONE)
                }

                // Section icons & headers
                views.setInt(R.id.widget_power_icon, "setColorFilter", iconColor)
                views.setInt(R.id.widget_card_icon, "setColorFilter", iconColor)
                views.setInt(R.id.widget_refresh_btn, "setColorFilter", ink3)
                views.setTextColor(R.id.widget_power_label, ink2)
                views.setTextViewText(R.id.widget_power_label, if (snap.powerUnit == "元") "电费余额" else "宿舍电量")
                views.setTextColor(R.id.widget_card_label, ink2)

                // Low power badge
                if (snap.powerLow) {
                    views.setViewVisibility(R.id.widget_low_badge, View.VISIBLE)
                    views.setInt(R.id.widget_low_icon, "setColorFilter", warn)
                    views.setTextColor(R.id.widget_low_text, warn)
                } else {
                    views.setViewVisibility(R.id.widget_low_badge, View.GONE)
                }

                // Power hero
                val powerColor = when {
                    snap.powerNumber == null -> ink2
                    expired -> ink3
                    snap.powerLow -> warn
                    else -> ink
                }
                val unitColor = when {
                    expired -> ink3
                    snap.powerLow -> warn
                    else -> ink2
                }
                views.setTextColor(R.id.widget_power_value, powerColor)
                views.setTextViewText(R.id.widget_power_value, snap.powerNumber ?: "—")
                if (snap.powerNumber != null) {
                    views.setViewVisibility(R.id.widget_power_unit, View.VISIBLE)
                    views.setTextViewText(R.id.widget_power_unit, snap.powerUnit)
                    views.setTextColor(R.id.widget_power_unit, unitColor)
                } else {
                    views.setViewVisibility(R.id.widget_power_unit, View.GONE)
                }

                // Campus card hero
                val cardColor = if (expired) ink3 else ink
                if (snap.cardNumber != null) {
                    views.setViewVisibility(R.id.widget_card_yen, View.VISIBLE)
                    views.setTextColor(R.id.widget_card_yen, withAlpha(cardColor, 0.72f))
                    views.setTextColor(R.id.widget_card_value, cardColor)
                    views.setTextViewText(R.id.widget_card_value, snap.cardNumber)
                } else {
                    views.setViewVisibility(R.id.widget_card_yen, View.GONE)
                    views.setTextColor(R.id.widget_card_value, ink2)
                    views.setTextViewText(R.id.widget_card_value, "—")
                }

                if (compact) {
                    if (!snap.powerLow && snap.freshness == WidgetFreshness.FRESH && !snap.compactTopStamp.isNullOrEmpty()) {
                        views.setViewVisibility(R.id.widget_compact_top_stamp, View.VISIBLE)
                        views.setTextColor(R.id.widget_compact_top_stamp, ink3)
                        views.setTextViewText(R.id.widget_compact_top_stamp, snap.compactTopStamp)
                    } else {
                        views.setViewVisibility(R.id.widget_compact_top_stamp, View.GONE)
                    }
                    if (snap.freshness == WidgetFreshness.STALE) {
                        views.setViewVisibility(R.id.widget_compact_stale_hint, View.VISIBLE)
                        views.setTextViewText(
                            R.id.widget_compact_stale_hint,
                            buildStaleSpan(snap.compactStaleLead, ink2, notice)
                        )
                    } else {
                        views.setViewVisibility(R.id.widget_compact_stale_hint, View.GONE)
                    }
                } else {
                    renderWideFooter(views, snap, ink, ink2, ink3, hairline, notice)
                }
            }

            val rootRoute = when (snap.freshness) {
                WidgetFreshness.NEVER -> "setup"
                WidgetFreshness.EXPIRED -> "login"
                else -> "campus"
            }
            views.setOnClickPendingIntent(R.id.widget_root, launchPendingIntent(context, 101, rootRoute))
            views.setOnClickPendingIntent(
                R.id.widget_refresh_btn,
                PendingIntent.getBroadcast(
                    context,
                    102,
                    Intent(context, CampusAppWidgetProvider::class.java).setAction(ACTION_REFRESH_NOW),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            return views
        }

        private fun renderWideFooter(
            views: RemoteViews,
            snap: CampusWidgetSnapshot,
            ink: Int,
            ink2: Int,
            ink3: Int,
            hairline: Int,
            notice: Int
        ) {
            val secondary = buildSecondarySpan(snap, ink, ink2)
            val showDivider = when (snap.freshness) {
                WidgetFreshness.EXPIRED, WidgetFreshness.STALE -> true
                WidgetFreshness.FRESH -> secondary.isNotEmpty() || !snap.wideUpdatedText.isNullOrEmpty()
                WidgetFreshness.NEVER, WidgetFreshness.FIRST_READ -> false
            }

            views.setViewVisibility(R.id.widget_hairline, if (showDivider) View.VISIBLE else View.GONE)
            views.setInt(R.id.widget_hairline, "setBackgroundColor", hairline)
            views.setViewVisibility(R.id.widget_footer_row, if (showDivider) View.VISIBLE else View.GONE)
            if (!showDivider) return

            when (snap.freshness) {
                WidgetFreshness.EXPIRED -> {
                    val span = SpannableStringBuilder()
                    appendColored(span, "登录过期了", notice, bold = true)
                    appendColored(span, " · 打开 App 重新登录", ink2, bold = false)
                    views.setTextViewText(R.id.widget_footer_left, span)
                    views.setViewVisibility(R.id.widget_footer_right, View.GONE)
                }
                WidgetFreshness.STALE -> {
                    if (secondary.isNotEmpty()) {
                        views.setTextViewText(R.id.widget_footer_left, secondary)
                        views.setViewVisibility(R.id.widget_footer_right, View.VISIBLE)
                        views.setTextViewText(
                            R.id.widget_footer_right,
                            buildStaleSpan(snap.compactStaleLead, ink2, notice)
                        )
                    } else {
                        views.setTextViewText(
                            R.id.widget_footer_left,
                            buildStaleSpan(snap.wideStaleLead, ink2, notice)
                        )
                        views.setViewVisibility(R.id.widget_footer_right, View.GONE)
                    }
                }
                WidgetFreshness.FRESH -> {
                    views.setTextViewText(R.id.widget_footer_left, secondary)
                    if (!snap.wideUpdatedText.isNullOrEmpty()) {
                        views.setViewVisibility(R.id.widget_footer_right, View.VISIBLE)
                        views.setTextColor(R.id.widget_footer_right, ink3)
                        views.setTextViewText(R.id.widget_footer_right, snap.wideUpdatedText)
                    } else {
                        views.setViewVisibility(R.id.widget_footer_right, View.GONE)
                    }
                }
                WidgetFreshness.NEVER, WidgetFreshness.FIRST_READ -> Unit
            }
        }

        private fun buildSecondarySpan(snap: CampusWidgetSnapshot, ink: Int, ink2: Int): SpannableStringBuilder {
            val sb = SpannableStringBuilder()
            val hasAvg = !snap.dailyAverageText.isNullOrEmpty()
            val hasBal = !snap.powerBalanceText.isNullOrEmpty()
            if (hasAvg) {
                appendColored(sb, "日均 ", ink2, bold = false)
                appendColored(sb, snap.dailyAverageText!!, ink, bold = true)
                appendColored(sb, " 度", ink2, bold = false)
            }
            if (hasBal) {
                if (hasAvg) appendColored(sb, " · ", ink2, bold = false)
                appendColored(sb, "电费 ", ink2, bold = false)
                appendColored(sb, "¥${snap.powerBalanceText}", ink, bold = true)
            }
            if (!hasAvg && !hasBal && snap.dormLabel.isNotEmpty()) {
                appendColored(sb, snap.dormLabel, ink2, bold = false)
            }
            return sb
        }

        private fun buildStaleSpan(stamp: String?, ink2: Int, notice: Int): SpannableStringBuilder {
            val sb = SpannableStringBuilder()
            if (!stamp.isNullOrEmpty()) {
                appendColored(sb, "$stamp · ", ink2, bold = false)
            }
            appendColored(sb, "打开 App 更新", notice, bold = true)
            return sb
        }

        private fun appendColored(sb: SpannableStringBuilder, text: String, color: Int, bold: Boolean) {
            val start = sb.length
            sb.append(text)
            val end = sb.length
            sb.setSpan(ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (bold) {
                sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        private fun withAlpha(color: Int, factor: Float): Int {
            val alpha = (Color.alpha(color) * factor).toInt().coerceIn(0, 255)
            return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
        }

        private fun launchPendingIntent(context: Context, requestCode: Int, route: String): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                if (route.isNotEmpty()) putExtra(EXTRA_OPEN_ROUTE, route)
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
