package java.util.concurrent.atomic

// One thread in the browser: atomics are plain boxes.

class AtomicInteger(private var v: Int = 0) {
    fun get() = v
    fun set(n: Int) { v = n }
    fun incrementAndGet() = ++v
    fun decrementAndGet() = --v
    fun getAndIncrement() = v++
    fun getAndDecrement() = v--
    fun addAndGet(d: Int): Int { v += d; return v }
    fun getAndAdd(d: Int): Int { val o = v; v += d; return o }
    fun getAndSet(n: Int): Int { val o = v; v = n; return o }
    fun compareAndSet(expect: Int, update: Int) = (v == expect).also { if (it) v = update }
    fun updateAndGet(f: (Int) -> Int): Int { v = f(v); return v }
    fun toInt() = v
    override fun toString() = v.toString()
}

class AtomicLong(private var v: Long = 0) {
    fun get() = v
    fun set(n: Long) { v = n }
    fun incrementAndGet() = ++v
    fun decrementAndGet() = --v
    fun getAndIncrement() = v++
    fun addAndGet(d: Long): Long { v += d; return v }
    fun getAndAdd(d: Long): Long { val o = v; v += d; return o }
    fun getAndSet(n: Long): Long { val o = v; v = n; return o }
    fun compareAndSet(expect: Long, update: Long) = (v == expect).also { if (it) v = update }
    fun updateAndGet(f: (Long) -> Long): Long { v = f(v); return v }
    fun toLong() = v
    override fun toString() = v.toString()
}

class AtomicBoolean(private var v: Boolean = false) {
    fun get() = v
    fun set(n: Boolean) { v = n }
    fun getAndSet(n: Boolean): Boolean { val o = v; v = n; return o }
    fun compareAndSet(expect: Boolean, update: Boolean) = (v == expect).also { if (it) v = update }
    override fun toString() = v.toString()
}

class AtomicReference<T>(private var v: T) {
    fun get() = v
    fun set(n: T) { v = n }
    fun getAndSet(n: T): T { val o = v; v = n; return o }
    fun compareAndSet(expect: T, update: T) = (v === expect).also { if (it) v = update }
    fun updateAndGet(f: (T) -> T): T { v = f(v); return v }
    override fun toString() = v.toString()
}
