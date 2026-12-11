//
//  WidgetPreview.swift
//  XiaoRiChang
//
//  Created by @Zach677 on 2026/11/01.
//

#if DEBUG
import SwiftUI
import WidgetKit
import Core

/// campusdaily://demo/widget-preview[/2|/3|/4|/<face>] — draws the 「校日常」 widget views in the app at home-screen
/// sizes (small 170×170, medium 364×170, corner 22, 16pt margins), because widgets can't be
/// captured from the simulator CLI. Same view code as the widget; follows the system appearance.
struct WidgetPreview: View {
    @Environment(\.appTheme) private var appTheme
    struct Page: Identifiable { let number: Int; var id: Int { number } }
    /// Page 1, 2, 3, 4 or named face (`faces`), nil when the URL is not a widget preview.
    static func handle(_ url: URL) -> Page? {
        let parts = Array(url.pathComponents.dropFirst())
        guard url.scheme == "campusdaily", url.host == "demo", parts.first == "widget-preview" else { return nil }
        let number = parts.count > 1 ? Int(parts[1]) ?? faces.firstIndex(of:parts[1]).map { $0 + 5 } ?? 1 : 1
        return Page(number:(1...(4 + faces.count)).contains(number) ? number : 1)
    }
    /// Named pages (pages 5…): legacy faces plus liquid glass & warm solid verification boards (max 3 rows per page).
    static let faces = [
        "normal", "low", "never", "loading", "stale", "expired",
        "glass-light", "glass-dark", "glass-busy", "glass-busy-stale",
        "glass-states", "glass-states-2", "glass-big", "glass-accented",
        "solid-1", "solid-2", "solid-3", "solid-4"
    ]
    var page = 1
    @Environment(\.colorScheme) private var scheme

    private enum Wallpaper {
        case neutral, light, dark, busy, accentedGlass
    }

    private var wallpaper: Wallpaper {
        guard page >= 5 else { return .neutral }
        switch Self.faces[page - 5] {
        case "glass-light": return .light
        case "glass-dark": return .dark
        case "glass-busy", "glass-busy-stale", "glass-states", "glass-states-2", "glass-big": return .busy
        case "glass-accented": return .accentedGlass
        default: return .neutral
        }
    }

    /// Today at `hour:minute`, or a little before now when that is still to come.
    private func today(_ hour: Int, _ minute: Int, else minutesAgo: Double) -> Date {
        let now = Date()
        let time = Calendar.current.date(bySettingHour:hour, minute:minute, second:0, of:now) ?? now
        return time < now ? time : now.addingTimeInterval(-minutesAgo * 60)
    }
    private var updated: Date { today(10, 32, else:5) }
    private var staleTime: Date { today(8, 10, else:150) }
    /// 22:10 yesterday / 22:10 two days ago, for the footers that must name the day.
    private func daysAgo(_ days: Int) -> Date {
        let day = Calendar.current.date(byAdding:.day, value:-days, to:Date()) ?? Date()
        return Calendar.current.date(bySettingHour:22, minute:10, second:0, of:day) ?? day
    }
    private func model(_ state: WidgetFreshness = .fresh, power: String? = "42.6", card: String? = "86.50", extras: Bool = false,
                       dailyAverage: String? = nil, powerBalance: String? = nil, at time: Date? = nil,
                       omitUpdated: Bool = false) -> CampusWidgetModel {
        let avg = dailyAverage.flatMap { Decimal(string:$0) } ?? (extras ? Decimal(string:"5.1") : nil)
        let money = powerBalance.flatMap { Decimal(string:$0) } ?? (extras ? Decimal(string:"23.40") : nil)
        return CampusWidgetModel(state:state, remainingKWh:power.flatMap { Decimal(string:$0) },
                                 balance:card.flatMap { Decimal(string:$0) },
                                 dailyAverageKWh:avg, powerBalance:money,
                                 updated:omitUpdated ? nil : (time ?? (state == .stale ? staleTime : updated)))
    }
    /// Signed in, nothing read yet.
    private var firstRead: CampusWidgetModel { CampusWidgetModel(state:.fresh) }
    /// 6.8 度 left, 电费余额 ¥3.40.
    private var lowModel: CampusWidgetModel {
        model(power:"6.8", extras:true, powerBalance:"3.40", at:today(22, 10, else:5))
    }
    /// Large-number stress test: 182.5 度 / ¥1,286.50.
    private var bigModel: CampusWidgetModel {
        model(power:"182.5", card:"1286.50", dailyAverage:"12.5", powerBalance:"1286.50", at:today(22, 10, else:5))
    }

