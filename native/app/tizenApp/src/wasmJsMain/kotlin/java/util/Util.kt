@file:OptIn(ExperimentalWasmJsInterop::class)

package java.util

// java.util dates and locales on the TV, over the browser's Date and Intl.

private fun jsNow(): Double = js("Date.now()")
private fun jsLang(): String = js("(navigator.language || 'en-US')")
private fun jsDisplayLanguage(code: String, inLang: String): String? =
    js("(() => { try { return new Intl.DisplayNames([inLang], { type: 'language' }).of(code) || null; } catch (e) { return null; } })()")

/** Calendar fields of [ms] in [tz] (null = the TV's zone): "year,month0,day,hour,minute,second,millis,weekday0". */
private fun jsFields(ms: Double, tz: String?): String = js("""(() => {
  const d = new Date(ms);
  if (tz == null) return [d.getFullYear(), d.getMonth(), d.getDate(), d.getHours(), d.getMinutes(), d.getSeconds(), d.getMilliseconds(), d.getDay()].join(',');
  if (tz === 'UTC') return [d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate(), d.getUTCHours(), d.getUTCMinutes(), d.getUTCSeconds(), d.getUTCMilliseconds(), d.getUTCDay()].join(',');
  const p = {};
  new Intl.DateTimeFormat('en-US', { timeZone: tz, hourCycle: 'h23', year: 'numeric', month: 'numeric', day: 'numeric',
    hour: 'numeric', minute: 'numeric', second: 'numeric', weekday: 'short' }).formatToParts(d).forEach(x => { p[x.type] = x.value; });
  const wd = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'].indexOf(p.weekday);
  return [+p.year, +p.month - 1, +p.day, +p.hour % 24, +p.minute, +p.second, d.getUTCMilliseconds(), wd].join(',');
})()""")
private fun jsLocalEpoch(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int, ms: Int): Double = js("new Date(y, mo, d, h, mi, s, ms).getTime()")
private fun jsUtcEpoch(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int, ms: Int): Double = js("Date.UTC(y, mo, d, h, mi, s, ms)")

internal class Fields(val f: IntArray) {
    val year get() = f[0]; val month get() = f[1]; val day get() = f[2]; val hour get() = f[3]
    val minute get() = f[4]; val second get() = f[5]; val millis get() = f[6]; val weekday get() = f[7]
}

internal fun fieldsOf(ms: Long, tz: String?) = Fields(jsFields(ms.toDouble(), tz).split(',').map { it.toInt() }.toIntArray())

/** Epoch ms of a wall-clock time in [tz]; out-of-range fields roll over like java.util.Calendar's. */
internal fun epochOf(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int, ms: Int, tz: String?): Long = when (tz) {
    null -> jsLocalEpoch(y, mo, d, h, mi, s, ms).toLong()
    "UTC" -> jsUtcEpoch(y, mo, d, h, mi, s, ms).toLong()
    else -> {
        val guess = jsUtcEpoch(y, mo, d, h, mi, s, ms).toLong()
        fun offset(at: Long) = fieldsOf(at, tz).let { f -> jsUtcEpoch(f.year, f.month, f.day, f.hour, f.minute, f.second, f.millis).toLong() - at }
        val first = guess - offset(guess)
        guess - offset(first) // second pass settles DST edges
    }
}

open class Date(val time: Long = jsNow().toLong()) : Comparable<Date> {
    fun getTime() = time
    fun before(d: Date) = time < d.time
    fun after(d: Date) = time > d.time
    override fun compareTo(other: Date) = time.compareTo(other.time)
    override fun equals(other: Any?) = other is Date && other.time == time
    override fun hashCode() = time.hashCode()
    override fun toString(): String = java.text.SimpleDateFormat("EEE MMM dd HH:mm:ss yyyy").format(this)
}

class TimeZone private constructor(internal val zone: String?, val id: String) {
    fun getID() = id
    companion object {
        fun getTimeZone(id: String): TimeZone = when (id.uppercase()) {
            "UTC", "GMT", "Z", "ETC/UTC" -> TimeZone("UTC", "UTC")
            else -> TimeZone(id, id)
        }
        fun getDefault(): TimeZone = TimeZone(null, "default")
    }
}

class Calendar private constructor(var timeZone: TimeZone) {
    var timeInMillis: Long = jsNow().toLong()
    var time: Date
        get() = Date(timeInMillis)
        set(v) { timeInMillis = v.time }
    var firstDayOfWeek = SUNDAY

    private fun fields() = fieldsOf(timeInMillis, timeZone.zone)

