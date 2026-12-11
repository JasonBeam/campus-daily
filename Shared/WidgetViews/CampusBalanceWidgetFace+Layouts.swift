//
//  CampusBalanceWidgetFace+Layouts.swift
//  XiaoRiChang
//
//  Created by @Zach677 on 2026/12/11.
//

import SwiftUI
import WidgetKit
import Core

extension CampusBalanceWidgetFace {
    // MARK: - Signed Out & Waiting for First Read

    var signedOut: some View {
        Group {
            if medium {
                VStack(alignment:.leading, spacing:0) {
                    brandHeader
                    Spacer(minLength:4)
                    VStack(alignment:.leading, spacing:4) {
                        Text("登录后显示余额和电量")
                            .font(Self.signedOutFont(17.5))
                            .foregroundStyle(colors.ink)
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                        Text("打开 App，登录学校账号")
                            .font(.system(size:13, weight:.medium))
                            .foregroundStyle(colors.ink2)
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                    }
                    Spacer(minLength:2)
                }
            } else {
                VStack(alignment:.leading, spacing:0) {
                    brandHeader
                    Spacer(minLength:4)
                    Text("登录后显示\n余额和电量")
                        .font(Self.signedOutFont(15.5))
                        .foregroundStyle(colors.ink)
                        .lineSpacing(2.5)
                        .fixedSize(horizontal:false, vertical:true)
                    Spacer(minLength:4)
                    Text("打开 App 登录")
                        .font(.system(size:12, weight:.medium))
                        .foregroundStyle(colors.ink2)
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                }
            }
        }
    }

    var firstRead: some View {
        Group {
            if medium {
                VStack(alignment:.leading, spacing:0) {
                    brandHeader
                    Spacer(minLength:4)
                    VStack(alignment:.leading, spacing:4) {
                        Text("打开 App 更新")
                            .font(.system(size:17.5, weight:.semibold))
                            .foregroundStyle(colors.ink)
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                        Text("还没有读到电量和余额")
                            .font(.system(size:13, weight:.medium))
                            .foregroundStyle(colors.ink2)
                            .lineLimit(1)
                            .minimumScaleFactor(0.85)
                    }
                }
            } else {
                VStack(alignment:.leading, spacing:0) {
                    brandHeader
                    Spacer(minLength:0)
                    Text("打开 App 更新")
                        .font(.system(size:16, weight:.semibold))
                        .foregroundStyle(colors.ink)
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                }
            }
        }
    }

    private var brandHeader: some View {
        Text("校日常")
            .font(.system(size:12, weight:.semibold))
            .foregroundStyle(colors.ink2)
            .lineLimit(1)
    }

    // MARK: - Small

    var smallBody: some View {
        VStack(alignment:.leading, spacing:0) {
            HStack(alignment:.center, spacing:4) {
                sectionHeader(symbol:"bolt.fill", title:"宿舍电量")
                Spacer(minLength:4)
                if model.powerLow {
                    lowPowerBadge
                } else if model.state == .fresh, let stamp = Self.smallFreshStamp(updated:model.updated, now:model.now) {
                    Text(stamp)
                        .font(.system(size:11, weight:.medium))
                        .monospacedDigit()
                        .foregroundStyle(colors.ink3)
                        .lineLimit(1)
                        .fixedSize()
                }
            }

            Spacer(minLength:4)

            VStack(alignment:.leading, spacing:4) {
                powerHero(size:44)
                if model.state == .stale {
                    staleInlineHint(stamp:model.staleStamp(medium:false), fontSize:11, minScale:0.80)
                }
            }

            Spacer(minLength:4)

            HStack(alignment:.firstTextBaseline, spacing:6) {
                HStack(alignment:.center, spacing:4) {
                    Image(systemName:"creditcard.fill")
                        .symbolRenderingMode(.monochrome)
                        .font(.system(size:11, weight:.semibold))
                        .foregroundStyle(colors.icon)
                        .accessibilityHidden(true)
                        .unredacted()
                    Text("校园卡")
                        .font(.system(size:12, weight:.semibold))
                        .foregroundStyle(colors.ink2)
                        .lineLimit(1)
                        .fixedSize()
                }
                Spacer(minLength:4)
                cardNumber(
                    model.balance,
                    symbolSize:13,
                    numberSize:20,
                    tracking:-0.5,
                    minScale:0.70,
                    color:expired ? colors.ink3 : colors.ink
                )
            }
        }
    }

