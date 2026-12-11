//
//  SharedWidgetKinds.swift
//  XiaoRiChang
//
//  Created by @Zach677 on 2026/12/11.
//

import Core

/// WidgetKit `kind` identifiers shared between the app (timeline reloads) and the widget extension.
enum SharedWidgetKinds {
    /// Original solid-background balance widget (暖橙 / 清爽).
    static let balances = SharedSnapshotStore.widgetKind
    /// Liquid glass Home Screen balance widget.
    static let glassBalances = "XiaoRiChangGlassBalances"
    /// Every balance widget kind to reload when the shared snapshot changes.
    static let allBalances: [String] = [balances, glassBalances]
}