    var body: some View {
        VStack(spacing:12) {
            switch page {
            case 1:
                HStack(spacing:24) {
                    tile(model(extras:true), caption:"正常 · 有日均")
                    tile(model(.stale), caption:"没存密码 · 过期")
                }
                HStack(spacing:24) {
                    tile(model(.expired), caption:"登录过期了")
                    tile(.never, caption:"从没登录")
                }
                tile(model(extras:true), medium:true, caption:"中号 · 正常")
                tile(model(.stale, extras:true), medium:true, caption:"中号 · 没存密码 · 过期")
            case 2:
                tile(model(.expired, extras:true), medium:true, caption:"中号 · 登录过期了")
                tile(.never, medium:true, caption:"中号 · 从没登录")
                HStack(spacing:24) {
                    tile(model(power:"4.8"), caption:"电量低（只有电量变红）")
                    tile(model(.stale, power:"4.8", card:"12.30"), caption:"过期 · 都低")
                }
            case 4:
                HStack(spacing:24) {
                    tile(model(.stale, at:daysAgo(1)), caption:"过期 · 昨天")
                    tile(model(.stale, at:daysAgo(2)), caption:"过期 · 更早")
                }
                tile(model(.stale, extras:true, at:daysAgo(1)), medium:true, caption:"中号 · 过期 · 昨天")
                tile(model(extras:true, at:daysAgo(2)), medium:true, caption:"中号 · 存了密码 · 更早")
            case 5...:
                face(Self.faces[page - 5])
            default:
                HStack(spacing:24) {
                    tile(firstRead, caption:"登录了 · 还没数据")
                    tile(model(.expired, power:"4.8", card:"12.30"), caption:"登录过期 · 电量低 · 只留校园卡")
                }
                tile(firstRead, medium:true, caption:"中号 · 登录了 · 还没数据")
                tile(model(), medium:true, caption:"中号 · 没有每天约用和电费余额")
            }
        }
        .padding(.top,60)
        .frame(maxWidth:.infinity, maxHeight:.infinity, alignment:.top)
        .background(wallpaperBackdrop.ignoresSafeArea())
    }

    @ViewBuilder
    private var wallpaperBackdrop: some View {
        switch wallpaper {
        case .neutral:
            scheme == .dark ? Color(red:0.13, green:0.16, blue:0.20) : Color(red:0.80, green:0.84, blue:0.88)
        case .light:
            LinearGradient(
                colors:[Color(red:0.82, green:0.91, blue:0.98), Color(red:0.96, green:0.93, blue:0.88), Color(red:0.86, green:0.93, blue:0.90)],
                startPoint:.topLeading, endPoint:.bottomTrailing
            )
        case .dark:
            LinearGradient(
                colors:[Color(red:0.06, green:0.09, blue:0.18), Color(red:0.12, green:0.10, blue:0.24), Color(red:0.05, green:0.14, blue:0.19)],
                startPoint:.topLeading, endPoint:.bottomTrailing
            )
        case .busy:
            ZStack {
                LinearGradient(
                    colors:[Color(red:0.10, green:0.42, blue:0.78), Color(red:0.92, green:0.42, blue:0.20), Color(red:0.18, green:0.22, blue:0.32)],
                    startPoint:.topLeading, endPoint:.bottomTrailing
                )
                Circle().fill(Color.white.opacity(0.65)).frame(width:240, height:240).offset(x:-90, y:-220)
                Circle().fill(Color(red:0.86, green:0.18, blue:0.16).opacity(0.80)).frame(width:260, height:260).offset(x:100, y:-40)
                Circle().fill(Color(red:0.98, green:0.82, blue:0.28).opacity(0.75)).frame(width:220, height:220).offset(x:-70, y:160)
                Circle().fill(Color(red:0.08, green:0.12, blue:0.18).opacity(0.72)).frame(width:280, height:280).offset(x:90, y:240)
            }
        case .accentedGlass:
            LinearGradient(
                colors:[Color(red:0.14, green:0.18, blue:0.24), Color(red:0.22, green:0.20, blue:0.28)],
                startPoint:.top, endPoint:.bottom
            )
        }
    }

