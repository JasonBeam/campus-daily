package com.beamjason.xiaorichang.data

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * 学校时间日历（东八区 Asia/Shanghai），兼容 minSdk 23（不使用 java.time）。
 */
object SchoolCalendar {
    private val shanghaiTz: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    fun calendar(millis: Long? = null): GregorianCalendar =
        GregorianCalendar(shanghaiTz, Locale.CHINA).apply {
            if (millis != null) timeInMillis = millis
        }

    fun startOfDay(millis: Long): Long = calendar(millis).apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun dateMillis(year: Int, month1Based: Int, day: Int, hour: Int = 0, minute: Int = 0, second: Int = 0): Long =
        calendar().apply {
            isLenient = false
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month1Based - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, second)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    fun addDays(millis: Long, days: Int): Long = calendar(startOfDay(millis)).apply {
        add(Calendar.DAY_OF_MONTH, days)
    }.timeInMillis

    fun addMonths(millis: Long, months: Int): Long = calendar(startOfDay(millis)).apply {
        add(Calendar.MONTH, months)
    }.timeInMillis

    /** `yyyyMMdd` */
    fun dayString(millis: Long): String {
        val c = calendar(millis)
        return String.format(
            Locale.ROOT,
            "%04d%02d%02d",
            c.get(Calendar.YEAR),
            c.get(Calendar.MONTH) + 1,
            c.get(Calendar.DAY_OF_MONTH)
        )
    }

    /** `10月28日` */
    fun dayTitle(millis: Long): String {
        val c = calendar(millis)
        return "${c.get(Calendar.MONTH) + 1}月${c.get(Calendar.DAY_OF_MONTH)}日"
    }

    /** `周日`..`周六` */
    fun weekday(millis: Long): String {
        val labels = arrayOf("日", "一", "二", "三", "四", "五", "六")
        return "周${labels[calendar(millis).get(Calendar.DAY_OF_WEEK) - 1]}"
    }

    /** `日`..`六` */
    fun shortWeekday(millis: Long): String {
        val labels = arrayOf("日", "一", "二", "三", "四", "五", "六")
        return labels[calendar(millis).get(Calendar.DAY_OF_WEEK) - 1]
    }

    fun yearOf(millis: Long): Int = calendar(millis).get(Calendar.YEAR)
    fun monthOf(millis: Long): Int = calendar(millis).get(Calendar.MONTH) + 1
    fun dayOfWeek(millis: Long): Int = calendar(millis).get(Calendar.DAY_OF_WEEK)

    fun parseDayMillis(raw: String): Long? {
        val d = raw.filterNot(Char::isWhitespace)
        if (d.length != 8 || !d.all { it in '0'..'9' }) return null
        val y = d.substring(0, 4).toIntOrNull() ?: return null
        val m = d.substring(4, 6).toIntOrNull() ?: return null
        val day = d.substring(6, 8).toIntOrNull() ?: return null
        if (m !in 1..12 || day !in 1..31) return null
        return runCatching {
            val ms = dateMillis(y, m, day)
            if (dayString(ms) == d) ms else null
        }.getOrNull()
    }

