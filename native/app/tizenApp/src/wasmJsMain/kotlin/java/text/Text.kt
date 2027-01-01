@file:OptIn(ExperimentalWasmJsInterop::class)

package java.text

import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.epochOf
import java.util.fieldsOf

// SimpleDateFormat for the patterns the app uses: y M d E H h m s S a, quoted literals. English names.

open class DateFormat {
    open var timeZone: TimeZone = TimeZone.getDefault()
    open fun format(d: Date): String = SimpleDateFormat("h:mm a").also { it.timeZone = timeZone }.format(d)
    open fun format(epochMs: Long): String = format(Date(epochMs))
    open fun parse(s: String): Date? = null

    companion object {
        const val FULL = 0; const val LONG = 1; const val MEDIUM = 2; const val SHORT = 3
        fun getTimeInstance(style: Int = MEDIUM): DateFormat = SimpleDateFormat(if (style == SHORT) "h:mm a" else "h:mm:ss a")
        fun getTimeInstance(style: Int, @Suppress("UNUSED_PARAMETER") l: Locale): DateFormat = getTimeInstance(style)
        fun getDateInstance(style: Int = MEDIUM): DateFormat = SimpleDateFormat(if (style == SHORT) "M/d/yy" else "MMM d, yyyy")
        fun getDateInstance(style: Int, @Suppress("UNUSED_PARAMETER") l: Locale): DateFormat = getDateInstance(style)
        fun getDateTimeInstance(): DateFormat = SimpleDateFormat("MMM d, yyyy h:mm:ss a")
    }
}

class ParseException(message: String, val errorOffset: Int) : Exception(message)

class SimpleDateFormat(private val pattern: String, @Suppress("UNUSED_PARAMETER") locale: Locale = Locale.getDefault()) : DateFormat() {
    private sealed interface Part
    private class Lit(val s: String) : Part
    private class Field(val c: Char, val n: Int) : Part

    private val parts: List<Part> = buildList {
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\'' -> {
                    val end = pattern.indexOf('\'', i + 1).let { if (it < 0) pattern.length else it }
                    add(Lit(if (end == i + 1) "'" else pattern.substring(i + 1, end)))
                    i = end + 1
                }
                c.isLetter() -> {
                    var j = i
                    while (j < pattern.length && pattern[j] == c) j++
                    add(Field(c, j - i)); i = j
                }
                else -> { add(Lit(c.toString())); i++ }
            }
        }
    }

    override fun format(d: Date): String {
        val f = fieldsOf(d.time, timeZone.zone)
        val sb = StringBuilder()
        for (p in parts) when (p) {
            is Lit -> sb.append(p.s)
            is Field -> sb.append(when (p.c) {
                'y', 'Y', 'u' -> if (p.n == 2) (f.year % 100).toString().padStart(2, '0') else f.year.toString().padStart(p.n, '0')
                'M', 'L' -> when { p.n >= 4 -> MONTHS[f.month]; p.n == 3 -> MONTHS[f.month].take(3); else -> (f.month + 1).toString().padStart(p.n, '0') }
                'd' -> f.day.toString().padStart(p.n, '0')
                'E' -> if (p.n >= 4) DAYS[f.weekday] else DAYS[f.weekday].take(3)
                'H' -> f.hour.toString().padStart(p.n, '0')
                'k' -> (if (f.hour == 0) 24 else f.hour).toString().padStart(p.n, '0')
                'h' -> (if (f.hour % 12 == 0) 12 else f.hour % 12).toString().padStart(p.n, '0')
                'K' -> (f.hour % 12).toString().padStart(p.n, '0')
                'm' -> f.minute.toString().padStart(p.n, '0')
                's' -> f.second.toString().padStart(p.n, '0')
                'S' -> f.millis.toString().padStart(3, '0').take(p.n.coerceAtLeast(1)).padEnd(p.n, '0')
                'a' -> if (f.hour < 12) "AM" else "PM"
                'z', 'Z', 'X' -> if (timeZone.zone == "UTC") (if (p.c == 'X') "Z" else "+0000") else ""
                else -> ""
            })
        }
        return sb.toString()
    }

    /** Numeric fields, month names and literals; null when the text doesn't fit (Java throws ParseException). */
    override fun parse(s: String): Date? {
        var y = 1970; var mo = 0; var d = 1; var h = 0; var mi = 0; var sec = 0; var ms = 0; var pm: Boolean? = null
        var i = 0
        for ((k, p) in parts.withIndex()) {
            when (p) {
                is Lit -> { if (!s.startsWith(p.s, i)) throw ParseException("Unparseable date: \"$s\"", i); i += p.s.length }
                is Field -> {
                    if (p.c == 'a') {
                        val t = s.substring(i).take(2).uppercase(); pm = t == "PM"; i += 2; continue
                    }
                    if ((p.c == 'M' && p.n >= 3) || p.c == 'E') {
                        val rest = s.substring(i)
                        val names = if (p.c == 'M') MONTHS else DAYS
                        val idx = names.indexOfFirst { rest.startsWith(if (p.n >= 4) it else it.take(3), ignoreCase = true) }
                        if (idx < 0) throw ParseException("Unparseable date: \"$s\"", i)
                        i += if (p.n >= 4) names[idx].length else 3
                        if (p.c == 'M') mo = idx
                        continue
                    }
                    // Adjacent numeric fields (yyyyMMdd) take exactly their width; a lone field takes all its digits.
                    val next = parts.getOrNull(k + 1)
                    val fixed = next is Field && next.c != 'a'
                    var j = i
                    while (j < s.length && s[j].isDigit() && (!fixed || j - i < p.n)) j++
                    if (j == i) throw ParseException("Unparseable date: \"$s\"", i)
                    val v = s.substring(i, j).toInt(); i = j
                    when (p.c) {
                        'y', 'Y', 'u' -> y = if (p.n == 2 && v < 100) 2000 + v else v
                        'M', 'L' -> mo = v - 1
                        'd' -> d = v
                        'H', 'k' -> h = v % 24
                        'h', 'K' -> h = v % 12
                        'm' -> mi = v
                        's' -> sec = v
                        'S' -> ms = v
                    }
                }
            }
        }
        if (pm == true) h += 12
        return Date(epochOf(y, mo, d, h, mi, sec, ms, timeZone.zone))
    }

    fun toPattern() = pattern

    private companion object {
        val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
        val DAYS = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
    }
}

private fun jsNormalize(s: String, form: String): String = js("s.normalize(form)")

object Normalizer {
    enum class Form { NFD, NFC, NFKD, NFKC }
    fun normalize(s: CharSequence, form: Form): String = jsNormalize(s.toString(), form.name)
    fun isNormalized(s: CharSequence, form: Form) = normalize(s, form) == s.toString()
}