    @ViewBuilder private func face(_ name: String) -> some View {
        switch name {
        case "low":
            HStack(spacing:24) { tile(lowModel, caption:"电快用完"); tile(model(), caption:"平常") }
            tile(lowModel, medium:true, caption:"中号 · 电快用完")
        case "never":
            HStack(spacing:24) { tile(.never, caption:"没登录"); tile(firstRead, caption:"登录了 · 还没数据") }
            tile(.never, medium:true, caption:"中号 · 没登录")
        case "loading":
            HStack(spacing:24) { tile(.placeholderFace, caption:"读取中"); tile(model(), caption:"平常") }
            tile(.placeholderFace, medium:true, caption:"中号 · 读取中")
        case "stale":
            HStack(spacing:24) {
                tile(model(.stale, at:daysAgo(1)), caption:"旧数")
                tile(model(.expired), caption:"登录过期")
            }
            tile(model(.stale, extras:true, at:daysAgo(1)), medium:true, caption:"中号 · 旧数")
        case "expired":
            HStack(spacing:24) { tile(model(.expired), caption:"登录过期"); tile(model(.expired, power:"4.8"), caption:"登录过期 · 电量低") }
            tile(model(.expired, extras:true), medium:true, caption:"中号 · 登录过期")

        case "glass-light":
            HStack(spacing:20) {
                glassTile(model(at:today(22, 10, else:5)), caption:"液态玻璃 · 亮壁纸 · 正常")
                glassTile(lowModel, caption:"液态玻璃 · 亮壁纸 · 低电")
            }
            glassTile(model(extras:true, at:today(22, 10, else:5)), medium:true, caption:"中号 · 液态玻璃 · 亮壁纸 · 正常")
            glassTile(lowModel, medium:true, caption:"中号 · 液态玻璃 · 亮壁纸 · 低电")

        case "glass-dark":
            HStack(spacing:20) {
                glassTile(model(at:today(22, 10, else:5)), caption:"液态玻璃 · 暗壁纸 · 正常")
                glassTile(lowModel, caption:"液态玻璃 · 暗壁纸 · 低电")
            }
            glassTile(model(extras:true, at:today(22, 10, else:5)), medium:true, caption:"中号 · 液态玻璃 · 暗壁纸 · 正常")
            glassTile(lowModel, medium:true, caption:"中号 · 液态玻璃 · 暗壁纸 · 低电")

        case "glass-busy":
            HStack(spacing:20) {
                glassTile(model(at:today(22, 10, else:5)), caption:"液态玻璃 · 花壁纸 · 正常")
                glassTile(lowModel, caption:"液态玻璃 · 花壁纸 · 低电")
            }
            glassTile(model(extras:true, at:today(22, 10, else:5)), medium:true, caption:"中号 · 液态玻璃 · 花壁纸 · 正常")
            glassTile(lowModel, medium:true, caption:"中号 · 液态玻璃 · 花壁纸 · 低电")

        case "glass-busy-stale":
            HStack(spacing:20) {
                glassTile(model(.stale, at:daysAgo(1)), caption:"液态玻璃 · 旧数")
                glassTile(model(.stale, power:"6.8", at:daysAgo(1)), caption:"液态玻璃 · 旧数+低电")
            }
            glassTile(model(.stale, extras:true, at:daysAgo(1)), medium:true, caption:"中号 · 液态玻璃 · 旧数(有辅助)")
            glassTile(model(.stale, at:daysAgo(1)), medium:true, caption:"中号 · 液态玻璃 · 旧数(无辅助)")

        case "glass-states":
            HStack(spacing:20) {
                glassTile(model(.expired, power:"6.8"), caption:"液态玻璃 · 登录过期")
                glassTile(.never, caption:"液态玻璃 · 未登录")
            }
            glassTile(model(.expired, power:"6.8", extras:true), medium:true, caption:"中号 · 液态玻璃 · 登录过期")
            glassTile(.never, medium:true, caption:"中号 · 液态玻璃 · 未登录")

        case "glass-states-2":
            HStack(spacing:20) {
                glassTile(firstRead, caption:"液态玻璃 · 待首读")
                glassTile(.placeholderFace, caption:"液态玻璃 · 占位遮罩")
            }
            glassTile(firstRead, medium:true, caption:"中号 · 液态玻璃 · 待首读")
            glassTile(.placeholderFace, medium:true, caption:"中号 · 液态玻璃 · 占位遮罩")

        case "glass-big":
            HStack(spacing:20) {
                glassTile(bigModel, caption:"大数 · 182.5 / ¥1,286.50")
                glassTile(model(power:nil, card:"86.50"), caption:"缺电量 · 隐度")
            }
            glassTile(bigModel, medium:true, caption:"中号 · 大数压力 · 顶栏对齐")
            glassTile(model(dailyAverage:"5.1", powerBalance:nil, at:today(22, 10, else:5)), medium:true, caption:"中号 · 仅日均 · 无孤点")

        case "glass-accented":
            HStack(spacing:20) {
                glassTile(model(at:today(22, 10, else:5)), renderingMode:.accented, caption:"系统透明/着色 · 零阴影 · 正常")
                glassTile(lowModel, renderingMode:.accented, caption:"系统透明/着色 · 零阴影 · 低电")
            }
            glassTile(lowModel, medium:true, renderingMode:.accented, caption:"中号 · 系统透明/着色 · 低电")
            glassTile(model(.expired, extras:true), medium:true, renderingMode:.accented, caption:"中号 · 系统透明/着色 · 过期")

        case "solid-1":
            HStack(spacing:20) {
                solidTile(model(at:today(22, 10, else:5)), caption:"暖橙新版 · 正常")
                solidTile(lowModel, caption:"暖橙新版 · 低电")
            }
            solidTile(model(extras:true, at:today(22, 10, else:5)), medium:true, caption:"中号 · 暖橙新版 · 正常")
            solidTile(lowModel, medium:true, caption:"中号 · 暖橙新版 · 低电")

        case "solid-2":
            HStack(spacing:20) {
                solidTile(model(.stale, at:daysAgo(1)), caption:"暖橙新版 · 旧数")
                solidTile(model(.expired, power:"6.8"), caption:"暖橙新版 · 登录过期")
            }
            solidTile(model(.stale, extras:true, at:daysAgo(1)), medium:true, caption:"中号 · 暖橙新版 · 旧数")
            solidTile(model(.expired, power:"6.8", extras:true), medium:true, caption:"中号 · 暖橙新版 · 登录过期")

        case "solid-3":
            HStack(spacing:20) {
                solidTile(.never, caption:"暖橙新版 · 未登录")
                solidTile(firstRead, caption:"暖橙新版 · 待首读")
            }
            solidTile(.never, medium:true, caption:"中号 · 暖橙新版 · 未登录")
            solidTile(firstRead, medium:true, caption:"中号 · 暖橙新版 · 待首读")

        case "solid-4":
            HStack(spacing:20) {
                solidTile(.placeholderFace, caption:"暖橙新版 · 占位")
                solidTile(bigModel, caption:"暖橙新版 · 大数")
            }
            solidTile(.placeholderFace, medium:true, caption:"中号 · 暖橙新版 · 占位")
            solidTile(bigModel, medium:true, caption:"中号 · 暖橙新版 · 大数")

        default:
            HStack(spacing:24) { tile(model(), caption:"平常"); tile(model(power:"182.5"), caption:"电量满格") }
            tile(model(extras:true, at:today(22, 10, else:5)), medium:true, caption:"中号 · 平常")
        }
    }

