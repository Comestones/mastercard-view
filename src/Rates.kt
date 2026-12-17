package com.comestones.mastercardview

import java.io.IOException
import java.net.URL
import java.nio.ByteBuffer
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.SortedMap
import java.util.TreeMap
import java.util.regex.Pattern
import javax.net.ssl.HttpsURLConnection

const val SOURCE = "https://www.kylc.com/huilv/cardtrend/mastercard/usd/cny.html"
private const val DAY_COUNT = 31
private const val FORMAT = 0x4d01

fun today(): Int = LocalDate.now(ZoneId.of("Asia/Shanghai")).toEpochDay().toInt()

// Keys are epoch days. Values are USD per CNY in units of 10^-8.
class Rates(
    val quotes: TreeMap<Int, Int> = TreeMap(),
    var week: Boolean = false,
    val synced: Int = 0
) {
    fun merge(incoming: SortedMap<Int, Int>, day: Int): Rates {
        require(incoming.isNotEmpty() && incoming.lastKey() <= day)
        require(quotes.isEmpty() || incoming.lastKey() >= quotes.lastKey())
        val merged = TreeMap(quotes)
        merged.putAll(incoming)
        merged.headMap(merged.lastKey() - DAY_COUNT + 1).clear()
        return Rates(merged, week, day)
    }

    fun visible(): Map<Int, Int> = if (week && quotes.isNotEmpty()) {
        quotes.tailMap(quotes.lastKey() - 6)
    } else quotes

    fun rateText(): String = String.format(Locale.US, "0.%08d", quotes.lastEntry()!!.value)

    fun change(): String? {
        val last = quotes.lastEntry() ?: return null
        val yesterday = quotes[last.key - 1] ?: return null
        val delta = last.value - yesterday
        val arrow = if (delta > 0) "↗ " else if (delta < 0) "↘ " else ""
        return arrow + String.format(Locale.US, "%.2f%%", kotlin.math.abs(delta) * 100.0 / yesterday)
    }

    // One versioned 8-byte header + at most 31 (date, rate) pairs.
    fun encode(): ByteArray {
        require(quotes.size <= DAY_COUNT)
        val out = ByteBuffer.allocate(8 + quotes.size * 8)
        out.putShort(FORMAT.toShort()).put(if (week) 1.toByte() else 0.toByte())
        out.put(quotes.size.toByte()).putInt(synced)
        for ((date, rate) in quotes) out.putInt(date).putInt(rate)
        return out.array()
    }

    companion object {
        fun decode(bytes: ByteArray): Rates {
            require(bytes.size in 8..256)
            val buf = ByteBuffer.wrap(bytes)
            require(buf.short.toInt() == FORMAT)
            val mode = buf.get().toInt()
            val count = buf.get().toInt()
            val sync = buf.int
            require(mode in 0..1 && count * 8 == buf.remaining())
            val rows = TreeMap<Int, Int>()
            repeat(count) {
                val date = buf.int
                val value = buf.int
                require(date in 1..sync && value in 1..99_999_999)
                rows[date] = value
            }
            require(count == rows.size && (count == 0 || rows.lastKey() - rows.firstKey() < DAY_COUNT))
            return Rates(rows, mode == 1, sync)
        }
    }
}

object Kylc {
    private val table = Pattern.compile("""(?is)<table\b[^>]*\bcard-history-data-table\b[^>]*>""")
    private val row = Pattern.compile(
        """(?is)<tr\b[^>]*>\s*<td\b[^>]*>\s*(\d{4})年(\d{1,2})月(\d{1,2})日\s*</td>\s*""" +
            """<td\b[^>]*>\s*0\.(\d{1,8})\s*</td>"""
    )

    fun parse(html: String): TreeMap<Int, Int> {
        require(html.contains("美元卡的人民币") && html.contains("MasterCard", ignoreCase = true))
        val start = table.matcher(html)
        require(start.find())
        val end = html.indexOf("</table>", start.end(), ignoreCase = true)
        require(end > start.end())
        val m = row.matcher(html).region(start.end(), end)
        val result = TreeMap<Int, Int>()
        while (m.find()) {
            val date = try {
                LocalDate.of(m.group(1)!!.toInt(), m.group(2)!!.toInt(), m.group(3)!!.toInt())
            } catch (bad: DateTimeException) {
                throw IllegalArgumentException(bad)
            }
            val value = m.group(4)!!.padEnd(8, '0').toInt()
            require(value > 0)
            result[date.toEpochDay().toInt()] = value
        }
        require(result.isNotEmpty())
        return result
    }

    fun fetch(): TreeMap<Int, Int> {
        val connection = URL(SOURCE).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 12_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "MastercardView/1.0 (Android)")
            if (connection.responseCode != 200) throw IOException("HTTP " + connection.responseCode)
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val html = StringBuilder()
                val buffer = CharArray(4096)
                var start = -1
                while (html.length < 512 * 1024) {
                    val length = reader.read(buffer)
                    if (length < 0) break
                    html.append(buffer, 0, length)
                    if (start < 0) {
                        val match = table.matcher(html)
                        if (match.find()) start = match.end()
                    }
                    if (start >= 0 && html.indexOf("</table>", start) >= 0) break
                }
                return parse(html.toString())
            }
        } finally {
            connection.disconnect()
        }
    }
}