    var smallExpired: some View {
        VStack(alignment:.leading, spacing:0) {
            sectionHeader(symbol:"creditcard.fill", title:"校园卡")
            Spacer(minLength:6)
            cardNumber(
                model.balance,
                symbolSize:21,
                numberSize:34,
                tracking:-0.8,
                minScale:0.62,
                color:colors.ink3
            )
            Spacer(minLength:6)
            VStack(alignment:.leading, spacing:2) {
                Text("登录过期了")
                    .font(.system(size:14, weight:.semibold))
                    .foregroundStyle(colors.notice)
                    .lineLimit(1)
                Text("打开 App 重新登录")
                    .font(.system(size:12, weight:.medium))
                    .foregroundStyle(colors.ink2)
                    .lineLimit(1)
                    .minimumScaleFactor(0.82)
            }
        }
    }

    // MARK: - Medium

    var mediumBody: some View {
        VStack(alignment:.leading, spacing:0) {
            VStack(alignment:.leading, spacing:6) {
                TwoColumnRow(leftRatio:1.08 / 2.0, spacing:18, alignment:.center) {
                    HStack(alignment:.center, spacing:6) {
                        sectionHeader(symbol:"bolt.fill", title:"宿舍电量")
                        if model.powerLow {
                            lowPowerBadge
                        }
                    }
                    sectionHeader(symbol:"creditcard.fill", title:"校园卡")
                }

                TwoColumnRow(leftRatio:1.08 / 2.0, spacing:18, alignment:.firstTextBaseline) {
                    powerHero(size:42)
                    cardNumber(
                        model.balance,
                        symbolSize:24,
                        numberSize:38,
                        tracking:-1.0,
                        minScale:0.58,
                        color:expired ? colors.ink3 : colors.ink
                    )
                }
            }

            if Self.showsMediumHairline(model) {
                Spacer(minLength:8)
                Rectangle()
                    .fill(colors.hairline)
                    .frame(height:0.5)
                    .unredacted()
                    .widgetAccentable(false)
                mediumFooter
                    .padding(.top, 8)
            } else {
                Spacer(minLength:0)
            }
        }
    }

    @ViewBuilder
    private var mediumFooter: some View {
        switch model.state {
        case .expired:
            let lead = Text("登录过期了").fontWeight(.semibold).foregroundStyle(colors.notice)
            let tail = Text(" · 打开 App 重新登录").foregroundStyle(colors.ink2)
            Text("\(lead)\(tail)")
                .font(.system(size:11.5, weight:.medium))
                .lineLimit(1)
                .minimumScaleFactor(0.82)

        case .stale:
            let parts = Self.secondaryParts(dailyAverageKWh:model.dailyAverageKWh, powerBalance:model.powerBalance)
            if parts.isEmpty {
                staleInlineHint(stamp:model.staleStamp(medium:true), fontSize:11.5, minScale:0.82)
            } else {
                HStack(alignment:.firstTextBaseline, spacing:8) {
                    secondaryMetadataText(parts)
                    Spacer(minLength:4)
                    staleInlineHint(stamp:model.staleStamp(medium:false), fontSize:11.5, minScale:0.82)
                        .fixedSize(horizontal:true, vertical:false)
                }
            }

        case .fresh, .never:
            let parts = Self.secondaryParts(dailyAverageKWh:model.dailyAverageKWh, powerBalance:model.powerBalance)
            HStack(alignment:.firstTextBaseline, spacing:8) {
                if !parts.isEmpty {
                    secondaryMetadataText(parts)
                }
                Spacer(minLength:4)
                if let updated = model.updatedText {
                    Text(updated)
                        .font(.system(size:11.5, weight:.medium))
                        .monospacedDigit()
                        .foregroundStyle(colors.ink3)
                        .lineLimit(1)
                        .fixedSize(horizontal:true, vertical:false)
                }
            }
        }
    }

