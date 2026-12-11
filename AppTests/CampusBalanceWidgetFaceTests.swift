//
//  CampusBalanceWidgetFaceTests.swift
//  XiaoRiChang
//
//  Created by @Zach677 on 2026/12/11.
//

import SwiftUI
import UIKit
import WidgetKit
import XCTest
import Core
@testable import XiaoRiChang

/// Liquid glass Home Screen widget and redesigned warm solid face (`CampusBalanceWidgetFace`):
/// widget kinds, hook fallback, zero drop shadows across every surface/mode, light/dark dynamic
/// semantic palette tokens, hairline visibility rules, compact secondary labels, VoiceOver labels,
/// and render smoke checks across all 7 states + large numbers / missing fields.
final class CampusBalanceWidgetFaceTests: XCTestCase {
    private func rgba(_ color: Color, dark: Bool = false) -> [Int] {
        let resolved = UIColor(color).resolvedColor(with:UITraitCollection(userInterfaceStyle:dark ? .dark : .light))
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        resolved.getRed(&r, green:&g, blue:&b, alpha:&a)
        return [r, g, b, a].map { Int(($0 * 255).rounded()) }
    }

    private func hex(_ value: UInt32, alpha: Double = 1) -> [Int] {
        [Int(value >> 16 & 0xFF), Int(value >> 8 & 0xFF), Int(value & 0xFF), Int((alpha * 255).rounded())]
    }

    private func date(_ year: Int, _ month: Int, _ day: Int, _ hour: Int, _ minute: Int) -> Date {
        var calendar = Calendar(identifier:.gregorian)
        calendar.timeZone = TimeZone(identifier:"Asia/Shanghai")!
        return calendar.date(from:DateComponents(year:year, month:month, day:day, hour:hour, minute:minute))!
    }

    private func model(
        _ state: WidgetFreshness = .fresh,
        power: String? = "42.6",
        card: String? = "86.50",
        dailyAverage: String? = "5.1",
        powerBalance: String? = "23.40",
        updated: Date? = nil,
        omitUpdated: Bool = false,
        now: Date? = nil
    ) -> CampusWidgetModel {
        let referenceNow = now ?? date(2026, 12, 11, 22, 15)
        let referenceUpdated: Date? = omitUpdated ? nil : (updated ?? date(2026, 12, 11, 22, 10))
        return CampusWidgetModel(
            state:state,
            remainingKWh:power.flatMap { Decimal(string:$0) },
            balance:card.flatMap { Decimal(string:$0) },
            dailyAverageKWh:dailyAverage.flatMap { Decimal(string:$0) },
            powerBalance:powerBalance.flatMap { Decimal(string:$0) },
            updated:referenceUpdated,
            now:referenceNow
        )
    }

    // MARK: - Kinds & Hook Fallback

    func testSharedWidgetKindsCoverBothBalanceWidgets() {
        XCTAssertEqual(SharedWidgetKinds.balances, SharedSnapshotStore.widgetKind)
        XCTAssertEqual(SharedWidgetKinds.glassBalances, "XiaoRiChangGlassBalances")
        XCTAssertEqual(SharedWidgetKinds.allBalances, [SharedSnapshotStore.widgetKind, "XiaoRiChangGlassBalances"])
    }

    func testHookInactiveFallsBackToWarmSolid() {
        XCTAssertEqual(CampusBalanceWidgetFace.resolvedSurface(requested:.liquidGlass, hookActive:true), .liquidGlass)
        XCTAssertEqual(CampusBalanceWidgetFace.resolvedSurface(requested:.liquidGlass, hookActive:false), .warmSolid)
        XCTAssertEqual(CampusBalanceWidgetFace.resolvedSurface(requested:.warmSolid, hookActive:true), .warmSolid)
        XCTAssertEqual(CampusBalanceWidgetFace.resolvedSurface(requested:.warmSolid, hookActive:false), .warmSolid)
    }

    // MARK: - Zero Drop Shadow & Dynamic Liquid Glass Palette

    @MainActor func testDropShadowDisabledAcrossEverySurfaceAndRenderingMode() {
        for surface in [CampusBalanceWidgetFace.Surface.liquidGlass, .warmSolid] {
            for mode in [WidgetRenderingMode.fullColor, .accented, .vibrant] {
                XCTAssertFalse(CampusBalanceWidgetFace.drawsDropShadow(surface:surface, renderingMode:mode))
            }
        }
    }

