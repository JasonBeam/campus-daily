//
//  WarmWidgetFace.swift
//  XiaoRiChang
//
//  Created by @Zach677 on 2026/11/20.
//

import SwiftUI
import Core

/// 暖橙's solid widget face (`CampusWidgetFace` whenever the theme isn't 清爽).
/// Thin wrapper delegating to `CampusBalanceWidgetFace(surface: .warmSolid)` on
/// `CampusWidgetPalette.warm` (warm paper light / matte charcoal dark, zero shadow,
/// hairline footer in medium). Without the container background, like `CampusWidgetFace`.
struct WarmWidgetFace: View {
    typealias Content = CampusBalanceWidgetFace.Content
    typealias Level = CampusBalanceWidgetFace.Level

    let model: CampusWidgetModel
    var medium = false

    static func signedOutFont(_ size: CGFloat) -> Font {
        CampusBalanceWidgetFace.signedOutFont(size)
    }

    var body: some View {
        CampusBalanceWidgetFace(model:model, medium:medium, surface:.warmSolid)
    }
}
