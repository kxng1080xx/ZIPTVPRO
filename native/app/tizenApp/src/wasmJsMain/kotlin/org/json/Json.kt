// org.json for the Samsung TV build: the subset shared/ uses, same behaviour (opt* defaults, numbers as
// Int/Long/Double, NULL, put(null) removes). The apps use the real library (Android built-in / org.json:json).
package org.json

class JSONException(message: String) : RuntimeException(message)

private fun wrap(v: Any?): Any? = when (v) {
    null -> null
    JSONObject.NULL, is JSONObject, is JSONArray, is String, is Boolean, is Int, is Long, is Double -> v
    is Float -> v.toDouble()
    is Short -> v.toInt()
    is Byte -> v.toInt()
    is Number -> v.toDouble()
    is Char -> v.toString()
    is Map<*, *> -> JSONObject(v)
    is Collection<*> -> JSONArray(v)
    is Array<*> -> JSONArray(v.toList())
    is Enum<*> -> v.name
    else -> v.toString()
}

private fun numString(n: Number): String = when (n) {
    is Double -> if (n.isFinite() && n == kotlin.math.floor(n) && kotlin.math.abs(n) < 1e15) n.toLong().toString() + ".0" else n.toString()
    else -> n.toString()
}

private fun Any?.toInt(default: Int): Int = when (this) {
    is Number -> toInt()
    is String -> trim().toDoubleOrNull()?.toInt() ?: default
    else -> default
}
private fun Any?.toLong(default: Long): Long = when (this) {
    is Long -> this
    is Number -> toDouble().let { if (this is Int) toLong() else it.toLong() }
    is String -> trim().toLongOrNull() ?: trim().toDoubleOrNull()?.toLong() ?: default
    else -> default
}
private fun Any?.toDouble(default: Double): Double = when (this) {
    is Number -> toDouble()
    is String -> trim().toDoubleOrNull() ?: default
    else -> default
}
private fun Any?.toBool(default: Boolean): Boolean = when (this) {
    is Boolean -> this
    is String -> when (lowercase()) { "true" -> true; "false" -> false; else -> default }
    else -> default
}
private fun Any?.asString(): String? = when (this) {
    null, JSONObject.NULL -> null
    is Number -> numString(this)
    else -> toString()
}

class JSONObject() {
    internal val map = LinkedHashMap<String, Any?>()

    constructor(source: String) : this() {
        val v = Parser(source).value()
        if (v !is JSONObject) throw JSONException("A JSONObject text must begin with '{'")
        map.putAll(v.map)
    }
    constructor(m: Map<*, *>) : this() {
        for ((k, v) in m) if (k != null && v != null) map[k.toString()] = wrap(v)
    }

    object NULL {
        override fun toString() = "null"
        override fun equals(other: Any?) = other == null || other === this
        override fun hashCode() = 0
    }

    fun put(key: String, value: Any?): JSONObject { if (value == null) map.remove(key) else map[key] = wrap(value); return this }
    fun put(key: String, value: Boolean): JSONObject = put(key, value as Any?)
    fun put(key: String, value: Int): JSONObject = put(key, value as Any?)
    fun put(key: String, value: Long): JSONObject = put(key, value as Any?)
    fun put(key: String, value: Double): JSONObject = put(key, value as Any?)
    fun put(key: String, value: Float): JSONObject = put(key, value as Any?)
    fun put(key: String, value: Collection<*>?): JSONObject = put(key, value as Any?)
    fun put(key: String, value: Map<*, *>?): JSONObject = put(key, value as Any?)
    fun putOpt(key: String?, value: Any?): JSONObject { if (key != null && value != null) put(key, value); return this }
    fun accumulate(key: String, value: Any?): JSONObject {
        when (val cur = map[key]) {
            null -> put(key, if (value is JSONArray) JSONArray().put(value) else value)
            is JSONArray -> cur.put(value)
            else -> map[key] = JSONArray().put(cur).put(value)
        }
        return this
    }

    fun opt(key: String?): Any? = if (key == null) null else map[key]
    fun get(key: String): Any = map[key] ?: throw JSONException("JSONObject[\"$key\"] not found.")
    fun has(key: String): Boolean = map.containsKey(key)
    fun isNull(key: String): Boolean = map[key].let { it == null || it === NULL }
    fun remove(key: String): Any? = map.remove(key)
    fun keys(): MutableIterator<String> = map.keys.toMutableList().iterator()
    fun keySet(): MutableSet<String> = map.keys
    fun length(): Int = map.size
    fun isEmpty(): Boolean = map.isEmpty()
    fun names(): JSONArray? = if (map.isEmpty()) null else JSONArray(map.keys.toList())
    fun toMap(): MutableMap<String, Any?> = map.mapValuesTo(LinkedHashMap()) { (_, v) -> unwrap(v) }

