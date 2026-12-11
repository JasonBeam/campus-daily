//
//  CampusWidgetPalette.swift
//  XiaoRiChang
//
//  Created by @Zach677 on 2026/11/03.
//

import SwiftUI
import Core

/// The widget's colours, which has no asset catalog: 暖橙 is its own apricot face (the app's accent,
/// accentText and red, warmer greys), 清爽 is `ClearPalette`. Red is the same in both.
struct CampusWidgetPalette: Sendable {
    let group, ink, ink2, ink3, separator, accent, accentText, redLarge: Color
    /// The electricity bar's track, and its track when the electricity is low.
    let track, lowTrack: Color
    /// 「登录过期了」.
    let notice: Color
    /// creditcard and bolt.
    let icon: Color
    /// The two numbers: rounded in 暖橙.
    let numberDesign: Font.Design

    private static func dynamic(_ light: (CGFloat, CGFloat, CGFloat, CGFloat), _ dark: (CGFloat, CGFloat, CGFloat, CGFloat)) -> Color {
        Color(UIColor { traits in
            let c = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(red:c.0, green:c.1, blue:c.2, alpha:c.3)
        })
    }
    /// `rgb` as 0xRRGGBB.
    private static func hex(_ light: UInt32, _ lightAlpha: CGFloat = 1, dark: UInt32, _ darkAlpha: CGFloat = 1) -> Color {
        func part(_ rgb: UInt32, _ shift: UInt32) -> CGFloat { CGFloat((rgb >> shift) & 0xFF) / 255 }
        return dynamic((part(light, 16), part(light, 8), part(light, 0), lightAlpha),
                       (part(dark, 16), part(dark, 8), part(dark, 0), darkAlpha))
    }
    private static let warmAccent = hex(0xD9500A, dark:0xFF7A2E)
    private static let warmAccentText = hex(0xC2470A, dark:0xFF8A45)
    private static let warmRed = hex(0xD92D20, dark:0xFF453A)
    private static let red = hex(0xE5332A, dark:0xFF453A)

    /// 暖橙 solid widget face: warm paper light / matte charcoal dark, orange reserved for the two
    /// SF Symbols (`icon`), subtle hairline separator, high-contrast numbers and >= 4.7:1 notice text.
    static let warm = CampusWidgetPalette(
        group:hex(0xF7F5F2, dark:0x1A1A1D),
        ink:hex(0x151517, dark:0xF5F5F7),
        ink2:hex(0x66666B, dark:0x9A9AA2),
        ink3:hex(0x96969C, dark:0x6C6C74),
        separator:hex(0x000000, 0.08, dark:0xFFFFFF, 0.11),
        accent:warmAccent, accentText:warmAccentText, redLarge:warmRed,
        track:hex(0xD9500A, 0.16, dark:0xFF7A2E, 0.22),
        lowTrack:hex(0xD92D20, 0.16, dark:0xFF453A, 0.16),
        notice:warmAccentText, icon:warmAccent, numberDesign:.rounded)

    static let clear = CampusWidgetPalette(
        group:ClearPalette.group, ink:ClearPalette.ink, ink2:ClearPalette.ink2, ink3:ClearPalette.ink3,
        separator:ClearPalette.separator, accent:ClearPalette.accent, accentText:ClearPalette.accentText,
        redLarge:red, track:ClearPalette.accent.opacity(0.16), lowTrack:red.opacity(0.16),
        notice:ClearPalette.notice, icon:ClearPalette.accentText, numberDesign:.default)

    static func of(_ theme: AppTheme) -> CampusWidgetPalette { theme == .clear ? .clear : .warm }
}