    private func captionColor() -> Color {
        switch wallpaper {
        case .light: return Color.black.opacity(0.65)
        case .dark, .busy, .accentedGlass: return Color.white.opacity(0.88)
        case .neutral: return scheme == .dark ? Color.white.opacity(0.8) : Color.black.opacity(0.6)
        }
    }

    private func glassTile(_ model: CampusWidgetModel, medium: Bool = false,
                           renderingMode: WidgetRenderingMode = .fullColor, caption: String) -> some View {
        let isAccented = renderingMode != .fullColor
        let rimColor: Color = isAccented
            ? Color.white.opacity(0.26)
            : (scheme == .dark ? Color.white.opacity(0.18) : Color.white.opacity(0.55))
        return VStack(spacing:4) {
            CampusBalanceWidgetFace(model:model, medium:medium, surface:.liquidGlass, renderingModeOverride:renderingMode)
                .redacted(reason:model.placeholder ? .placeholder : [])
                .padding(16)
                .frame(width:medium ? 364 : 170, height:170)
                .background {
                    if isAccented {
                        RoundedRectangle(cornerRadius:22, style:.continuous)
                            .fill(Color.white.opacity(0.14))
                            .overlay(RoundedRectangle(cornerRadius:22, style:.continuous).stroke(rimColor, lineWidth:0.8))
                    } else {
                        RoundedRectangle(cornerRadius:22, style:.continuous)
                            .fill(.ultraThinMaterial)
                            .overlay(RoundedRectangle(cornerRadius:22, style:.continuous).stroke(rimColor, lineWidth:0.75))
                    }
                }
                .environment(\.colorScheme, isAccented ? .dark : scheme)
            Text(caption).font(.system(size:10.5, weight:.medium)).foregroundStyle(captionColor())
        }
    }

