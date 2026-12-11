//
//  WarmWidgetFaceTests.swift
//  XiaoRiChang
//
//  Created by @Zach677 on 2026/11/20.
//

import SwiftUI
import UIKit
import WidgetKit
import XCTest
import Core
@testable import XiaoRiChang

/// 暖橙's solid widget face (`WarmWidgetFace`): warm paper light / matte charcoal dark palette,
/// orange reserved for the two SF Symbols, subtle hairline separator, zero drop shadow, and red
/// for low electricity only.
final class WarmWidgetFaceTests: XCTestCase {
    private func rgba(_ color: Color, dark: Bool = false) -> [Int] {
        let resolved = UIColor(color).resolvedColor(with:UITraitCollection(userInterfaceStyle:dark ? .dark : .light))
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        resolved.getRed(&r, green:&g, blue:&b, alpha:&a)
        return [r, g, b, a].map { Int(($0 * 255).rounded()) }
    }
    private func hex(_ value: UInt32, alpha: Double = 1) -> [Int] {
        [Int(value >> 16 & 0xFF), Int(value >> 8 & 0xFF), Int(value & 0xFF), Int((alpha * 255).rounded())]
    }
    private func model(_ state: WidgetFreshness = .fresh, power: String? = "42.6", card: String? = "86.50") -> CampusWidgetModel {
        CampusWidgetModel(state:state, remainingKWh:power.flatMap { Decimal(string:$0) }, balance:card.flatMap { Decimal(string:$0) })
    }

    // MARK: Palette

    func testWarmUsesRedesignedSolidPalette() {
        let p = CampusWidgetPalette.of(.warm)
        XCTAssertEqual(rgba(p.group), hex(0xF7F5F2))
        XCTAssertEqual(rgba(p.group, dark:true), hex(0x1A1A1D))
        XCTAssertEqual(rgba(p.ink), hex(0x151517))
        XCTAssertEqual(rgba(p.ink, dark:true), hex(0xF5F5F7))
        XCTAssertEqual(rgba(p.ink2), hex(0x66666B))
        XCTAssertEqual(rgba(p.ink2, dark:true), hex(0x9A9AA2))
        XCTAssertEqual(rgba(p.ink3), hex(0x96969C))
        XCTAssertEqual(rgba(p.ink3, dark:true), hex(0x6C6C74))
        XCTAssertEqual(rgba(p.separator), hex(0x000000, alpha:0.08))
        XCTAssertEqual(rgba(p.separator, dark:true), hex(0xFFFFFF, alpha:0.11))
        XCTAssertEqual(rgba(p.icon), hex(0xD9500A))
        XCTAssertEqual(rgba(p.icon, dark:true), hex(0xFF7A2E))
        XCTAssertEqual(rgba(p.redLarge), hex(0xD92D20))
        XCTAssertEqual(rgba(p.redLarge, dark:true), hex(0xFF453A))
        XCTAssertEqual(rgba(p.notice), hex(0xC2470A))
        XCTAssertEqual(rgba(p.notice, dark:true), hex(0xFF8A45))
        XCTAssertEqual(rgba(p.accentText), rgba(p.notice))
        XCTAssertEqual(rgba(p.accentText, dark:true), rgba(p.notice, dark:true))
    }

    func testClearKeepsItsPalette() {
        let p = CampusWidgetPalette.of(.clear)
        XCTAssertEqual(rgba(p.group), rgba(ClearPalette.group))
        XCTAssertEqual(rgba(p.ink2), rgba(ClearPalette.ink2))
        XCTAssertEqual(rgba(p.icon), rgba(ClearPalette.accentText))
    }

    // MARK: Which face

    func testWarmDrawsTheWarmFaceAndClearKeepsItsOwn() {
        XCTAssertTrue(CampusWidgetFace.drawsWarm(theme:.warm))
        XCTAssertFalse(CampusWidgetFace.drawsWarm(theme:.clear))
    }

    func testFaces() {
        XCTAssertEqual(WarmWidgetFace.Content.of(.never, medium:false), .signedOut)
        XCTAssertEqual(WarmWidgetFace.Content.of(.never, medium:true), .signedOut)
        XCTAssertEqual(WarmWidgetFace.Content.of(model(power:nil, card:nil), medium:false), .firstRead)
        XCTAssertEqual(WarmWidgetFace.Content.of(model(), medium:false), .numbers)
        XCTAssertEqual(WarmWidgetFace.Content.of(model(.stale), medium:false), .numbers)
        XCTAssertEqual(WarmWidgetFace.Content.of(model(.expired), medium:false), .cardOnly, "small expired: the card alone")
        XCTAssertEqual(WarmWidgetFace.Content.of(model(.expired), medium:true), .numbers)
        XCTAssertEqual(WarmWidgetFace.Content.of(.placeholderFace, medium:false), .numbers, "the grey bars keep the layout")
    }

    func testLevelLowAndExpiredAreMutuallyExclusive() {
        XCTAssertEqual(WarmWidgetFace.Level.of(model(power:"6.8")), .low)
        XCTAssertEqual(WarmWidgetFace.Level.of(model()), .normal)
        XCTAssertEqual(WarmWidgetFace.Level.of(model(.expired, power:"6.8")), .expired, "expired greys, never red")
    }

    /// How much ink a line of text puts on white, at 1×.
    @MainActor private func ink(_ text: Text) -> Int {
        let renderer = ImageRenderer(content:text.foregroundStyle(.black).frame(width:340, height:40).background(Color.white))
        renderer.scale = 1
        guard let image = renderer.cgImage,
              let ctx = CGContext(data:nil, width:image.width, height:image.height, bitsPerComponent:8, bytesPerRow:image.width * 4,
                                  space:CGColorSpaceCreateDeviceRGB(), bitmapInfo:CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return 0 }
        ctx.draw(image, in:CGRect(x:0, y:0, width:image.width, height:image.height))
        let px = ctx.data!.bindMemory(to:UInt8.self, capacity:image.width * image.height * 4)
        var sum = 0
        for i in 0..<(image.width * image.height) { sum += 765 - Int(px[i * 4]) - Int(px[i * 4 + 1]) - Int(px[i * 4 + 2]) }
        return sum / 255
    }

    /// The signed-out lines are PingFang SC Semibold: the system font's semibold falls back to a
    /// lighter Han weight, and the lines read as regular.
    @MainActor func testTheSignedOutLinesAreSemiboldInChinese() {
        let line = "登录后显示余额和电量"
        for size: CGFloat in [15.5, 17.5] {
            let face = ink(Text(line).font(WarmWidgetFace.signedOutFont(size)))
            let pingFangSemibold = ink(Text(line).font(.custom("PingFangSC-Semibold", fixedSize:size)))
            let systemSemibold = ink(Text(line).font(.system(size:size, weight:.semibold)))
            XCTAssertGreaterThan(pingFangSemibold, systemSemibold, "the system font's semibold is lighter in Chinese")
            XCTAssertEqual(face, pingFangSemibold, "\(size) pt")
        }
    }
}