    fun optString(key: String): String = optString(key, "")
    fun optString(key: String, fallback: String?): String = map[key].asString() ?: fallback ?: ""
    fun optInt(key: String, fallback: Int = 0): Int = map[key].toInt(fallback)
    fun optLong(key: String, fallback: Long = 0L): Long = map[key].toLong(fallback)
    fun optDouble(key: String, fallback: Double = Double.NaN): Double = map[key].toDouble(fallback)
    fun optBoolean(key: String, fallback: Boolean = false): Boolean = map[key].toBool(fallback)
    fun optJSONObject(key: String): JSONObject? = map[key] as? JSONObject
    fun optJSONArray(key: String): JSONArray? = map[key] as? JSONArray
    fun optNumber(key: String): Number? = map[key] as? Number

    fun getString(key: String): String = (get(key) as? String) ?: throw JSONException("JSONObject[\"$key\"] is not a string.")
    fun getInt(key: String): Int = get(key).let { v -> if (v is Number || v is String) v.toInt(Int.MIN_VALUE).also { if (it == Int.MIN_VALUE && v !is Number) throw JSONException("JSONObject[\"$key\"] is not an int.") } else throw JSONException("JSONObject[\"$key\"] is not an int.") }
    fun getLong(key: String): Long = get(key).let { v -> if (v is Number || (v is String && v.trim().toDoubleOrNull() != null)) v.toLong(0L) else throw JSONException("JSONObject[\"$key\"] is not a long.") }
    fun getDouble(key: String): Double = get(key).let { v -> if (v is Number || (v is String && v.trim().toDoubleOrNull() != null)) v.toDouble(0.0) else throw JSONException("JSONObject[\"$key\"] is not a number.") }
    fun getBoolean(key: String): Boolean = get(key).let { v -> if (v is Boolean) v else if (v is String && v.lowercase() in setOf("true", "false")) v.lowercase() == "true" else throw JSONException("JSONObject[\"$key\"] is not a Boolean.") }
    fun getJSONObject(key: String): JSONObject = get(key) as? JSONObject ?: throw JSONException("JSONObject[\"$key\"] is not a JSONObject.")
    fun getJSONArray(key: String): JSONArray = get(key) as? JSONArray ?: throw JSONException("JSONObject[\"$key\"] is not a JSONArray.")

    override fun toString(): String = StringBuilder().also { write(this, it, 0, 0) }.toString()
    fun toString(indentFactor: Int): String = StringBuilder().also { write(this, it, indentFactor, 0) }.toString()
    override fun equals(other: Any?) = other is JSONObject && other.map == map
    override fun hashCode() = map.hashCode()

    companion object {
        fun quote(s: String?): String = StringBuilder().also { quoteTo(s ?: "", it) }.toString()
        fun wrap(o: Any?): Any? = org.json.wrap(o)
        fun getNames(o: JSONObject): Array<String>? = if (o.map.isEmpty()) null else o.map.keys.toTypedArray()
    }
}

class JSONArray() : Iterable<Any?> {
    internal val list = ArrayList<Any?>()

    constructor(source: String) : this() {
        val v = Parser(source).value()
        if (v !is JSONArray) throw JSONException("A JSONArray text must start with '['")
        list.addAll(v.list)
    }
    constructor(c: Collection<*>?) : this() { c?.forEach { list.add(wrap(it) ?: JSONObject.NULL) } }
    constructor(a: Any?) : this() {
        when (a) {
            is Collection<*> -> a.forEach { list.add(wrap(it) ?: JSONObject.NULL) }
            is Array<*> -> a.forEach { list.add(wrap(it) ?: JSONObject.NULL) }
            is JSONArray -> list.addAll(a.list)
            null -> {}
            else -> throw JSONException("JSONArray initial value should be a string or collection or array.")
        }
    }