    func testLiquidGlassFullColorPaletteAdaptsToLightAndDarkSchemes() {
        let light = CampusBalanceWidgetFace.Palette.resolve(surface:.liquidGlass, renderingMode:.fullColor, colorScheme:.light)
        XCTAssertEqual(rgba(light.ink, dark:false), rgba(.primary, dark:false))
        XCTAssertEqual(rgba(light.ink2, dark:false), rgba(Color.primary.opacity(0.68), dark:false))
        XCTAssertEqual(rgba(light.ink3, dark:false), rgba(Color.primary.opacity(0.46), dark:false))
        XCTAssertEqual(rgba(light.icon, dark:false), rgba(Color.primary.opacity(0.72), dark:false))
        XCTAssertEqual(rgba(light.hairline, dark:false), rgba(Color.primary.opacity(0.12), dark:false))
        XCTAssertEqual(rgba(light.warn, dark:false), hex(0xC81E1E))
        XCTAssertEqual(rgba(light.notice, dark:false), rgba(.primary, dark:false))

        let dark = CampusBalanceWidgetFace.Palette.resolve(surface:.liquidGlass, renderingMode:.fullColor, colorScheme:.dark)
        XCTAssertEqual(rgba(dark.ink, dark:true), rgba(.primary, dark:true))
        XCTAssertEqual(rgba(dark.ink2, dark:true), rgba(Color.primary.opacity(0.74), dark:true))
        XCTAssertEqual(rgba(dark.ink3, dark:true), rgba(Color.primary.opacity(0.50), dark:true))
        XCTAssertEqual(rgba(dark.icon, dark:true), rgba(Color.primary.opacity(0.78), dark:true))
        XCTAssertEqual(rgba(dark.hairline, dark:true), rgba(Color.primary.opacity(0.16), dark:true))
        XCTAssertEqual(rgba(dark.warn, dark:true), hex(0xFF453A))
        XCTAssertEqual(rgba(dark.notice, dark:true), rgba(.primary, dark:true))
    }

    @MainActor func testAccentedAndVibrantUseMonochromeTokensAndHairlineAlpha() {
        for surface in [CampusBalanceWidgetFace.Surface.liquidGlass, .warmSolid] {
            for mode in [WidgetRenderingMode.accented, .vibrant] {
                let p = CampusBalanceWidgetFace.Palette.resolve(surface:surface, renderingMode:mode, colorScheme:.dark)
                XCTAssertEqual(rgba(p.ink, dark:true), rgba(.primary, dark:true))
                XCTAssertEqual(rgba(p.ink2, dark:true), rgba(Color.primary.opacity(0.76), dark:true))
                XCTAssertEqual(rgba(p.ink3, dark:true), rgba(Color.primary.opacity(0.50), dark:true))
                XCTAssertEqual(rgba(p.icon, dark:true), rgba(Color.primary.opacity(0.84), dark:true))
                XCTAssertEqual(rgba(p.hairline, dark:true), rgba(Color.primary.opacity(0.22), dark:true))
                XCTAssertEqual(rgba(p.warn, dark:true), rgba(.primary, dark:true))
                XCTAssertEqual(rgba(p.notice, dark:true), rgba(.primary, dark:true))
            }
        }
    }

    // MARK: - Hairline Visibility & Mutual Exclusion

    func testMediumHairlineVisibilityRules() {
        XCTAssertTrue(CampusBalanceWidgetFace.showsMediumHairline(model(.fresh)))
        XCTAssertTrue(CampusBalanceWidgetFace.showsMediumHairline(model(.fresh, dailyAverage:nil, powerBalance:nil)))
        XCTAssertTrue(CampusBalanceWidgetFace.showsMediumHairline(model(.fresh, dailyAverage:"5.1", powerBalance:nil, omitUpdated:true)))
        XCTAssertFalse(
            CampusBalanceWidgetFace.showsMediumHairline(model(.fresh, dailyAverage:nil, powerBalance:nil, omitUpdated:true)),
            "fresh with neither secondary metadata nor timestamp hides the hairline"
        )
        XCTAssertTrue(CampusBalanceWidgetFace.showsMediumHairline(model(.stale, dailyAverage:nil, powerBalance:nil, omitUpdated:true)))
        XCTAssertTrue(CampusBalanceWidgetFace.showsMediumHairline(model(.expired, dailyAverage:nil, powerBalance:nil, omitUpdated:true)))
        XCTAssertTrue(CampusBalanceWidgetFace.showsMediumHairline(.placeholderFace))
        XCTAssertFalse(CampusBalanceWidgetFace.showsMediumHairline(.never))
        XCTAssertFalse(CampusBalanceWidgetFace.showsMediumHairline(CampusWidgetModel(state:.fresh)))
    }