    private func solidTile(_ model: CampusWidgetModel, medium: Bool = false, caption: String) -> some View {
        VStack(spacing:4) {
            CampusBalanceWidgetFace(model:model, medium:medium, surface:.warmSolid)
                .redacted(reason:model.placeholder ? .placeholder : [])
                .padding(16)
                .frame(width:medium ? 364 : 170, height:170)
                .background(CampusWidgetPalette.warm.group, in:RoundedRectangle(cornerRadius:22, style:.continuous))
            Text(caption).font(.system(size:10.5, weight:.medium)).foregroundStyle(captionColor())
        }
    }

    private func tile(_ model: CampusWidgetModel, medium: Bool = false, caption: String) -> some View {
        VStack(spacing:4) {
            CampusWidgetFace(model:model, medium:medium, theme:appTheme)
                .redacted(reason:model.placeholder ? .placeholder : [])
                .padding(16)
                .frame(width:medium ? 364 : 170, height:170)
                .background(ClearScriptsFace.draws(model, medium:medium, theme:appTheme) ? ClearScriptsFace.paper
                                : CampusWidgetPalette.of(appTheme).group, in:RoundedRectangle(cornerRadius:22, style:.continuous))
            Text(caption).font(.system(size:11, weight:.medium)).foregroundStyle(captionColor())
        }
    }
}
#endif
