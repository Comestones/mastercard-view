package com.comestones.mastercardview

import java.time.LocalDate
import java.util.TreeMap

private fun checkRejected(action: () -> Unit) {
    try {
        action()
        error("Invalid data accepted")
    } catch (_: IllegalArgumentException) {
    }
}

fun main(args: Array<String>) {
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
        val snapshot = Rates().merge(rows, today())
        check(rows.size >= 7 && snapshot.visible().size in 7..31)
        println("LIVE: " + LocalDate.ofEpochDay(rows.lastKey().toLong()) + " 1 CNY = " +
            snapshot.rateText() + " USD, " + rows.size + " dates, " + snapshot.encode().size + " bytes")
    }
}