    fun parseMomentMillis(rawDate: String, rawTime: String): Long? {
        val d = rawDate.filterNot(Char::isWhitespace)
        if (d.length != 8 || !d.all { it in '0'..'9' }) return null
        val y = d.substring(0, 4).toIntOrNull() ?: return null
        val m = d.substring(4, 6).toIntOrNull() ?: return null
        val day = d.substring(6, 8).toIntOrNull() ?: return null
        val t = rawTime.filterNot(Char::isWhitespace)
        if (t.length > 6 || !t.all { it in '0'..'9' }) return null
        val clock = if (t.isEmpty()) 0 else t.toIntOrNull() ?: return null
        val hour = clock / 10000
        val minute = (clock / 100) % 100
        val second = clock % 100
        if (m !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
        return runCatching {
            val ms = dateMillis(y, m, day, hour, minute, second)
            if (dayString(ms) == d) ms else null
        }.getOrNull()
    }

    fun clock(millis: Long): String {
        val c = calendar(millis)
        return String.format(Locale.ROOT, "%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }
}

enum class CardRecordKind(val rawValue: String, val title: String) {
    CANTEEN("canteen", "食堂"),
    SHOWER("shower", "热水"),
    LAUNDRY("laundry", "洗衣"),
    ELECTRICITY("electricity", "电费"),
    TOP_UP("topUp", "充值"),
    OTHER("other", "其他");

    companion object {
        fun fromRaw(raw: String): CardRecordKind? = entries.firstOrNull { it.rawValue == raw }

        fun of(record: CardRecord): CardRecordKind =
            if (record.isWeChatHalf) TOP_UP else ofName(record.title)

        fun ofName(name: String): CardRecordKind {
            val n = name.filterNot(Char::isWhitespace)
            if (n.contains("热水") || n.contains("水控")) return SHOWER
            if (n.contains("洗衣")) return LAUNDRY
            if (n.contains("电费") || n.contains("购电") || n.contains("电控")) return ELECTRICITY
            if (n.contains("充值") || n.contains("圈存") || n.contains("转入")) return TOP_UP
            if (n.startsWith("POS消费") || n.contains("食堂") || n.contains("饭堂") || n.contains("餐厅")) return CANTEEN
            return OTHER
        }
    }
}

enum class CardFlow {
    MONEY_OUT, MONEY_IN, UNKNOWN;

    companion object {
        val incomeWords = listOf("充值", "圈存", "转入", "退款", "退费", "撤销", "冲正", "补助", "补贴")
    }
}

data class CardRecord(
    val date: String,
    val time: String,
    val title: String,
    val amountFen: Int,
    val balanceAfterFen: Int?,
    val direction: String?,
    val voucher: String? = null,
    val paidWithWeChat: Boolean = false
) {
    val kind: CardRecordKind get() = CardRecordKind.of(this)

    val momentMillis: Long? get() = SchoolCalendar.parseMomentMillis(date, time)

    val isWeChatHalf: Boolean
        get() {
            val f = flag(direction)
            if (f.isEmpty() || f == "1") return false
            val n = title.filterNot(Char::isWhitespace)
            if (!n.contains("微信支付") && !n.contains("POS消费")) return false
            return CardFlow.incomeWords.none { n.contains(it) }
        }

    val flow: CardFlow
        get() {
            val f = flag(direction)
            if (f == "1") return if (amountFen >= 0) CardFlow.MONEY_OUT else CardFlow.UNKNOWN
            if (isWeChatHalf) return CardFlow.MONEY_IN
            val n = title.filterNot(Char::isWhitespace)
            if (CardFlow.incomeWords.any { n.contains(it) }) return CardFlow.MONEY_IN
            if (f.isNotEmpty()) return CardFlow.UNKNOWN
            return if (amountFen >= 0) CardFlow.MONEY_OUT else CardFlow.UNKNOWN
        }

    val cannotBeToldApart: Boolean get() = voucher.isNullOrEmpty() && balanceAfterFen == null

    fun isSameRecord(other: CardRecord): Boolean {
        if (date != other.date || time != other.time || amountFen != other.amountFen ||
            flag(direction) != flag(other.direction)
        ) return false
        if (!voucher.isNullOrEmpty() && !other.voucher.isNullOrEmpty()) return voucher == other.voucher
        if (balanceAfterFen == null || other.balanceAfterFen == null) return false
        return title == other.title && balanceAfterFen == other.balanceAfterFen
    }

    /** 凭证号（voucherno）属个人标识，绝不进入日志或字符串输出。 */
    override fun toString(): String =
        "CardRecord(date=$date, time=$time, title=$title, amountFen=$amountFen, balanceAfterFen=$balanceAfterFen, direction=$direction, paidWithWeChat=$paidWithWeChat)"

    companion object {
        fun flag(direction: String?): String = direction?.trim().orEmpty()
    }
}

data class CardRecordPage(val total: Int?, val rows: List<CardRecord>) {
    fun isComplete(pageSize: Int): Boolean =
        if (total != null) total <= rows.size else rows.size < pageSize
}

object MerchantName {
    private val prefixes = listOf("POS消费", "消费", "蓝牙热水", "校园卡充值", "充值", "圈存", "转入", "购电", "电费", "洗衣")
    private val generic = setOf("热水", "蓝牙热水", "洗衣", "电费", "购电", "充值", "食堂", "饭堂", "餐厅", "中卡")
    private val hidden = listOf("消费", "扣款", "POS", "圈存", "交易")
    private val posRegex = Regex("POS[0-9]*")

    fun clean(raw: String): String? {
        val (outside, groups) = splitParentheses(raw.filterNot(Char::isWhitespace))
        useful(outside)?.let { return it }
        for (group in groups.asReversed()) {
            useful(group)?.let { return it }
        }
        return null
    }

    private fun useful(text: String): String? {
        var s = posRegex.replace(text, "")
        var stripped = true
        while (stripped) {
            stripped = false
            for (p in prefixes) {
                if (s.startsWith(p) && s.length > p.length) {
                    s = s.removePrefix(p)
                    stripped = true
                }
            }
        }
        val stallIdx = s.lastIndexOf("档口")
        if (stallIdx >= 0) s = s.substring(stallIdx + 2)
        s = s.dropWhile { it.isDigit() || isPunctOrSymbol(it) }
        s = s.trim { isPunct(it) }
        if (s.isEmpty() || s in generic || s in prefixes || hidden.any { s.contains(it) } || s.length > 20) return null
        return s
    }

    private fun isPunct(c: Char): Boolean {
        val type = Character.getType(c)
        return type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt()
    }

    private fun isPunctOrSymbol(c: Char): Boolean {
        if (isPunct(c)) return true
        val type = Character.getType(c)
        return type == Character.MATH_SYMBOL.toInt() ||
            type == Character.CURRENCY_SYMBOL.toInt() ||
            type == Character.MODIFIER_SYMBOL.toInt() ||
            type == Character.OTHER_SYMBOL.toInt()
    }

    private fun splitParentheses(text: String): Pair<String, List<String>> {
        val outside = StringBuilder()
        val groups = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        for (ch in text) {
            if (ch == '(' || ch == '（') {
                depth++
                if (depth > 1) current.append(ch)
            } else if ((ch == ')' || ch == '）') && depth > 0) {
                depth--
                if (depth == 0) {
                    groups += current.toString()
                    current.setLength(0)
                } else {
                    current.append(ch)
                }
            } else if (depth > 0) {
                current.append(ch)
            } else {
                outside.append(ch)
            }
        }
        return outside.toString() to groups.map { splitParentheses(it).first }
    }
}

object WeChatPairs {
    private data class PairKey(val voucher: String, val date: String, val time: String, val fen: Int)

    fun merged(rows: List<CardRecord>, isRead: (String) -> Boolean): List<CardRecord> {
        fun key(row: CardRecord): PairKey? {
            val v = row.voucher?.takeIf { it.isNotEmpty() } ?: return null
            return PairKey(v, CardHistory.trimmed(row.date), CardHistory.trimmed(row.time), abs(row.amountFen))
        }
        val halves = mutableMapOf<PairKey, MutableList<Int>>()
        val payments = mutableMapOf<PairKey, MutableList<Int>>()
        rows.forEachIndexed { i, row ->
            val k = key(row) ?: return@forEachIndexed
            if (row.isWeChatHalf) {
                halves.getOrPut(k) { mutableListOf() }.add(i)
            } else if (CardRecord.flag(row.direction) == "1" && row.flow == CardFlow.MONEY_OUT) {
                payments.getOrPut(k) { mutableListOf() }.add(i)
            }
        }
        val dropped = mutableSetOf<Int>()
        val tagged = mutableSetOf<Int>()
        for ((k, h) in halves) {
            if (h.size != 1) continue
            val p = payments[k] ?: continue
            if (p.size != 1) continue
            dropped += h[0]
            tagged += p[0]
        }
        return rows.mapIndexedNotNull { i, row ->
            when {
                i in dropped -> null
                i in tagged -> row.copy(paidWithWeChat = true)
                row.isWeChatHalf && key(row) != null && !isRead(CardHistory.trimmed(row.date)) -> null
                else -> row
            }
        }
    }
}

data class CardHistoryQuery(val begin: String, val end: String, val page: Int, val pageSize: Int)

class CardHistory(nowMillis: Long) {
    val todayMillis: Long = SchoolCalendar.startOfDay(nowMillis)
    private val finished = mutableListOf<CardRecord>()
    private val current = mutableListOf<CardRecord>()
    private var readFrom: String? = null
    private val unsure = mutableSetOf<String>()
    private val mayRepeat = mutableSetOf<String>()
    private var rangeEnd = 0
    private var page = 1
    private var emptyRanges = 0
    private var shortOfTotal = false
    private var shortCut: String? = null
    private var wrongTotal = false
    var reachedEnd: Boolean = false
        private set

    val records: List<CardRecord>
        get() = WeChatPairs.merged(finished + current) { isRead(it) }

    val readThrough: String? get() = cutDay ?: readFrom

    private val rangeBegin: Int get() = minOf(rangeEnd + RANGE_DAYS, MAX_DAYS_BACK) - 1

    private fun day(back: Int): String = SchoolCalendar.dayString(SchoolCalendar.addDays(todayMillis, -back))

    val nextQuery: CardHistoryQuery?
        get() = if (reachedEnd) null else CardHistoryQuery(day(rangeBegin), day(rangeEnd), page, PAGE_SIZE)

    private val cutDay: String?
        get() {
            val dated = current.filter { it.momentMillis != null }
            if (dated.isEmpty() || !newestFirst(dated)) return null
            return dated.minOfOrNull { trimmed(it.date) }
        }

    fun hasRead(throughDay: String): Boolean {
        if (reachedEnd) return true
        return readFrom?.let { it <= throughDay } ?: false
    }

    fun isComplete(day: String): Boolean {
        if (day in mayRepeat || day in unsure) return false
        return isRead(day)
    }

    fun isRead(day: String): Boolean {
        readFrom?.let { if (day >= it) return true }
        if (reachedEnd || day < day(rangeBegin) || day > day(rangeEnd)) return false
        val cut = cutDay ?: return false
        return if (shortOfTotal) shortCut?.let { day > it } ?: false else day > cut
    }

    fun receive(answer: CardRecordPage, query: CardHistoryQuery) {
        val expected = nextQuery ?: return
        if (query != expected) return
        val fresh = answer.rows.filter { row -> current.none { it.isSameRecord(row) } }
        current += fresh
        for (row in fresh) {
            if (row.cannotBeToldApart) mayRepeat += trimmed(row.date)
        }
        val total = answer.total
        if (total != null && (query.page - 1) * query.pageSize + answer.rows.size > total) {
            wrongTotal = true
        }
        val last: Boolean = if (total != null && !wrongTotal) {
            val priorNominal = (query.page - 1) * query.pageSize
            val expectedOnPage = minOf(query.pageSize, maxOf(total - priorNominal, 0))
            if (answer.rows.size < expectedOnPage && !shortOfTotal) {
                shortOfTotal = true
                shortCut = cutDay
            }
            answer.rows.isEmpty() || query.page * query.pageSize >= total
        } else {
            answer.rows.size < query.pageSize
        }
        val stuck = !last && (fresh.isEmpty() || query.page >= MAX_PAGES_PER_RANGE)
        if (!last && !stuck) {
            page += 1
            return
        }
        if (stuck || shortOfTotal || wrongTotal) {
            val cut = if (shortOfTotal) shortCut else cutDay
            for (back in rangeEnd..rangeBegin) {
                val d = day(back)
                if (cut == null || d <= cut) unsure += d
            }
        }
        emptyRanges = if (current.isEmpty()) emptyRanges + 1 else 0
        finished += current
        current.clear()
        readFrom = day(rangeBegin)
        rangeEnd += RANGE_DAYS
        page = 1
        shortOfTotal = false
        shortCut = null
        wrongTotal = false
        if (emptyRanges >= EMPTY_RANGES_BEFORE_END || rangeEnd >= MAX_DAYS_BACK) {
            reachedEnd = true
        }
    }

    fun snapshotCopy(): CardHistory = CardHistory(todayMillis).also { copy ->
        copy.finished.addAll(finished)
        copy.current.addAll(current)
        copy.readFrom = readFrom
        copy.unsure.addAll(unsure)
        copy.mayRepeat.addAll(mayRepeat)
        copy.rangeEnd = rangeEnd
        copy.page = page
        copy.emptyRanges = emptyRanges
        copy.shortOfTotal = shortOfTotal
        copy.shortCut = shortCut
        copy.wrongTotal = wrongTotal
        copy.reachedEnd = reachedEnd
    }

    data class LoadResult(val history: CardHistory, val failure: Throwable? = null)

    companion object {
        const val RANGE_DAYS = 14
        const val PAGE_SIZE = 50
        const val EMPTY_RANGES_BEFORE_END = 6
        const val MAX_PAGES_PER_RANGE = 20
        const val MAX_DAYS_BACK = 730

        fun trimmed(text: String): String = text.filterNot(Char::isWhitespace)

        fun newestFirst(rows: List<CardRecord>): Boolean =
            rows.zipWithNext().all { (a, b) -> trimmed(a.date) >= trimmed(b.date) }

        suspend fun loadMore(
            history: CardHistory,
            fetch: suspend (CardHistoryQuery) -> CardRecordPage
        ): LoadResult {
            val h = history.snapshotCopy()
            while (true) {
                val query = h.nextQuery ?: break
                try {
                    val answer = fetch(query)
                    val before = h.records.size
                    h.receive(answer, query)
                    if (h.records.size > before) break
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    return LoadResult(h, t)
                }
            }
            return LoadResult(h, null)
        }

        suspend fun loadThrough(
            history: CardHistory,
            targetDay: String,
            fetch: suspend (CardHistoryQuery) -> CardRecordPage
        ): LoadResult {
            val h = history.snapshotCopy()
            while (!h.hasRead(targetDay)) {
                val query = h.nextQuery ?: break
                try {
                    val answer = fetch(query)
                    h.receive(answer, query)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    return LoadResult(h, t)
                }
            }
            return LoadResult(h, null)
        }
    }
}

sealed interface CardSpend {
    data class Paid(val day: String, val amountFen: Int) : CardSpend
    data object MoneyIn : CardSpend
    data class Unsure(val day: String?) : CardSpend

    companion object {
        fun of(record: CardRecord): CardSpend {
            val day = CardHistory.trimmed(record.date)
            if (record.momentMillis == null) {
                val readable = day.takeIf { it.length == 8 && it.all { ch -> ch in '0'..'9' } }
                return Unsure(readable)
            }
            return when (record.flow) {
                CardFlow.MONEY_OUT -> Paid(day, record.amountFen)
                CardFlow.MONEY_IN -> MoneyIn
                CardFlow.UNKNOWN -> Unsure(day)
            }
        }
    }
}

data class CardDayItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val kind: CardRecordKind,
    val flow: CardFlow,
    val amountFen: Int,
    val paidWithWeChat: Boolean,
    val momentMillis: Long
)

data class CardDay(
    val id: String,
    val title: String,
    val items: List<CardDayItem>,
    val totalFen: Int?
) {
    val totalText: String? get() = totalFen?.let { "花了 ¥${formatFenYuan(it)}" }
}

data class CardDaySpend(val day: String, val amountFen: Int)

object CardDays {
    fun yesterdaySpend(history: CardHistory, nowMillis: Long): CardDaySpend? {
        val day = SchoolCalendar.dayString(SchoolCalendar.addDays(nowMillis, -1))
        if (day > SchoolCalendar.dayString(history.todayMillis) || !history.isComplete(day)) return null
        val (totalFen, _) = spending(day, history.records) ?: return null
        return CardDaySpend(day, totalFen)
    }

    fun groups(history: CardHistory, nowMillis: Long): List<CardDay> {
        val records = history.records
        val dated = records.mapIndexedNotNull { idx, r ->
            val ms = r.momentMillis ?: return@mapIndexedNotNull null
            val dayId = SchoolCalendar.dayString(ms)
            val merchant = MerchantName.clean(r.title)
            val displayTitle = merchant ?: r.kind.title
            val clock = SchoolCalendar.clock(ms)
            val subtitle = buildString {
                append(clock)
                if (merchant != null && merchant != r.kind.title) append(" · ${r.kind.title}")
                if (r.paidWithWeChat) append(" · 微信支付")
            }
            dayId to CardDayItem(
                id = "${dayId}_${idx}_${r.time}_${r.amountFen}",
                title = displayTitle,
                subtitle = subtitle,
                kind = r.kind,
                flow = r.flow,
                amountFen = r.amountFen,
                paidWithWeChat = r.paidWithWeChat,
                momentMillis = ms
            )
        }.sortedByDescending { it.second.momentMillis }

        val grouped = linkedMapOf<String, MutableList<CardDayItem>>()
        for ((dayId, item) in dated) {
            grouped.getOrPut(dayId) { mutableListOf() }.add(item)
        }
        return grouped.map { (dayId, items) ->
            val totalFen = if (history.isComplete(dayId)) {
                spending(dayId, records)?.takeIf { it.second }?.first
            } else null
            val dayMs = SchoolCalendar.parseDayMillis(dayId) ?: items.first().momentMillis
            CardDay(
                id = dayId,
                title = title(dayMs, nowMillis),
                items = items,
                totalFen = totalFen
            )
        }
    }

    /** Returns (totalFen, paid) or null when unsure. */
    fun spending(day: String, records: List<CardRecord>): Pair<Int, Boolean>? {
        var total = 0
        var paid = false
        for (record in records) {
            when (val s = CardSpend.of(record)) {
                is CardSpend.Paid -> {
                    if (s.day == day) {
                        total += s.amountFen
                        paid = true
                    }
                }
                CardSpend.MoneyIn -> Unit
                is CardSpend.Unsure -> if (s.day == null || s.day == day) return null
            }
        }
        return total to paid
    }

    fun title(dayMillis: Long, nowMillis: Long): String {
        val dayStr = SchoolCalendar.dayString(dayMillis)
        val todayStr = SchoolCalendar.dayString(nowMillis)
        if (dayStr == todayStr) return "今天"
        val yesterdayStr = SchoolCalendar.dayString(SchoolCalendar.addDays(nowMillis, -1))
        if (dayStr == yesterdayStr) return "昨天"
        val year = SchoolCalendar.yearOf(dayMillis)
        val prefix = if (year == SchoolCalendar.yearOf(nowMillis)) "" else "${year}年"
        return "$prefix${SchoolCalendar.dayTitle(dayMillis)} ${SchoolCalendar.weekday(dayMillis)}"
    }
}

object TermStart {
    const val EARLY_DAYS = 28

    fun defaultStart(todayMillis: Long): Long {
        val year = SchoolCalendar.yearOf(todayMillis)
        val month = SchoolCalendar.monthOf(todayMillis)
        return when (month) {
            in 3..8 -> SchoolCalendar.dateMillis(year, 3, 1)
            in 9..12 -> SchoolCalendar.dateMillis(year, 9, 1)
            else -> SchoolCalendar.dateMillis(year - 1, 9, 1)
        }
    }

    private fun termOf(dayMillis: Long): Long {
        val shifted = SchoolCalendar.addDays(dayMillis, EARLY_DAYS)
        return defaultStart(shifted)
    }

    fun isActive(customMillis: Long, todayMillis: Long): Boolean {
        val day = SchoolCalendar.startOfDay(customMillis)
        val now = SchoolCalendar.startOfDay(todayMillis)
        if (day > now) return false
        val own = termOf(day)
        val next = SchoolCalendar.addMonths(own, 6)
        return now < next
    }

    fun start(todayMillis: Long, customMillis: Long? = null): Long =
        if (customMillis != null && isActive(customMillis, todayMillis)) {
            SchoolCalendar.startOfDay(customMillis)
        } else {
            defaultStart(todayMillis)
        }
}

enum class SpendSpan(val rawValue: String, val days: Int?, val label: String) {
    WEEK("week", 7, "近 7 天"),
    MONTH("month", 30, "近 30 天"),
    TERM("term", null, "本学期");

    companion object {
        fun fromRaw(raw: String?): SpendSpan = entries.firstOrNull { it.rawValue == raw } ?: WEEK
    }
}

object SpendCategories {
    val all: List<CardRecordKind> = CardRecordKind.entries.filter { it != CardRecordKind.TOP_UP }
    val defaultIncluded: Set<CardRecordKind> = all.filter { it != CardRecordKind.ELECTRICITY }.toSet()
}

data class SpendBar(
    val id: String,
    val days: List<String>,
    val spentFen: Int,
    val unsure: Boolean,
    val isCurrent: Boolean,
    val axisLabel: String?
)

data class SpendShare(
    val kind: CardRecordKind,
    val spentFen: Int,
    val fraction: Double,
    val included: Boolean
)

data class SpendStats(
    val span: SpendSpan,
    val totalFen: Int,
    val dailyAverageFen: Int,
    val versusPreviousFen: Int?,
    val bars: List<SpendBar>,
    val shares: List<SpendShare>,
    val unsureDays: Int,
    val coveredFrom: String?,
    val termStart: String?
) {
    val isEmpty: Boolean get() = totalFen == 0

    companion object {
        private data class DayEntry(val id: String, val millis: Long)

        fun firstDayNeeded(span: SpendSpan, todayMillis: Long, termStartMillis: Long): String {
            val now = SchoolCalendar.startOfDay(todayMillis)
            val days = span.days
                ?: return SchoolCalendar.dayString(minOf(SchoolCalendar.startOfDay(termStartMillis), now))
            return SchoolCalendar.dayString(SchoolCalendar.addDays(now, -(2 * days - 1)))
        }

        fun make(
            span: SpendSpan,
            history: CardHistory,
            termStartMillis: Long,
            included: Set<CardRecordKind> = SpendCategories.all.toSet(),
            nowMillis: Long? = null
        ): SpendStats? {
            val today = history.todayMillis
            val wallToday = SchoolCalendar.startOfDay(nowMillis ?: today)
            val isCurrentDay = SchoolCalendar.dayString(today) == SchoolCalendar.dayString(wallToday)
            val first = span.days?.let { SchoolCalendar.addDays(today, -(it - 1)) }
                ?: minOf(SchoolCalendar.startOfDay(termStartMillis), today)
            val spanDays = dayList(first, today)
            val firstId = spanDays.firstOrNull()?.id ?: return null
            if (!history.hasRead(firstId)) return null
            val lastId = spanDays.last().id

            val records = history.records
            val spentOn = mutableMapOf<String, Int>()
            val byKind = mutableMapOf<CardRecordKind, Int>()
            val doubtful = mutableSetOf<String>()
            var oldest: String? = null

            for (record in records) {
                val day = CardHistory.trimmed(record.date)
                val readableDay = day.length == 8 && day.all { it in '0'..'9' }
                if (readableDay && (oldest == null || day < oldest)) oldest = day
                val named = CardRecordKind.of(record)
                val kind = if (named == CardRecordKind.TOP_UP) CardRecordKind.OTHER else named
                when (val s = CardSpend.of(record)) {
                    CardSpend.MoneyIn -> Unit
                    is CardSpend.Unsure -> if (s.day != null && kind in included) doubtful += s.day
                    is CardSpend.Paid -> {
                        if (day in firstId..lastId) byKind[kind] = (byKind[kind] ?: 0) + s.amountFen
                        if (kind in included) spentOn[day] = (spentOn[day] ?: 0) + s.amountFen
                    }
                }
            }

            val coveredFrom = if (history.reachedEnd) oldest?.takeIf { it > firstId } else null
            fun isUnsure(day: String): Boolean {
                if (coveredFrom != null && day < coveredFrom) return false
                return day in doubtful || !history.isComplete(day)
            }

            val covered = spanDays.filter { coveredFrom == null || it.id >= coveredFrom }
            val total = covered.sumOf { spentOn[it.id] ?: 0 }

            var versusPrevious: Int? = null
            val spanDayCount = span.days
            if (spanDayCount != null && coveredFrom == null) {
                val prevFirst = SchoolCalendar.addDays(today, -(2 * spanDayCount - 1))
                val prevLast = SchoolCalendar.addDays(today, -spanDayCount)
                val previous = dayList(prevFirst, prevLast).map { it.id }
                val stopsInside = history.reachedEnd && (oldest == null || oldest > previous.first())
                if (!stopsInside && previous.all { history.isComplete(it) && it !in doubtful }) {
                    versusPrevious = total - previous.sumOf { spentOn[it] ?: 0 }
                }
            }

            val todayId = SchoolCalendar.dayString(today)
            val mutableBars = if (spanDayCount != null) {
                spanDays.mapIndexed { i, day ->
                    SpendBar(
                        id = day.id,
                        days = listOf(day.id),
                        spentFen = spentOn[day.id] ?: 0,
                        unsure = isUnsure(day.id),
                        isCurrent = isCurrentDay && day.id == todayId,
                        axisLabel = dayLabel(span, i, spanDays.size, day.millis)
                    )
                }.toMutableList()
            } else {
                weekBars(spanDays, spentOn, ::isUnsure, isCurrentDay).toMutableList()
            }
            if (mutableBars.isNotEmpty()) {
                val lastIdx = mutableBars.lastIndex
                val lastBar = mutableBars[lastIdx]
                val updatedLabel = when {
                    isCurrentDay -> if (span == SpendSpan.TERM) "本周" else "今天"
                    span == SpendSpan.MONTH -> SchoolCalendar.dayTitle(today)
                    span == SpendSpan.TERM && lastBar.axisLabel == null -> SchoolCalendar.dayTitle(today)
                    else -> lastBar.axisLabel
                }
                mutableBars[lastIdx] = lastBar.copy(axisLabel = updatedLabel)
            }

            for (kind in SpendCategories.all) {
                if (kind !in included && kind !in byKind) byKind[kind] = 0
            }
            val onlyLeftOut = total == 0 && byKind.any { (k, v) -> k !in included && v > 0 }
            if (onlyLeftOut) {
                for (kind in SpendCategories.all) {
                    if (kind in included && kind !in byKind) byKind[kind] = 0
                }
            }
            val shares = byKind.entries
                .filter { (k, v) -> v > 0 || k !in included || onlyLeftOut }
                .sortedWith(
                    compareBy<Map.Entry<CardRecordKind, Int>> { it.key == CardRecordKind.OTHER }
                        .thenByDescending { it.value }
                        .thenBy { it.key.ordinal }
                )
                .map { (k, v) ->
                    val counted = k in included
                    SpendShare(
                        kind = k,
                        spentFen = v,
                        fraction = if (counted && total > 0) v.toDouble() / total.toDouble() else 0.0,
                        included = counted
                    )
                }

            return SpendStats(
                span = span,
                totalFen = total,
                dailyAverageFen = dividedRounding(total, maxOf(covered.size, 1)),
                versusPreviousFen = versusPrevious,
                bars = mutableBars,
                shares = shares,
                unsureDays = covered.count { isUnsure(it.id) },
                coveredFrom = coveredFrom,
                termStart = if (span == SpendSpan.TERM) firstId else null
            )
        }

        private fun dayList(firstMillis: Long, lastMillis: Long): List<DayEntry> {
            val out = mutableListOf<DayEntry>()
            var cur = SchoolCalendar.startOfDay(firstMillis)
            val end = SchoolCalendar.startOfDay(lastMillis)
            while (cur <= end) {
                out += DayEntry(SchoolCalendar.dayString(cur), cur)
                cur = SchoolCalendar.addDays(cur, 1)
            }
            return out
        }

        private fun dayLabel(span: SpendSpan, index: Int, count: Int, dayMillis: Long): String? =
            if (span == SpendSpan.WEEK) SchoolCalendar.shortWeekday(dayMillis)
            else if (index == 0 || index == count / 2) SchoolCalendar.dayTitle(dayMillis)
            else null

        private fun weekBars(
            days: List<DayEntry>,
            spentOn: Map<String, Int>,
            unsure: (String) -> Boolean,
            isCurrentDay: Boolean
        ): List<SpendBar> {
            val weeks = mutableListOf<MutableList<DayEntry>>()
            for (day in days) {
                if (weeks.isEmpty() || SchoolCalendar.dayOfWeek(day.millis) == Calendar.MONDAY) {
                    weeks += mutableListOf(day)
                } else {
                    weeks.last() += day
                }
            }
            var lastMonth: Int? = null
            return weeks.map { week ->
                val month = SchoolCalendar.monthOf(week.first().millis)
                val label = if (month == lastMonth) null else "${month}月"
                lastMonth = month
                val ids = week.map { it.id }
                SpendBar(
                    id = ids.first(),
                    days = ids,
                    spentFen = ids.sumOf { spentOn[it] ?: 0 },
                    unsure = ids.any(unsure),
                    isCurrent = isCurrentDay && week.last().id == days.last().id,
                    axisLabel = label
                )
            }
        }

        fun dividedRounding(fen: Int, days: Int): Int {
            require(days > 0)
            val absFen = kotlin.math.abs(fen.toLong())
            val d = days.toLong()
            val q = ((2L * absFen + d) / (2L * d)).toInt()
            return if (fen < 0) -q else q
        }
    }
}

fun formatFenYuan(fen: Int): String =
    BigDecimal(fen).movePointLeft(2).setScale(2, RoundingMode.HALF_UP).toPlainString()

fun parseYuanToFen(raw: String): Int {
    val trimmed = raw.trim()
    require(trimmed.matches(Regex("[+-]?([0-9]+(\\.[0-9]*)?|\\.[0-9]+)"))) { "金额格式异常" }
    val bd = BigDecimal(trimmed).movePointRight(2).setScale(0, RoundingMode.HALF_UP)
    require(bd >= BigDecimal(Int.MIN_VALUE) && bd <= BigDecimal(Int.MAX_VALUE)) { "金额超出范围" }
    return bd.intValueExact()
}
