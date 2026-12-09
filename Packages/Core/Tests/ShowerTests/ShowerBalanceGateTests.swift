//
//  ShowerBalanceGateTests.swift
//  XiaoRiChang
//
//  Created by @Zach677 on 2026/11/20.
//

import XCTest
@testable import Core

/// 开始洗澡 requires a fresh, positive balance unless debt is allowed on this phone. Unknown,
/// stale and future-dated reads fail closed; which reads count is `CardBalanceReadTests`.
final class ShowerBalanceGateTests: XCTestCase {
    private let afterLaunch = Date(timeIntervalSince1970: 1_800_000_030)

    private func balance(_ fen: Int) -> ShowerBalance { ShowerBalance(amount: Money(fen: fen), readAt: afterLaunch) }

    // MARK: blocks

    func testMinusFiftyFenBlocks() {
        XCTAssertTrue(ShowerBalanceGate.blocks(balance(-50), allowsDebt: false))
        XCTAssertTrue(ShowerBalanceGate.blocks(ShowerBalance(amount: Money(yuanString: "-0.50")!, readAt: afterLaunch), allowsDebt: false),
                      "−0.5 as the school writes it")
        XCTAssertTrue(ShowerBalanceGate.blocks(balance(-1), allowsDebt: false), "one fen below zero")
    }

    func testAllowedDebtLetsMinusFiftyFenStart() {
        XCTAssertFalse(ShowerBalanceGate.blocks(balance(-50), allowsDebt: true))
        XCTAssertFalse(ShowerBalanceGate.blocks(nil, allowsDebt: true))
    }

    func testZeroAndUnknownBlock() {
        XCTAssertTrue(ShowerBalanceGate.blocks(balance(0), allowsDebt: false))
        XCTAssertTrue(ShowerBalanceGate.blocks(nil, allowsDebt: false))
        XCTAssertFalse(ShowerBalanceGate.blocksButton(nil, allowsDebt:false), "an unknown balance is not shown as debt")
    }

    func testCurrentPositiveBalanceDoesNotBlock() {
        let now = afterLaunch.addingTimeInterval(ShowerBalanceGate.maximumAge)
        XCTAssertFalse(ShowerBalanceGate.blocks(balance(1), allowsDebt: false, now:now))
        XCTAssertFalse(ShowerBalanceGate.blocks(balance(8650), allowsDebt: false, now:now))
    }

    func testStaleAndFutureReadsBlock() {
        let stale = afterLaunch.addingTimeInterval(ShowerBalanceGate.maximumAge + 0.01)
        XCTAssertTrue(ShowerBalanceGate.blocks(balance(1), allowsDebt:false, now:stale))
        XCTAssertTrue(ShowerBalanceGate.blocks(balance(1), allowsDebt:false, now:afterLaunch.addingTimeInterval(-0.01)))
    }
}