    // MARK: - Shared Pieces

    private func sectionHeader(symbol: String, title: String) -> some View {
        HStack(spacing:4) {
            Image(systemName:symbol)
                .symbolRenderingMode(.monochrome)
                .font(.system(size:11.5, weight:.semibold))
                .foregroundStyle(colors.icon)
                .accessibilityHidden(true)
                .unredacted()
            Text(title)
                .font(.system(size:12, weight:.semibold))
                .foregroundStyle(colors.ink2)
                .lineLimit(1)
        }
    }

    private var lowPowerBadge: some View {
        HStack(spacing:2.5) {
            Image(systemName:"exclamationmark.circle.fill")
                .symbolRenderingMode(.monochrome)
                .font(.system(size:11, weight:.semibold))
            Text("偏低")
                .font(.system(size:11.5, weight:.bold))
        }
        .foregroundStyle(colors.warn)
        .lineLimit(1)
        .fixedSize()
        .widgetAccentable()
    }

    private func powerHero(size: CGFloat) -> some View {
        let numberColor: Color = {
            if model.remainingKWh == nil { return colors.ink2 }
            switch level {
            case .normal: return colors.ink
            case .low: return colors.warn
            case .expired: return colors.ink3
            }
        }()
        let unitColor: Color = {
            switch level {
            case .normal: return colors.ink2
            case .low: return colors.warn
            case .expired: return colors.ink3
            }
        }()
        return HStack(alignment:.firstTextBaseline, spacing:3) {
            Text(model.remainingKWh.map(CampusFormat.kwh) ?? "—")
                .font(.system(size:size, weight:.bold, design:.rounded))
                .monospacedDigit()
                .tracking(-1.2)
                .foregroundStyle(numberColor)
                .lineLimit(1)
                .minimumScaleFactor(0.62)
                .layoutPriority(1)
            if model.remainingKWh != nil {
                Text("度")
                    .font(.system(size:14, weight:.semibold))
                    .foregroundStyle(unitColor)
                    .fixedSize()
            }
        }
        .widgetAccentable()
    }

    @ViewBuilder
    private func cardNumber(_ value: Decimal?, symbolSize: CGFloat, numberSize: CGFloat, tracking: CGFloat,
                            minScale: CGFloat, color: Color) -> some View {
        if let value {
            let symbol = Text("¥")
                .font(.system(size:symbolSize, weight:.medium, design:.rounded))
                .foregroundStyle(color.opacity(0.72))
            let digits = Text(CampusFormat.plainYuan(value))
                .font(.system(size:numberSize, weight:.bold, design:.rounded))
                .foregroundStyle(color)
            Text("\(symbol)\(digits)")
                .monospacedDigit()
                .tracking(tracking)
                .lineLimit(1)
                .minimumScaleFactor(minScale)
                .layoutPriority(1)
                .widgetAccentable()
        } else {
            Text("—")
                .font(.system(size:numberSize, weight:.bold, design:.rounded))
                .foregroundStyle(colors.ink2)
                .lineLimit(1)
                .layoutPriority(1)
                .widgetAccentable()
        }
    }

