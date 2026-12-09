//
//  ShowerBalanceGate.swift
//  XiaoRiChang
//
//  Created by @Zach677 on 2026/11/20.
//

import Foundation

/// A start needs a current, positive campus-card balance. The button may still offer an online
/// re-check while the value is unknown or stale, but the start itself fails closed here.
public enum ShowerBalanceGate {
    public static let maximumAge: TimeInterval = 120

    /// True when a start must not reach the water controller's authorize request.
    public static func blocks(_ balance: ShowerBalance?, allowsDebt: Bool, now: Date = Date()) -> Bool {
        guard !allowsDebt else { return false }
        guard let balance, balance.amount > .zero else { return true }
        let age = now.timeIntervalSince(balance.readAt)
        return age < 0 || age > maximumAge
    }

    /// The persistent reason shown under the button. Unknown and stale values are handled by the
    /// online re-check when a start is attempted, rather than described as a debt.
    public static func blocksButton(_ balance: ShowerBalance?, allowsDebt: Bool) -> Bool {
        guard let balance, !allowsDebt else { return false }
        return balance.amount <= .zero
    }
}
