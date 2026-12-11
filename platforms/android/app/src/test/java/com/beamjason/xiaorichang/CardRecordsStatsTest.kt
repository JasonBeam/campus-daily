package com.beamjason.xiaorichang

import com.beamjason.xiaorichang.data.*
import com.beamjason.xiaorichang.net.CampusClient
import com.beamjason.xiaorichang.net.CampusConfig
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CardRecordsStatsTest {

    private fun rec(
        date: String,
        time: String = "120000",
        title: String = "POS消费(第一食堂)01档口牛肉面",
        fen: Int = 1250,
        balanceFen: Int? = 5000,
        direction: String? = "1",
        voucher: String? = "v1"
    ) = CardRecord(date, time, title, fen, balanceFen, direction, voucher)

    // --- 1. 分类、流向与商户名清洗 ---

    @Test fun classifiesKindWithIosPrecedence() {
        assertEquals(CardRecordKind.SHOWER, CardRecordKind.ofName("POS消费(蓝牙热水)"))
        assertEquals(CardRecordKind.SHOWER, CardRecordKind.ofName("转入水控"))
        assertEquals(CardRecordKind.LAUNDRY, CardRecordKind.ofName("自助洗衣扣费"))
        assertEquals(CardRecordKind.ELECTRICITY, CardRecordKind.ofName("电费充值"))
        assertEquals(CardRecordKind.ELECTRICITY, CardRecordKind.ofName("转入电控"))
        assertEquals(CardRecordKind.TOP_UP, CardRecordKind.ofName("校园卡充值"))
        assertEquals(CardRecordKind.CANTEEN, CardRecordKind.ofName("POS消费(一食堂)"))
        assertEquals(CardRecordKind.OTHER, CardRecordKind.ofName("校医院挂号"))
    }

    @Test fun determinesFlowFromDirectionAndIncomeWords() {
        assertEquals(CardFlow.MONEY_OUT, rec("20261210", title = "电费充值", direction = "1").flow)
        assertEquals(CardFlow.MONEY_IN, rec("20261210", title = "校园卡充值", direction = "0").flow)
        assertEquals(CardFlow.MONEY_IN, rec("20261210", title = "备付金充值(微信支付)", direction = "2").flow)
        assertEquals(CardFlow.MONEY_OUT, rec("20261210", title = "POS消费(一食堂)", direction = "").flow)
        assertEquals(CardFlow.UNKNOWN, rec("20261210", title = "校医院挂号", direction = "9").flow)
        assertEquals(CardFlow.UNKNOWN, rec("20261210", fen = -100, direction = "1").flow)
    }

    @Test fun cleansMerchantNameAndOmitsVoucherInToString() {
        assertEquals("牛肉面", MerchantName.clean("POS消费(示例饭堂POS)(示例饭堂POS)01档口牛肉面"))
        assertEquals("第一食堂", MerchantName.clean("POS消费(第一食堂POS)"))
        assertNull(MerchantName.clean("POS消费(蓝牙热水)"))
        val r = rec("20261210", voucher = "SECRET_VOUCHER_999")
        assertFalse(r.toString().contains("SECRET_VOUCHER_999"))
    }

    // --- 2. 微信双边配对合并 ---

    @Test fun mergesWeChatMealPairIntoSingleExpenseAndHidesUnpairedOnUnreadDay() {
        val wxHalf = rec("20261210", "120501", "微信支付", fen = 1500, direction = "2", voucher = "vx1")
        val mealOut = rec("20261210", "120501", "POS消费(一食堂)牛肉粉", fen = 1500, direction = "1", voucher = "vx1")
        val merged = WeChatPairs.merged(listOf(wxHalf, mealOut)) { true }
        assertEquals(1, merged.size)
        assertTrue(merged[0].paidWithWeChat)
        assertEquals(CardFlow.MONEY_OUT, merged[0].flow)

        // 未读完当日时，落单的微信半边暂不展示；读完当日后作为入账保留
        val aloneHalf = rec("20261209", "180000", "微信支付", fen = 900, direction = "2", voucher = "vx2")
        assertTrue(WeChatPairs.merged(listOf(aloneHalf)) { false }.isEmpty())
        val afterDayRead = WeChatPairs.merged(listOf(aloneHalf)) { true }
        assertEquals(1, afterDayRead.size)
        assertEquals(CardFlow.MONEY_IN, afterDayRead[0].flow)
        assertEquals(CardRecordKind.TOP_UP, afterDayRead[0].kind)
    }

    // --- 3. CardHistory 14天窗口分页、去重、短页与终止 ---

    @Test fun historyPagesDeduplicatesAndStopsAfterSixEmptyRanges() {
        val now = SchoolCalendar.dateMillis(2026, 12, 11, 10, 0, 0)
        val h = CardHistory(now)
        val q1 = h.nextQuery!!
        assertEquals("20261128", q1.begin)
        assertEquals("20261211", q1.end)
        assertEquals(1, q1.page)

        val rowA = rec("20261211", "080000", fen = 600, voucher = "vA")
        val rowB = rec("20261210", "120000", fen = 1200, voucher = "vB")
        h.receive(CardRecordPage(total = 2, rows = listOf(rowA, rowB)), q1)
        assertTrue(h.isComplete("20261211"))
        assertTrue(h.isComplete("20261128"))
        assertEquals(2, h.records.size)

        // 连续 6 个空窗口自动终止
        repeat(CardHistory.EMPTY_RANGES_BEFORE_END) {
            assertFalse(h.reachedEnd)
            val q = h.nextQuery!!
            h.receive(CardRecordPage(total = 0, rows = emptyList()), q)
        }
        assertTrue(h.reachedEnd)
        assertNull(h.nextQuery)
    }

    @Test fun historyMarksShortPageAndIndistinguishableRowsUnsure() {
        val now = SchoolCalendar.dateMillis(2026, 12, 11, 10, 0, 0)
        val h = CardHistory(now)
        val q1 = h.nextQuery!!
        // 无 voucher 且无 balance -> cannotBeToldApart -> 当日标 mayRepeat，不算日小计
        val vague = rec("20261211", "080000", fen = 500, balanceFen = null, voucher = null)
        // 服务端宣称 total=60 但只回 1 条 -> 短页，切点及更早日期标 unsure
        h.receive(CardRecordPage(total = 60, rows = listOf(vague)), q1)
        val q2 = h.nextQuery!!
        h.receive(CardRecordPage(total = 60, rows = emptyList()), q2)
        assertFalse(h.isComplete("20261211"))
        assertFalse(h.isComplete("20261205"))
    }

    // --- 4. TermStart 与 SpendStats (7天 / 30天 / 本学期) ---

    @Test fun termStartFollowsSpringAndAutumnDefaultsAndCustomExpiry() {
        val dec = SchoolCalendar.dateMillis(2026, 12, 11)
        assertEquals("20260901", SchoolCalendar.dayString(TermStart.defaultStart(dec)))
        val feb = SchoolCalendar.dateMillis(2026, 2, 15)
        assertEquals("20250901", SchoolCalendar.dayString(TermStart.defaultStart(feb)))
        val may = SchoolCalendar.dateMillis(2026, 5, 20)
        assertEquals("20260301", SchoolCalendar.dayString(TermStart.defaultStart(may)))

        val aug25 = SchoolCalendar.dateMillis(2026, 8, 25)
        assertTrue(TermStart.isActive(aug25, dec))
        val nextMar = SchoolCalendar.dateMillis(2027, 3, 1)
        assertFalse(TermStart.isActive(aug25, nextMar))
    }

    @Test fun spendStatsComputesWeekTotalsVersusPreviousAndCategoryExclusion() {
        val now = SchoolCalendar.dateMillis(2026, 12, 11, 12, 0, 0)
        val h = CardHistory(now)
        // 第一窗口 20261128..20261211，刚好覆盖近 7 天 (1205..1211) 和上期 7 天 (1128..1204)
        val rows = listOf(
            rec("20261211", "080000", "POS消费(一食堂)早餐", fen = 1000, voucher = "1"),
            rec("20261210", "190000", "电费充值", fen = 10000, direction = "1", voucher = "2"),
            rec("20261210", "180000", "校园卡充值", fen = 20000, direction = "0", voucher = "3"),
            rec("20261209", "210000", "蓝牙热水", fen = 400, voucher = "4"),
            rec("20261201", "120000", "POS消费(一食堂)午餐", fen = 1000, voucher = "5")
        )
        h.receive(CardRecordPage(total = rows.size, rows = rows), h.nextQuery!!)

        // 默认排除电费：近 7 天 = 1000 + 400 = 1400；上期 7 天 = 1000 -> 环比 +400
        val statsDefault = SpendStats.make(
            span = SpendSpan.WEEK,
            history = h,
            termStartMillis = TermStart.defaultStart(now),
            included = SpendCategories.defaultIncluded,
            nowMillis = now
        )!!
        assertEquals(1400, statsDefault.totalFen)
        assertEquals(200, statsDefault.dailyAverageFen)
        assertEquals(400, statsDefault.versusPreviousFen)
        assertEquals(7, statsDefault.bars.size)
        assertEquals("今天", statsDefault.bars.last().axisLabel)
        val elecShare = statsDefault.shares.first { it.kind == CardRecordKind.ELECTRICITY }
        assertFalse(elecShare.included)
        assertEquals(10000, elecShare.spentFen)
        assertEquals(0.0, elecShare.fraction, 0.0001)

        // 开启电费后：近 7 天 = 11400
        val statsAll = SpendStats.make(
            span = SpendSpan.WEEK,
            history = h,
            termStartMillis = TermStart.defaultStart(now),
            included = SpendCategories.all.toSet(),
            nowMillis = now
        )!!
        assertEquals(11400, statsAll.totalFen)
        assertEquals(10400, statsAll.versusPreviousFen)
        assertEquals(10000, statsAll.shares.first().spentFen)
        assertEquals(CardRecordKind.ELECTRICITY, statsAll.shares.first().kind)
    }

    @Test fun spendStatsTermBuildsWeeklyBarsWithMonthLabels() {
        val now = SchoolCalendar.dateMillis(2026, 10, 15, 12, 0, 0)
        val termStart = SchoolCalendar.dateMillis(2026, 9, 1)
        val h = CardHistory(now)
        // 读取足够覆盖 9 月 1 日的窗口
        var inserted = false
        while (!h.hasRead("20260901")) {
            val q = h.nextQuery!!
            val pageRows = if (!inserted) {
                inserted = true
                listOf(rec("20261015", "120000", fen = 1500, voucher = "t1"))
            } else emptyList()
            h.receive(CardRecordPage(total = pageRows.size, rows = pageRows), q)
        }
        val stats = SpendStats.make(SpendSpan.TERM, h, termStart, SpendCategories.defaultIncluded, now)!!
        assertNull(stats.versusPreviousFen)
        assertEquals("20260901", stats.termStart)
        assertEquals("本周", stats.bars.last().axisLabel)
        assertTrue(stats.bars.any { it.axisLabel == "9月" })
        assertTrue(stats.bars.any { it.axisLabel == "10月" })
        assertEquals(1500, stats.totalFen)
    }

    @Test fun dividedRoundingHalvesAwayFromZero() {
        assertEquals(1, SpendStats.dividedRounding(1, 2))
        assertEquals(2, SpendStats.dividedRounding(3, 2))
        assertEquals(-2, SpendStats.dividedRounding(-3, 2))
        assertEquals(143, SpendStats.dividedRounding(1000, 7))
        assertEquals(214_285_714, SpendStats.dividedRounding(1_500_000_000, 7))
        assertEquals(214_285_715, SpendStats.dividedRounding(1_500_000_002, 7))
        assertEquals(6, parseYuanToFen(".06"))
        assertEquals(1250, parseYuanToFen("+12.50"))
        assertEquals(180, parseYuanToFen("1.800"))
        assertEquals(-150, parseYuanToFen("-1.5"))
    }

    @Test fun resolveActiveCardIdIgnoresJsonNullFields() = runBlocking {
        val client = CampusClient { path, _ ->
            assertEquals("/ykt-mini/api/customer/getSysBindCustInfo", path)
            JSONArray().put(
                JSONObject()
                    .put("custid", "c_live")
                    .put("custunionid", JSONObject.NULL)
                    .put("syscustid", JSONObject.NULL)
            )
        }
        val cfg = CampusConfig(syscustid = "sys1", token = "tok", areaCode = "1001", custid = "c_old", cardUnionId = "null")
        assertEquals("c_live", client.resolveActiveCardId(cfg))
    }

    // --- 5. CampusClient.cardRecords 解析与边界校验 ---

    @Test fun campusClientParsesCardRecordsAndDropsFloatVoucher() = runBlocking {
        var capturedPath = ""
        var capturedPayload: JSONObject? = null
        val client = CampusClient { path, payload ->
            capturedPath = path
            capturedPayload = payload
            JSONObject()
                .put("total", 2)
                .put(
                    "rows",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("transdate", "20261211")
                                .put("transtime", "081500")
                                .put("transname", "POS消费(第一食堂)")
                                .put("amount", "12.50")
                                .put("balance", "38.20")
                                .put("dcflag", "1")
                                .put("voucherno", 900123456L)
                        )
                        .put(
                            JSONObject()
                                .put("accdate", "20261210")
                                .put("acctime", "190000")
                                .put("transname", "蓝牙热水")
                                .put("amount", 1.8)
                                .put("dcflag", "1")
                                .put("voucherno", 1.23e18) // Double 精度丢失 -> 忽略 voucher
                        )
                )
        }
        val cfg = CampusConfig(syscustid = "sys1", token = "tok", areaCode = "1001", custid = "c1")
        val page = client.cardRecords(cfg, "c1", "20261201", "20261211", page = 1, pageSize = 50)
        assertEquals("/ykt-mini/card/getRecordList", capturedPath)
        assertEquals("c1", capturedPayload?.getString("custid"))
        assertEquals(1, capturedPayload?.getInt("datetype"))
        assertEquals(2, page.total)
        assertEquals(2, page.rows.size)
        assertEquals(1250, page.rows[0].amountFen)
        assertEquals(3820, page.rows[0].balanceAfterFen)
        assertEquals("900123456", page.rows[0].voucher)
        assertEquals(180, page.rows[1].amountFen)
        assertNull(page.rows[1].voucher)
    }

    @Test fun campusClientRejectsInvalidCardRecordQueryOrMalformedAmount() = runBlocking {
        val client = CampusClient { _, _ ->
            JSONObject().put("rows", JSONArray().put(JSONObject().put("amount", "abc")))
        }
        val cfg = CampusConfig(syscustid = "sys1", token = "tok", areaCode = "1001", custid = "c1")
        assertTrue(runCatching { client.cardRecords(cfg, "c1", "2026-12-01", "20261211") }.isFailure)
        assertTrue(runCatching { client.cardRecords(cfg, "c1", "20261201", "20261211") }.isFailure)
    }
}