    private func secondaryMetadataText(_ parts: [SecondaryPart]) -> some View {
        var composed = Text("")
        for (index, part) in parts.enumerated() {
            if index > 0 {
                composed = Text("\(composed)\(Text(" · ").foregroundStyle(colors.ink2))")
            }
            let lead = Text("\(part.label) ").foregroundStyle(colors.ink2)
            let number = Text(part.value).fontWeight(.semibold).foregroundStyle(colors.ink)
            let tail = Text(part.suffix).foregroundStyle(colors.ink2)
            composed = Text("\(composed)\(lead)\(number)\(tail)")
        }
        return composed
            .font(.system(size:11.5, weight:.medium))
            .monospacedDigit()
            .lineLimit(1)
            .minimumScaleFactor(0.82)
    }

    private func staleInlineHint(stamp: String?, fontSize: CGFloat, minScale: CGFloat) -> some View {
        let lead = Text(stamp.map { $0 + " · " } ?? "").foregroundStyle(colors.ink2)
        let action = Text("打开 App 更新").fontWeight(.semibold).foregroundStyle(colors.notice)
        return Text("\(lead)\(action)")
            .font(.system(size:fontSize, weight:.medium))
            .monospacedDigit()
            .lineLimit(1)
            .minimumScaleFactor(minScale)
    }
}

/// Fixed-proportion two-column row (1.08 : 0.92 with 18pt gutter) so medium headers stay
/// horizontally aligned and hero numbers share an exact baseline even under large-number scaling.
private struct TwoColumnRow: Layout {
    enum Alignment {
        case center
        case firstTextBaseline
    }

    let leftRatio: CGFloat
    let spacing: CGFloat
    let alignment: Alignment

    private func widths(for totalWidth: CGFloat) -> (CGFloat, CGFloat) {
        let available = max(0, totalWidth - spacing)
        let left = (available * leftRatio).rounded(.toNearestOrAwayFromZero)
        return (left, max(0, available - left))
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard subviews.count == 2 else { return .zero }
        let width = proposal.width ?? 332
        let (leftWidth, rightWidth) = widths(for:width)
        let leftProp = ProposedViewSize(width:leftWidth, height:nil)
        let rightProp = ProposedViewSize(width:rightWidth, height:nil)
        let leftSize = subviews[0].sizeThatFits(leftProp)
        let rightSize = subviews[1].sizeThatFits(rightProp)
        switch alignment {
        case .center:
            return CGSize(width:width, height:max(leftSize.height, rightSize.height))
        case .firstTextBaseline:
            let leftDim = subviews[0].dimensions(in:leftProp)
            let rightDim = subviews[1].dimensions(in:rightProp)
            let ascent = max(leftDim[.firstTextBaseline], rightDim[.firstTextBaseline])
            let descent = max(leftSize.height - leftDim[.firstTextBaseline], rightSize.height - rightDim[.firstTextBaseline])
            return CGSize(width:width, height:ascent + descent)
        }
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard subviews.count == 2 else { return }
        let (leftWidth, rightWidth) = widths(for:bounds.width)
        let leftProp = ProposedViewSize(width:leftWidth, height:nil)
        let rightProp = ProposedViewSize(width:rightWidth, height:nil)
        switch alignment {
        case .center:
            let midY = bounds.midY
            subviews[0].place(at:CGPoint(x:bounds.minX, y:midY), anchor:.leading, proposal:leftProp)
            subviews[1].place(at:CGPoint(x:bounds.minX + leftWidth + spacing, y:midY), anchor:.leading, proposal:rightProp)
        case .firstTextBaseline:
            let leftDim = subviews[0].dimensions(in:leftProp)
            let rightDim = subviews[1].dimensions(in:rightProp)
            let baselineY = bounds.minY + max(leftDim[.firstTextBaseline], rightDim[.firstTextBaseline])
            subviews[0].place(at:CGPoint(x:bounds.minX, y:baselineY - leftDim[.firstTextBaseline]), anchor:.topLeading, proposal:leftProp)
            subviews[1].place(at:CGPoint(x:bounds.minX + leftWidth + spacing, y:baselineY - rightDim[.firstTextBaseline]), anchor:.topLeading, proposal:rightProp)
        }
    }
}