    fun length(): Int = list.size
    fun isEmpty(): Boolean = list.isEmpty()
    override fun iterator(): Iterator<Any?> = list.iterator()
    fun put(value: Any?): JSONArray { list.add(wrap(value) ?: JSONObject.NULL); return this }
    fun put(value: Boolean): JSONArray = put(value as Any?)
    fun put(value: Int): JSONArray = put(value as Any?)
    fun put(value: Long): JSONArray = put(value as Any?)
    fun put(value: Double): JSONArray = put(value as Any?)
    fun put(index: Int, value: Any?): JSONArray {
        if (index < 0) throw JSONException("JSONArray[$index] not found.")
        while (list.size < index) list.add(JSONObject.NULL)
        if (index == list.size) list.add(wrap(value) ?: JSONObject.NULL) else list[index] = wrap(value) ?: JSONObject.NULL
        return this
    }
    fun putAll(c: Collection<*>): JSONArray { c.forEach { put(it) }; return this }
    fun remove(index: Int): Any? = if (index in list.indices) list.removeAt(index) else null
    fun opt(index: Int): Any? = list.getOrNull(index)
    fun get(index: Int): Any = list.getOrNull(index) ?: throw JSONException("JSONArray[$index] not found.")
    fun isNull(index: Int): Boolean = opt(index).let { it == null || it === JSONObject.NULL }
    fun optString(index: Int): String = optString(index, "")
    fun optString(index: Int, fallback: String?): String = opt(index).asString() ?: fallback ?: ""
    fun optInt(index: Int, fallback: Int = 0): Int = opt(index).toInt(fallback)
    fun optLong(index: Int, fallback: Long = 0L): Long = opt(index).toLong(fallback)
    fun optDouble(index: Int, fallback: Double = Double.NaN): Double = opt(index).toDouble(fallback)
    fun optBoolean(index: Int, fallback: Boolean = false): Boolean = opt(index).toBool(fallback)
    fun optJSONObject(index: Int): JSONObject? = opt(index) as? JSONObject
    fun optJSONArray(index: Int): JSONArray? = opt(index) as? JSONArray
    fun getString(index: Int): String = get(index) as? String ?: throw JSONException("JSONArray[$index] is not a String.")
    fun getInt(index: Int): Int = get(index).let { if (it is Number || it is String) it.toInt(0) else throw JSONException("JSONArray[$index] is not a number.") }
    fun getLong(index: Int): Long = get(index).let { if (it is Number || it is String) it.toLong(0L) else throw JSONException("JSONArray[$index] is not a number.") }
    fun getDouble(index: Int): Double = get(index).let { if (it is Number || it is String) it.toDouble(0.0) else throw JSONException("JSONArray[$index] is not a number.") }
    fun getBoolean(index: Int): Boolean = get(index).toBool(false)
    fun getJSONObject(index: Int): JSONObject = get(index) as? JSONObject ?: throw JSONException("JSONArray[$index] is not a JSONObject.")
    fun getJSONArray(index: Int): JSONArray = get(index) as? JSONArray ?: throw JSONException("JSONArray[$index] is not a JSONArray.")
    fun toList(): MutableList<Any?> = list.mapTo(ArrayList()) { unwrap(it) }
    fun join(separator: String): String = list.joinToString(separator) { StringBuilder().also { b -> write(it, b, 0, 0) }.toString() }

    override fun toString(): String = StringBuilder().also { write(this, it, 0, 0) }.toString()
    fun toString(indentFactor: Int): String = StringBuilder().also { write(this, it, indentFactor, 0) }.toString()
    override fun equals(other: Any?) = other is JSONArray && other.list == list
    override fun hashCode() = list.hashCode()
}

private fun unwrap(v: Any?): Any? = when (v) {
    JSONObject.NULL -> null
    is JSONObject -> v.toMap()
    is JSONArray -> v.toList()
    else -> v
}

private fun quoteTo(s: String, b: StringBuilder) {
    b.append('"')
    var prev = ' '
    for (c in s) {
        when (c) {
            '"' -> b.append("\\\"")
            '\\' -> b.append("\\\\")
            '/' -> if (prev == '<') b.append("\\/") else b.append('/')
            '\b' -> b.append("\\b")
            '\t' -> b.append("\\t")
            '\n' -> b.append("\\n")
            '\u000C' -> b.append("\\f")
            '\r' -> b.append("\\r")
            else -> if (c < ' ' || c in '\u0080'..'\u009f' || c in '\u2000'..'\u20ff') {
                b.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            } else b.append(c)
        }
        prev = c
    }
    b.append('"')
}