    fun get(field: Int): Int {
        val f = fields()
        return when (field) {
            ERA -> 1
            YEAR -> f.year
            MONTH -> f.month
            DAY_OF_MONTH -> f.day
            DAY_OF_WEEK -> f.weekday + 1
            DAY_OF_YEAR -> ((epochOf(f.year, f.month, f.day, 12, 0, 0, 0, "UTC") - epochOf(f.year, 0, 1, 12, 0, 0, 0, "UTC")) / 86_400_000L).toInt() + 1
            HOUR_OF_DAY -> f.hour
            HOUR -> f.hour % 12
            AM_PM -> if (f.hour < 12) AM else PM
            MINUTE -> f.minute
            SECOND -> f.second
            MILLISECOND -> f.millis
            else -> throw IllegalArgumentException("Calendar field $field")
        }
    }

    fun set(field: Int, value: Int) {
        val f = fields().f.copyOf()
        when (field) {
            YEAR -> f[0] = value; MONTH -> f[1] = value; DAY_OF_MONTH -> f[2] = value; HOUR_OF_DAY -> f[3] = value
            HOUR -> f[3] = (f[3] / 12) * 12 + value
            MINUTE -> f[4] = value; SECOND -> f[5] = value; MILLISECOND -> f[6] = value
            DAY_OF_WEEK -> f[2] += value - 1 - f[7]
            DAY_OF_YEAR -> { f[1] = 0; f[2] = value }
            else -> throw IllegalArgumentException("Calendar field $field")
        }
        timeInMillis = epochOf(f[0], f[1], f[2], f[3], f[4], f[5], f[6], timeZone.zone)
    }

    fun set(year: Int, month: Int, day: Int) { set(YEAR, year); set(MONTH, month); set(DAY_OF_MONTH, day) }
    fun set(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0) {
        timeInMillis = epochOf(year, month, day, hour, minute, second, 0, timeZone.zone)
    }

    fun add(field: Int, amount: Int) {
        when (field) {
            MILLISECOND -> timeInMillis += amount
            SECOND -> timeInMillis += amount * 1000L
            MINUTE -> timeInMillis += amount * 60_000L
            HOUR, HOUR_OF_DAY -> timeInMillis += amount * 3_600_000L
            else -> {
                val f = fields().f.copyOf()
                when (field) {
                    YEAR -> f[0] += amount
                    MONTH -> f[1] += amount
                    DAY_OF_MONTH, DAY_OF_YEAR, DAY_OF_WEEK -> f[2] += amount
                    WEEK_OF_YEAR -> f[2] += amount * 7
                    else -> throw IllegalArgumentException("Calendar field $field")
                }
                timeInMillis = epochOf(f[0], f[1], f[2], f[3], f[4], f[5], f[6], timeZone.zone)
            }
        }
    }

    fun getActualMaximum(field: Int): Int = when (field) {
        DAY_OF_MONTH -> fields().let { f -> fieldsOf(epochOf(f.year, f.month + 1, 0, 12, 0, 0, 0, "UTC"), "UTC").day }
        else -> throw IllegalArgumentException("Calendar field $field")
    }

    fun clone(): Any = Calendar(timeZone).also { it.timeInMillis = timeInMillis }

    companion object {
        const val ERA = 0; const val YEAR = 1; const val MONTH = 2; const val WEEK_OF_YEAR = 3; const val DATE = 5
        const val DAY_OF_MONTH = 5; const val DAY_OF_YEAR = 6; const val DAY_OF_WEEK = 7; const val AM_PM = 9
        const val HOUR = 10; const val HOUR_OF_DAY = 11; const val MINUTE = 12; const val SECOND = 13; const val MILLISECOND = 14
        const val AM = 0; const val PM = 1
        const val SUNDAY = 1; const val MONDAY = 2; const val TUESDAY = 3; const val WEDNESDAY = 4; const val THURSDAY = 5
        const val FRIDAY = 6; const val SATURDAY = 7
        const val JANUARY = 0; const val DECEMBER = 11
        fun getInstance(): Calendar = Calendar(TimeZone.getDefault())
        fun getInstance(tz: TimeZone): Calendar = Calendar(tz)
        fun getInstance(@Suppress("UNUSED_PARAMETER") l: Locale): Calendar = Calendar(TimeZone.getDefault())
        fun getInstance(tz: TimeZone, @Suppress("UNUSED_PARAMETER") l: Locale): Calendar = Calendar(tz)
    }
}

class Locale(language: String, country: String = "", @Suppress("UNUSED_PARAMETER") variant: String = "") {
    val language: String = language.lowercase()
    val country: String = country.uppercase()

    /** ISO 639-2/T, like Java's (throws for an unknown code, as Java's MissingResourceException). */
    val isO3Language: String
        get() = when {
            language.isEmpty() -> ""
            language.length == 3 -> language
            else -> ISO3[language] ?: throw MissingResourceException("No 3-letter code for $language")
        }
    val displayLanguage: String get() = getDisplayLanguage(getDefault())
    fun getDisplayLanguage(inLocale: Locale): String =
        if (language.isEmpty()) "" else jsDisplayLanguage(language, inLocale.language.ifEmpty { "en" })?.takeIf { it != language } ?: language
    fun getDisplayName(inLocale: Locale) = getDisplayLanguage(inLocale)
    fun toLanguageTag(): String = if (country.isEmpty()) language.ifEmpty { "und" } else "$language-$country"
    override fun toString() = if (country.isEmpty()) language else "${language}_$country"
    override fun equals(other: Any?) = other is Locale && other.language == language && other.country == country
    override fun hashCode() = toString().hashCode()

