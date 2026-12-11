//
//  CampusBalanceWidgetFace.swift
//  XiaoRiChang
//
//  Created by @Zach677 on 2026/12/11.
//

import SwiftUI
import WidgetKit
import Core

/// Open frameless balance widget face shared by the native liquid glass widget
/// (`.liquidGlass`, dynamic light/dark semantic ink over system blurred glass, zero drop shadow)
/// and the redesigned 暖橙 solid / fallback widget (`.warmSolid`, zero drop shadow).
/// Medium widgets use a 0.5pt hairline footer divider that hides automatically when no footer exists.
struct CampusBalanceWidgetFace: View {
    enum Surface: Equatable, Sendable {
        case liquidGlass
        case warmSolid
    }

    enum Content: Equatable, Sendable {
        case signedOut
        case firstRead
        case cardOnly
        case numbers

        static func of(_ model: CampusWidgetModel, medium: Bool) -> Content {
            if model.state == .never { return .signedOut }
            if model.waitingForFirstRead { return .firstRead }
            if !medium && model.state == .expired { return .cardOnly }
            return .numbers
        }
    }

    enum Level: Equatable, Sendable {
        case normal
        case low
        case expired

        static func of(_ model: CampusWidgetModel) -> Level {
            model.state == .expired ? .expired : model.powerLow ? .low : .normal
        }
    }

    struct SecondaryPart: Equatable, Sendable {
        let label: String
        let value: String
        let suffix: String
    }

    struct Palette: Sendable {
        let ink: Color
        let ink2: Color
        let ink3: Color
        let icon: Color
        let hairline: Color
        let warn: Color
        let notice: Color

        static func resolve(surface: Surface, renderingMode: WidgetRenderingMode, colorScheme: ColorScheme = .light) -> Palette {
            if renderingMode != .fullColor {
                return Palette(
                    ink:Color.primary,
                    ink2:Color.primary.opacity(0.76),
                    ink3:Color.primary.opacity(0.50),
                    icon:Color.primary.opacity(0.84),
                    hairline:Color.primary.opacity(0.22),
                    warn:Color.primary,
                    notice:Color.primary
                )
            }
            switch surface {
            case .warmSolid:
                let p = CampusWidgetPalette.warm
                return Palette(
                    ink:p.ink,
                    ink2:p.ink2,
                    ink3:p.ink3,
                    icon:p.icon,
                    hairline:p.separator,
                    warn:p.redLarge,
                    notice:p.notice
                )
            case .liquidGlass:
                let dark = colorScheme == .dark
                let warnColor = dark
                    ? Color(red:1.0, green:0x45 / 255.0, blue:0x3A / 255.0)
                    : Color(red:0xC8 / 255.0, green:0x1E / 255.0, blue:0x1E / 255.0)
                return Palette(
                    ink:Color.primary,
                    ink2:Color.primary.opacity(dark ? 0.74 : 0.68),
                    ink3:Color.primary.opacity(dark ? 0.50 : 0.46),
                    icon:Color.primary.opacity(dark ? 0.78 : 0.72),
                    hairline:Color.primary.opacity(dark ? 0.16 : 0.12),
                    warn:warnColor,
                    notice:Color.primary
                )
            }
        }
    }

    let model: CampusWidgetModel
    var medium = false
    var surface: Surface = .warmSolid
    /// Optional override for DEBUG previews and unit tests where `@Environment(\.widgetRenderingMode)`
    /// cannot be injected directly by WidgetKit.
    var renderingModeOverride: WidgetRenderingMode?

    @Environment(\.widgetRenderingMode) private var environmentRenderingMode
    @Environment(\.colorScheme) private var colorScheme

    var effectiveRenderingMode: WidgetRenderingMode {
        renderingModeOverride ?? environmentRenderingMode
    }

    var colors: Palette {
        Palette.resolve(surface:surface, renderingMode:effectiveRenderingMode, colorScheme:colorScheme)
    }

    var level: Level { Level.of(model) }
    var expired: Bool { model.state == .expired }
    var isLiquidGlass: Bool { surface == .liquidGlass }

    /// All surfaces and rendering modes render strictly with zero drop shadows.
    nonisolated static func drawsDropShadow(surface: Surface, renderingMode: WidgetRenderingMode) -> Bool {
        false
    }

    /// Falls back to `.warmSolid` whenever the liquid glass descriptor hook is compiled out
    /// or unavailable at runtime.
    nonisolated static func resolvedSurface(requested: Surface, hookActive: Bool) -> Surface {
        (requested == .liquidGlass && !hookActive) ? .warmSolid : requested
    }

    /// PingFang SC Semibold so Chinese signed-out copy keeps its intended visual weight.
    static func signedOutFont(_ size: CGFloat) -> Font {
        .custom("PingFangSC-Semibold", fixedSize:size)
    }

    /// Small `fresh` top-right stamp: today's clock, 「昨天」, or 「10月29日」.
    static func smallFreshStamp(updated: Date?, now: Date, calendar: Calendar = .current) -> String? {
        updated.map { UpdateTimeText.dayOrClock($0, now:now, calendar:calendar) }
    }

    /// Medium bottom-left secondary metadata parts using compact labels (leaves `CampusFormat.dailyAverageLabel` untouched).
    static func secondaryParts(dailyAverageKWh: Decimal?, powerBalance: Decimal?) -> [SecondaryPart] {
        var parts: [SecondaryPart] = []
        if let average = dailyAverageKWh {
            parts.append(SecondaryPart(label:"日均", value:CampusFormat.kwh(average), suffix:" 度"))
        }
        if let money = powerBalance {
            parts.append(SecondaryPart(label:"电费", value:CampusFormat.yuan(money), suffix:""))
        }
        return parts
    }

    /// Medium 0.5pt hairline divider is shown only when the bottom footer has content.
    /// Hidden for `never`, `waitingForFirstRead`, and `fresh` with both secondary metadata and timestamp absent.
    static func showsMediumHairline(_ model: CampusWidgetModel) -> Bool {
        guard Content.of(model, medium:true) == .numbers else { return false }
        switch model.state {
        case .expired, .stale:
            return true
        case .fresh:
            let hasSecondary = !secondaryParts(dailyAverageKWh:model.dailyAverageKWh, powerBalance:model.powerBalance).isEmpty
            return hasSecondary || model.updatedText != nil
        case .never:
            return false
        }
    }

    var body: some View {
        let content = Content.of(model, medium:medium)
        Group {
            switch content {
            case .signedOut: signedOut
            case .firstRead: firstRead
            case .cardOnly: smallExpired
            case .numbers: if medium { mediumBody } else { smallBody }
            }
        }
        .frame(maxWidth:.infinity, maxHeight:.infinity, alignment:.topLeading)
        .typesettingLanguage(Locale.Language(identifier:"zh-Hans"))
        .accessibilityElement(children:.ignore)
        .accessibilityLabel(model.accessibilityLabel(medium:medium, liquidGlass:isLiquidGlass, firstReadSubtitle:true))
    }
}
