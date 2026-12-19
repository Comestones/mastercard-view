package com.comestones.mastercardview

import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.TreeMap

private fun checkRejected(action: () -> Unit) {
    try {
        action()
        error("Invalid data accepted")
    } catch (_: IllegalArgumentException) {
    }
}

private fun checkSchedule() {
    fun time(stamp: String) = OffsetDateTime.parse("2026-12-" + stamp + ":00+08:00").toInstant()
    fun at(stamp: String) = CheckSchedule(time(stamp))
    fun expect(stamp: String, data: Rates, due: Boolean, next: String) {
        val clock = at(stamp)
        check(clock.due(data) == due) { "Unexpected check at $stamp" }
        check(clock.nextMillis(data) == time(next).toEpochMilli()) { "Unexpected next time at $stamp" }
    }

    val day = at("19T08:00").day
    val old = sortedMapOf(day - 1 to 14_924_930)
    val unchanged = sortedMapOf(day to 14_924_930)
    val previous = Rates().merge(old, day - 1, 3)
    expect("19T07:59", Rates(), true, "19T08:00")
    expect("19T07:59", previous, false, "19T08:00")
    expect("19T08:00", previous, true, "19T18:00")
    // Simulate an upgrade from v1.0 that fetched yesterday's quote earlier today.
    val v1 = previous.merge(old, day).also { it.week = true }.encode()
    v1[1] = 1
    val legacy = Rates.decode(v1)
    check(legacy.week && legacy.quotes == previous.quotes)
    expect("19T10:00", legacy, true, "19T18:00")
    val morning = Rates.decode(legacy.merge(old, day, 1).encode())
    expect("19T08:01", morning, false, "19T18:00")
    expect("19T17:59", morning, false, "19T18:00")
    expect("19T18:00", morning, true, "19T22:00")
    val evening = Rates.decode(morning.merge(old, day, 2).encode())
    expect("19T21:59", evening, false, "19T22:00")
    expect("19T22:00", evening, true, "20T08:00")
    expect("19T22:40", previous, true, "20T08:00")
    val late = Rates.decode(evening.merge(old, day, 3).encode())
    expect("19T23:59", late, false, "20T08:00")
    expect("20T00:00", late, false, "20T08:00")
    expect("20T08:00", late, true, "20T18:00")
    val ready = Rates.decode(morning.merge(unchanged, day, 1).encode())
    check(ready.week && ready.change() == "0.00%")
    expect("19T08:04", ready, false, "20T08:00")
    expect("19T18:00", ready, false, "20T08:00")
    expect("19T22:00", ready, false, "20T08:00")
    expect("20T08:00", ready, true, "20T18:00")
    val yearEnd = CheckSchedule(java.time.Instant.parse("2026-12-31T15:59:59Z"))
    check(yearEnd.nextMillis(late) == java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli())
    println("PASS: Beijing 08/18/22, deduplication, late checks, v1 cache, same-rate publication, rollover")
}

fun main(args: Array<String>) {
    checkSchedule()
    val day = LocalDate.of(2026, 12, 16).toEpochDay().toInt()
    val sample = """
        <h1>万事达(MasterCard)美元卡的人民币历史汇率及走势</h1>
        <table><tr><td>2026年12月17日</td><td>0.11111111</td></tr></table>
        <table class="table card-history-data-table">
          <tr><td align="center">2026年12月16日</td><td>0.14914020</td><td>消费1000人民币</td></tr>
          <tr><td>2026年12月15日</td><td>0.1493407</td></tr>
        </table>
    """
    val history = Kylc.parse(sample)
    val first = Rates().merge(history, day + 1)
    check(first.quotes.size == 2 && first.quotes.lastKey() == day)
    check(first.rateText() == "0.14914020" && first.change() == "↘ 0.13%")
    check(first.encode().contentEquals(first.merge(history, day + 1).encode()))
    val corrected = first.merge(Kylc.parse(sample.replace("0.14914020", "0.14934070")), day + 1)
    check(corrected.quotes.size == 2 && corrected.change() == "0.00%")
    val gap = corrected.merge(sortedMapOf(day + 2 to 14_950_000), day + 2)
    check(gap.change() == null)
    checkRejected { gap.merge(history, day + 2) }
    checkRejected { first.merge(history, day - 1) }
    checkRejected { Kylc.parse(sample.replace("人民币", "港币")) }
    checkRejected { Kylc.parse(sample.replace("12月16", "02月30")) }
    checkRejected { Kylc.parse(sample.substringBeforeLast("</table>")) }
    checkRejected { Kylc.parse("<html>unavailable</html>") }
    checkRejected { Rates.decode(first.encode().copyOf(11)) }

    var state = Rates()
    for (offset in 0..1095) {
        val values = TreeMap<Int, Int>()
        values[day + offset] = 14_000_000 + offset
        state = Rates.decode(state.merge(values, day + offset).encode())
        check(state.encode().size <= 256)
    }
    check(state.encode().size == 256 && state.visible().size == 31)
    state.week = true
    check(Rates.decode(state.encode()).visible().size == 7)
    check(state.quotes.lastKey() - state.quotes.firstKey() == 30)
    println("PASS: parsing, precision, correction, gaps, invalid data, 1096 daily updates, 7/31 days, 256 B limit")
    if ("--live" in args) {
        val rows = Kylc.fetch()
        val now = CheckSchedule()
        val snapshot = Rates().merge(rows, now.day, now.slot)
        check(rows.size >= 7 && snapshot.visible().size in 7..31)
        println("LIVE: " + LocalDate.ofEpochDay(rows.lastKey().toLong()) + " 1 CNY = " +
            snapshot.rateText() + " USD, " + rows.size + " dates, " + snapshot.encode().size + " bytes")
    }
}