    companion object {
        val US = Locale("en", "US")
        val UK = Locale("en", "GB")
        val ENGLISH = Locale("en")
        val ROOT = Locale("")
        val FRENCH = Locale("fr")
        val GERMAN = Locale("de")
        fun getDefault(): Locale = forLanguageTag(jsLang())
        fun forLanguageTag(tag: String): Locale = tag.split('-', '_').let { Locale(it[0], it.getOrNull(1)?.takeIf { c -> c.length == 2 }.orEmpty()) }
        fun getAvailableLocales(): Array<Locale> = ISO3.keys.map { Locale(it) }.toTypedArray()
        fun getISOLanguages(): Array<String> = ISO3.keys.toTypedArray()

        // ponytail: the common languages only; others fall back to their own code upstream.
        private val ISO3 = mapOf(
            "en" to "eng", "fr" to "fra", "de" to "deu", "es" to "spa", "it" to "ita", "pt" to "por", "nl" to "nld",
            "ru" to "rus", "pl" to "pol", "uk" to "ukr", "cs" to "ces", "sk" to "slk", "hu" to "hun", "ro" to "ron",
            "bg" to "bul", "el" to "ell", "tr" to "tur", "ar" to "ara", "he" to "heb", "fa" to "fas", "hi" to "hin",
            "bn" to "ben", "ur" to "urd", "ta" to "tam", "te" to "tel", "ml" to "mal", "kn" to "kan", "mr" to "mar",
            "pa" to "pan", "gu" to "guj", "zh" to "zho", "ja" to "jpn", "ko" to "kor", "th" to "tha", "vi" to "vie",
            "id" to "ind", "ms" to "msa", "tl" to "tgl", "sv" to "swe", "no" to "nor", "nb" to "nob", "da" to "dan",
            "fi" to "fin", "is" to "isl", "et" to "est", "lv" to "lav", "lt" to "lit", "sl" to "slv", "hr" to "hrv",
            "sr" to "srp", "bs" to "bos", "mk" to "mkd", "sq" to "sqi", "ka" to "kat", "hy" to "hye", "az" to "aze",
            "kk" to "kaz", "uz" to "uzb", "sw" to "swa", "am" to "amh", "yo" to "yor", "zu" to "zul", "af" to "afr",
            "ca" to "cat", "eu" to "eus", "gl" to "glg", "cy" to "cym", "ga" to "gle", "mt" to "mlt", "la" to "lat",
            "ne" to "nep", "si" to "sin", "km" to "khm", "lo" to "lao", "my" to "mya", "mn" to "mon", "ps" to "pus",
            "ku" to "kur", "so" to "som", "ha" to "hau", "ig" to "ibo", "be" to "bel", "tg" to "tgk",
        )
    }
}

class MissingResourceException(message: String) : RuntimeException(message)

class UUID(private val s: String) {
    override fun toString() = s
    override fun equals(other: Any?) = other is UUID && other.s == s
    override fun hashCode() = s.hashCode()
    companion object {
        fun randomUUID(): UUID {
            val b = kotlin.random.Random.nextBytes(16)
            b[6] = ((b[6].toInt() and 0x0f) or 0x40).toByte()
            b[8] = ((b[8].toInt() and 0x3f) or 0x80).toByte()
            val h = b.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            return UUID("${h.substring(0, 8)}-${h.substring(8, 12)}-${h.substring(12, 16)}-${h.substring(16, 20)}-${h.substring(20)}")
        }
        fun fromString(s: String) = UUID(s.lowercase())
    }
}

object Collections {
    fun <T> synchronizedList(l: MutableList<T>): MutableList<T> = l
    fun <K, V> synchronizedMap(m: MutableMap<K, V>): MutableMap<K, V> = m
    fun <T> synchronizedSet(s: MutableSet<T>): MutableSet<T> = s
    fun <T> emptyList(): List<T> = kotlin.collections.emptyList()
    fun <T> unmodifiableList(l: List<T>): List<T> = l
    fun <T> shuffle(l: MutableList<T>) = l.shuffle()
    fun <T : Comparable<T>> sort(l: MutableList<T>) = l.sort()
    fun <T> reverse(l: MutableList<T>) = l.reverse()
}

class Random(seed: Long = jsNow().toLong()) {
    private val r = kotlin.random.Random(seed)
    fun nextInt() = r.nextInt()
    fun nextInt(bound: Int) = r.nextInt(bound)
    fun nextLong() = r.nextLong()
    fun nextDouble() = r.nextDouble()
    fun nextBoolean() = r.nextBoolean()
    fun nextBytes(b: ByteArray) { r.nextBytes(b) }
}
