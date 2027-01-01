package com.ziptv.core

import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import kotlin.js.Promise

/** The core compiled to WebAssembly (native/core/src/web.rs), as host.js exposes it. */
@PublishedApi
internal external object ZiptvCore {
    fun core_new(ty: String, args: String): String
    fun core_call(handle: Int, method: String, args: String): String
    fun core_call_async(handle: Int, method: String, args: String): Promise<JsString>
    fun core_fn(name: String, args: String): String
    fun core_free(handle: Int)
}

/** The catalog's calls, answered by the app's worker (host.js). */
@PublishedApi
internal external object ZiptvRemote {
    fun create(handle: Int, args: String)
    fun call(handle: Int, method: String, args: String): Promise<JsArray<JsString>>
    fun free(handle: Int)
}

/** A core reply: {"ok": …} or {"err": {kind, message}}. */
@Serializable
@PublishedApi
internal class Reply<T>(val ok: T? = null, val err: ReplyError? = null)
@Serializable
@PublishedApi
internal class ReplyError(val kind: String = "", val message: String = "Core error")

internal external object ZiptvHost {
    fun setCallbacks(f: (Int, String, String) -> String)
}

/** The apps' LanServer, as far as a TV has one: the app's background service (service.js), asked through host.js. */
internal object TvService {
    fun port(): UShort = jsPort().toUShort()
    fun throughput(): ULong = jsThroughput().toLong().toULong()
    suspend fun probe(url: String, headers: String, bytes: UInt, timeoutMs: UInt): SourceProbe =
        Core.json.decodeFromString(serializer<SourceProbe>(), jsProbe(url, headers, bytes.toInt(), timeoutMs.toInt()).await<JsString>().toString())
}
private fun jsPort(): Int = js("ZiptvHost.port()")
private fun jsThroughput(): Double = js("ZiptvHost.throughput()")
private fun jsProbe(url: String, headers: String, bytes: Int, ms: Int): Promise<JsString> = js("ZiptvHost.probe(url, headers, bytes, ms)")

/** What the generated ziptv_core.kt calls: JSON in, {"ok": …} or {"err": {kind, message}} out. */
@PublishedApi
internal object Core {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = true }

    private val callbacks = HashMap<Int, Any>()
    private var nextCallback = 1

    init {
        ZiptvHost.setCallbacks { id, method, args ->
            val o = callbacks[id] ?: return@setCallbacks "null"
            val list = (json.parseToJsonElement(args) as? JsonArray)?.toList() ?: emptyList()
            dispatchCallback(o, method, list).toString()
        }
    }

    inline fun <reified T> enc(v: T): JsonElement = json.encodeToJsonElement(serializer<T>(), v)

    inline fun <reified T> dec(e: JsonElement): T =
        if (T::class == Unit::class) Unit as T else json.decodeFromJsonElement(serializer<T>(), e)

    fun callbackId(o: Any): Int = nextCallback++.also { callbacks[it] = o }

    fun construct(ty: String, args: List<JsonElement>): Int = unwrap(ZiptvCore.core_new(ty, JsonArray(args).toString())).jsonPrimitive.int

    inline fun <reified T> call(handle: Int, method: String, args: List<JsonElement>): T =
        read(ZiptvCore.core_call(handle, method, JsonArray(args).toString()))

    suspend inline fun <reified T> callAsync(handle: Int, method: String, args: List<JsonElement>): T =
        read(ZiptvCore.core_call_async(handle, method, JsonArray(args).toString()).await<JsString>().toString())

    inline fun <reified T> fn(name: String, args: List<JsonElement>): T = read(ZiptvCore.core_fn(name, JsonArray(args).toString()))

    private val remotes = HashSet<Int>()
    fun remoteCreate(handle: Int, args: List<JsonElement>) { remotes += handle; ZiptvRemote.create(handle, JsonArray(args).toString()) }

    /** Whole lists ("every movie") are read once per catalog: turning 3 MB of them into objects takes a TV seconds. */
    val whole = HashMap<String, Any?>()
    val wholeLock = Mutex()

    suspend inline fun <reified T> callRemote(handle: Int, method: String, args: List<JsonElement>): T {
        if (method == "Provider.sync" || method == "Provider.load") return fetchRemote<T>(handle, method, args).also { whole.clear() }
        if (args.size != 1 || args[0] != JsonNull) return fetchRemote(handle, method, args)
        val key = "$handle $method"
        return wholeLock.withLock {
            @Suppress("UNCHECKED_CAST")
            if (key in whole) whole[key] as T else fetchRemote<T>(handle, method, args).also { whole[key] = it }
        }
    }

    suspend inline fun <reified T> fetchRemote(handle: Int, method: String, args: List<JsonElement>): T {
        val parts = ZiptvRemote.call(handle, method, JsonArray(args).toString()).await<JsArray<JsString>>()
        if (parts.length == 1) return read(parts[0].toString())
        val all = ArrayList<Any?>()
        for (i in 1 until parts.length) {
            all.addAll(json.decodeFromString(serializer<T>(), parts[i].toString()) as List<*>)
            delay(1) // a frame and a key press between parts
        }
        @Suppress("UNCHECKED_CAST")
        return all as T
    }

    /** Straight into the result, without a JSON tree in between. */
    inline fun <reified T> read(reply: String): T {
        val r = json.decodeFromString(Reply.serializer(serializer<T>()), reply)
        r.err?.let { throw error(it.kind, it.message) }
        return if (T::class == Unit::class) Unit as T else r.ok as T
    }

    fun error(kind: String, msg: String): Exception = when (kind) {
        "Network" -> CoreException.Network(msg)
        "Auth" -> CoreException.Auth(msg)
        "Storage" -> CoreException.Storage(msg)
        else -> IllegalStateException(msg)
    }

    fun free(handle: Int) { if (remotes.remove(handle)) ZiptvRemote.free(handle); ZiptvCore.core_free(handle) }

    fun unwrap(reply: String): JsonElement {
        val o = json.parseToJsonElement(reply).jsonObject
        o["ok"]?.let { return it }
        val e = o["err"]?.jsonObject ?: return JsonNull
        val msg = e["message"]?.jsonPrimitive?.content ?: "Core error"
        throw error(e["kind"]?.jsonPrimitive?.content.orEmpty(), msg)
    }
}