private fun write(v: Any?, b: StringBuilder, indent: Int, level: Int) {
    fun nl(l: Int) { if (indent > 0) { b.append('\n'); repeat(l * indent) { b.append(' ') } } }
    when (v) {
        null, JSONObject.NULL -> b.append("null")
        is String -> quoteTo(v, b)
        is Boolean -> b.append(v)
        is Double -> b.append(if (v.isFinite()) numString(v).removeSuffix(".0").let { if (it.contains('e') || it.contains('E')) v.toString() else it } else "null")
        is Number -> b.append(v.toString())
        is JSONObject -> {
            b.append('{')
            var first = true
            for ((k, x) in v.map) {
                if (!first) b.append(',')
                first = false
                nl(level + 1)
                quoteTo(k, b); b.append(if (indent > 0) ": " else ":")
                write(x, b, indent, level + 1)
            }
            if (!first) nl(level)
            b.append('}')
        }
        is JSONArray -> {
            b.append('[')
            v.list.forEachIndexed { i, x ->
                if (i > 0) b.append(',')
                nl(level + 1)
                write(x, b, indent, level + 1)
            }
            if (v.list.isNotEmpty()) nl(level)
            b.append(']')
        }
        else -> quoteTo(v.toString(), b)
    }
}

/** Lenient like org.json's tokener: strict JSON plus unquoted values it would accept. */
private class Parser(private val s: String) {
    private var i = 0

    fun value(): Any? {
        ws()
        if (i >= s.length) throw JSONException("A JSON text must begin with '{' or '['")
        return when (val c = s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"', '\'' -> str(c)
            else -> bare()
        }
    }

    private fun ws() {
        while (i < s.length) {
            val c = s[i]
            if (c == '\uFEFF' || c.isWhitespace()) i++
            else if (c == '/' && i + 1 < s.length && s[i + 1] == '/') { while (i < s.length && s[i] != '\n') i++ }
            else if (c == '/' && i + 1 < s.length && s[i + 1] == '*') { i = s.indexOf("*/", i + 2).let { if (it < 0) s.length else it + 2 } }
            else break
        }
    }

    private fun obj(): JSONObject {
        val o = JSONObject()
        i++
        ws()
        if (i < s.length && s[i] == '}') { i++; return o }
        while (true) {
            ws()
            val key = when (val c = s.getOrNull(i)) {
                '"', '\'' -> str(c)
                null -> throw JSONException("A JSONObject text must end with '}'")
                else -> bare().toString()
            }
            ws()
            if (s.getOrNull(i) != ':') throw JSONException("Expected a ':' after a key at $i")
            i++
            val v = value()
            if (v != null) o.map[key] = v
            ws()
            when (s.getOrNull(i)) {
                ',', ';' -> { i++; ws(); if (s.getOrNull(i) == '}') { i++; return o } }
                '}' -> { i++; return o }
                else -> throw JSONException("Expected a ',' or '}' at $i")
            }
        }
    }

    private fun arr(): JSONArray {
        val a = JSONArray()
        i++
        ws()
        if (i < s.length && s[i] == ']') { i++; return a }
        while (true) {
            ws()
            if (s.getOrNull(i) == ',') { a.list.add(JSONObject.NULL); i++; continue }
            a.list.add(value() ?: JSONObject.NULL)
            ws()
            when (s.getOrNull(i)) {
                ',' -> { i++; ws(); if (s.getOrNull(i) == ']') { i++; return a } }
                ']' -> { i++; return a }
                else -> throw JSONException("Expected a ',' or ']' at $i")
            }
        }
    }

    private fun str(q: Char): String {
        i++
        val b = StringBuilder()
        while (true) {
            if (i >= s.length) throw JSONException("Unterminated string")
            val c = s[i++]
            when {
                c == q -> return b.toString()
                c == '\\' -> {
                    when (val e = s[i++]) {
                        'b' -> b.append('\b'); 't' -> b.append('\t'); 'n' -> b.append('\n')
                        'f' -> b.append('\u000C'); 'r' -> b.append('\r')
                        'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> b.append(e)
                    }
                }
                else -> b.append(c)
            }
        }
    }

    private fun bare(): Any {
        val start = i
        while (i < s.length && s[i] !in ",:]}/\\\"[{;=#" && !s[i].isWhitespace()) i++
        val t = s.substring(start, i).trim()
        if (t.isEmpty()) throw JSONException("Missing value at $start")
        return when {
            t.equals("true", true) -> true
            t.equals("false", true) -> false
            t.equals("null", true) -> JSONObject.NULL
            else -> number(t) ?: t
        }
    }

    private fun number(t: String): Any? {
        val c = t[0]
        if (!(c.isDigit() || c == '-')) return null
        if (t.any { it == '.' || it == 'e' || it == 'E' }) return t.toDoubleOrNull()
        val l = t.toLongOrNull() ?: return t.toDoubleOrNull()
        return if (l in Int.MIN_VALUE..Int.MAX_VALUE) l.toInt() else l
    }
}