    func testExpiredNeverShowsLowPowerWarning() {
        let lowExpired = model(.expired, power:"6.8", card:"86.50")
        XCTAssertFalse(lowExpired.powerLow)
        XCTAssertEqual(CampusBalanceWidgetFace.Level.of(lowExpired), .expired)
    }

    // MARK: - Secondary Metadata & Stamps

    func testSecondaryPartsUseCompactLabelsWithoutMutatingCoreConstant() {
        XCTAssertEqual(CampusFormat.dailyAverageLabel, "每天约用", "Core constant stays intact for 清爽 and existing tests")

        let both = CampusBalanceWidgetFace.secondaryParts(dailyAverageKWh:Decimal(string:"5.1"), powerBalance:Decimal(string:"23.40"))
        XCTAssertEqual(both, [
            CampusBalanceWidgetFace.SecondaryPart(label:"日均", value:"5.1", suffix:" 度"),
            CampusBalanceWidgetFace.SecondaryPart(label:"电费", value:"¥23.40", suffix:"")
        ])

        let avgOnly = CampusBalanceWidgetFace.secondaryParts(dailyAverageKWh:Decimal(string:"5.1"), powerBalance:nil)
        XCTAssertEqual(avgOnly, [CampusBalanceWidgetFace.SecondaryPart(label:"日均", value:"5.1", suffix:" 度")])

        let moneyOnly = CampusBalanceWidgetFace.secondaryParts(dailyAverageKWh:nil, powerBalance:Decimal(string:"23.40"))
        XCTAssertEqual(moneyOnly, [CampusBalanceWidgetFace.SecondaryPart(label:"电费", value:"¥23.40", suffix:"")])

        let none = CampusBalanceWidgetFace.secondaryParts(dailyAverageKWh:nil, powerBalance:nil)
        XCTAssertTrue(none.isEmpty)
    }

    func testSmallFreshStampHandlesTodayYesterdayAndEarlier() {
        var calendar = Calendar(identifier:.gregorian)
        calendar.timeZone = TimeZone(identifier:"Asia/Shanghai")!
        let now = date(2026, 10, 31, 22, 15)
        let today = date(2026, 10, 31, 22, 10)
        let yesterday = date(2026, 10, 30, 22, 10)
        let earlier = date(2026, 10, 29, 22, 10)

        XCTAssertEqual(CampusBalanceWidgetFace.smallFreshStamp(updated:today, now:now, calendar:calendar), "22:10")
        XCTAssertEqual(CampusBalanceWidgetFace.smallFreshStamp(updated:yesterday, now:now, calendar:calendar), "昨天")
        XCTAssertEqual(CampusBalanceWidgetFace.smallFreshStamp(updated:earlier, now:now, calendar:calendar), "10月29日")
        XCTAssertNil(CampusBalanceWidgetFace.smallFreshStamp(updated:nil, now:now, calendar:calendar))
    }

    // MARK: - VoiceOver Accessibility Labels

    func testAccessibilityLabelsCoverAllStatesAndLiquidGlassPlaceholder() {
        XCTAssertEqual(CampusWidgetModel.placeholderFace.accessibilityLabel(medium:false, liquidGlass:false), "校日常")
        XCTAssertEqual(CampusWidgetModel.placeholderFace.accessibilityLabel(medium:false, liquidGlass:true), "校日常，液态玻璃")
        XCTAssertEqual(CampusWidgetModel.never.accessibilityLabel(medium:false, liquidGlass:true), "登录后显示余额和电量，打开 App，登录学校账号")
        XCTAssertEqual(model(.expired, power:"6.8").accessibilityLabel(medium:true, liquidGlass:true), "登录过期了，打开 App 重新登录")

        let waiting = CampusWidgetModel(state:.fresh)
        XCTAssertEqual(waiting.accessibilityLabel(medium:false, liquidGlass:true, firstReadSubtitle:true), "打开 App 更新")
        XCTAssertEqual(waiting.accessibilityLabel(medium:true, liquidGlass:true, firstReadSubtitle:true), "还没有读到电量和余额，打开 App 更新")
        XCTAssertEqual(waiting.accessibilityLabel(medium:true, liquidGlass:false, firstReadSubtitle:false), "打开 App 更新")

        let low = model(.fresh, power:"6.8", card:"86.50", dailyAverage:"5.1", powerBalance:"3.40")
        let smallLowLabel = low.accessibilityLabel(medium:false, liquidGlass:true)
        XCTAssertTrue(smallLowLabel.contains("宿舍电量 6.8 度，电量偏低"))
        XCTAssertTrue(smallLowLabel.contains("校园卡余额 86.50 元"))
        XCTAssertFalse(smallLowLabel.contains("液态玻璃"))
        XCTAssertFalse(smallLowLabel.contains("日均"))

        let mediumLowLabel = low.accessibilityLabel(medium:true, liquidGlass:true)
        XCTAssertTrue(mediumLowLabel.contains("宿舍电量 6.8 度，电量偏低"))
        XCTAssertTrue(mediumLowLabel.contains("日均 5.1 度"))
        XCTAssertTrue(mediumLowLabel.contains("电费余额 3.40 元"))
        XCTAssertFalse(mediumLowLabel.contains("液态玻璃"))

        let staleLabel = model(.stale).accessibilityLabel(medium:true, liquidGlass:true)
        XCTAssertTrue(staleLabel.hasSuffix("打开 App 更新"))
    }

