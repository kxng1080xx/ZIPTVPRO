package java.util.concurrent

// One thread in the browser: the concurrent collections are the plain ones.

class ConcurrentHashMap<K, V> private constructor(private val m: HashMap<K, V>) : MutableMap<K, V> by m {
    constructor() : this(HashMap())
    constructor(initialCapacity: Int) : this(HashMap(initialCapacity))
    constructor(src: Map<out K, V>) : this(HashMap(src))
    override fun toString() = m.toString()
    override fun equals(other: Any?) = m == other
    override fun hashCode() = m.hashCode()
    fun putIfAbsent(key: K, value: V): V? = get(key) ?: run { put(key, value); null }
    fun computeIfAbsent(key: K, f: (K) -> V): V = get(key) ?: f(key).also { put(key, it) }
    fun compute(key: K, f: (K, V?) -> V?): V? = f(key, get(key)).also { if (it == null) remove(key) else put(key, it) }
    fun computeIfPresent(key: K, f: (K, V) -> V?): V? = get(key)?.let { f(key, it) }.also { if (it == null) remove(key) else put(key, it) }
    fun merge(key: K, value: V, f: (V, V) -> V?): V? = (get(key)?.let { f(it, value) } ?: value).also { if (it == null) remove(key) else put(key, it) }
    fun getOrDefault(key: K, def: V): V = get(key) ?: def
    fun replace(key: K, value: V): V? = if (containsKey(key)) put(key, value) else null
    fun remove(key: K, value: V): Boolean = (get(key) == value).also { if (it) remove(key) }
    fun forEach(action: (K, V) -> Unit) = entries.toList().forEach { action(it.key, it.value) }
    fun keys(): Iterator<K> = keys.toList().iterator()
    fun elements(): Iterator<V> = values.toList().iterator()
    companion object {
        fun <K> newKeySet(): MutableSet<K> = HashSet()
    }
}

class ConcurrentLinkedQueue<E> private constructor(private val l: ArrayList<E>) : MutableList<E> by l {
    constructor() : this(ArrayList())
    fun offer(e: E) = add(e)
    fun poll(): E? = removeFirstOrNull()
    fun peek(): E? = firstOrNull()
}

class CopyOnWriteArrayList<E> private constructor(private val l: ArrayList<E>) : MutableList<E> by l {
    constructor() : this(ArrayList())
    constructor(c: Collection<E>) : this(ArrayList(c))
    override fun toString() = l.toString()
}

enum class TimeUnit(private val ms: Double) {
    NANOSECONDS(1e-6), MICROSECONDS(1e-3), MILLISECONDS(1.0), SECONDS(1e3), MINUTES(6e4), HOURS(3.6e6), DAYS(8.64e7);
    fun toMillis(d: Long): Long = (d * ms).toLong()
    fun toSeconds(d: Long): Long = (d * ms / 1e3).toLong()
    fun toMinutes(d: Long): Long = (d * ms / 6e4).toLong()
    fun toHours(d: Long): Long = (d * ms / 3.6e6).toLong()
    fun toDays(d: Long): Long = (d * ms / 8.64e7).toLong()
    fun toNanos(d: Long): Long = (d * ms * 1e6).toLong()
    fun toMicros(d: Long): Long = (d * ms * 1e3).toLong()
}

class CancellationException(message: String? = null) : IllegalStateException(message)
class TimeoutException(message: String? = null) : Exception(message)
class ExecutionException(message: String? = null, cause: Throwable? = null) : Exception(message, cause)