    // MARK: - Render Smoke Verification (Zero Shadow & All 7 States + Stress)

    @MainActor private func nonClearPixelCount<V: View>(_ view: V, size: CGSize) -> Int {
        let renderer = ImageRenderer(content:view.padding(16).frame(width:size.width, height:size.height))
        renderer.scale = 1
        guard let image = renderer.cgImage,
              let ctx = CGContext(data:nil, width:image.width, height:image.height, bitsPerComponent:8, bytesPerRow:image.width * 4,
                                  space:CGColorSpaceCreateDeviceRGB(), bitmapInfo:CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return 0 }
        ctx.draw(image, in:CGRect(x:0, y:0, width:image.width, height:image.height))
        let px = ctx.data!.bindMemory(to:UInt8.self, capacity:image.width * image.height * 4)
        var count = 0
        for i in 0..<(image.width * image.height) where px[i * 4 + 3] > 4 { count += 1 }
        return count
    }

    @MainActor func testLiquidGlassFullColorAndAccentedHaveMatchingZeroShadowFootprint() {
        let m = model(.fresh, power:"42.6", card:"86.50")
        let fullColorPixels = nonClearPixelCount(
            CampusBalanceWidgetFace(model:m, medium:false, surface:.liquidGlass, renderingModeOverride:.fullColor),
            size:CGSize(width:170, height:170)
        )
        let accentedPixels = nonClearPixelCount(
            CampusBalanceWidgetFace(model:m, medium:false, surface:.liquidGlass, renderingModeOverride:.accented),
            size:CGSize(width:170, height:170)
        )
        XCTAssertGreaterThan(fullColorPixels, 0)
        XCTAssertGreaterThan(accentedPixels, 0)
        XCTAssertLessThan(abs(fullColorPixels - accentedPixels), 250, "zero drop shadow keeps identical glyph footprint")
    }

    @MainActor func testAllStatesAndLargeNumbersRenderNonEmpty() {
        let cases: [CampusWidgetModel] = [
            model(.fresh),
            model(.fresh, power:"6.8", powerBalance:"3.40"),
            model(.stale),
            model(.stale, dailyAverage:nil, powerBalance:nil),
            model(.expired, power:"6.8"),
            .never,
            CampusWidgetModel(state:.fresh),
            .placeholderFace,
            model(.fresh, power:"182.5", card:"1286.50", dailyAverage:"12.5", powerBalance:"1286.50"),
            model(.fresh, power:nil, card:"86.50", dailyAverage:nil, powerBalance:nil),
            model(.fresh, power:"42.6", card:nil, dailyAverage:"5.1", powerBalance:nil),
            model(.fresh, power:"42.6", card:"86.50", dailyAverage:nil, powerBalance:nil, omitUpdated:true)
        ]
        for medium in [false, true] {
            let size = CGSize(width:medium ? 364 : 170, height:170)
            for surface in [CampusBalanceWidgetFace.Surface.liquidGlass, .warmSolid] {
                for sample in cases {
                    let pixels = nonClearPixelCount(
                        CampusBalanceWidgetFace(model:sample, medium:medium, surface:surface, renderingModeOverride:.fullColor)
                            .redacted(reason:sample.placeholder ? .placeholder : []),
                        size:size
                    )
                    XCTAssertGreaterThan(pixels, 0)
                }
            }
        }
    }
}
