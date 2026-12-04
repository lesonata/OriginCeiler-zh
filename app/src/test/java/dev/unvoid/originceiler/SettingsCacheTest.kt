package dev.unvoid.originceiler

import org.junit.Test
import org.junit.Assert.*
import org.junit.Before
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap

/**
 * SettingsCache 单元测试
 * 
 * 由于 SettingsCache 依赖 Android Context 和 Settings.Global，
 * 这里使用模拟类测试核心缓存逻辑。完整功能测试需要在设备上执行。
 * 
 * @see Requirements 2.18, 2.19
 */
class SettingsCacheTest {

    /**
     * 模拟的缓存实现，用于测试核心逻辑
     */
    class MockCache {
        private val cache = ConcurrentHashMap<String, Int>()
        private val listeners = ConcurrentHashMap<String, MutableList<() -> Unit>>()
        private var readCount = AtomicInteger(0)
        
        fun getInt(key: String, default: Int, source: () -> Int): Int {
            val cached = cache[key]
            if (cached != null) return cached
            
            readCount.incrementAndGet()
            val value = source()
            cache[key] = value
            return value
        }
        
        fun invalidate(key: String) {
            cache.remove(key)
            listeners[key]?.forEach { it() }
        }
        
        fun clear() {
            cache.clear()
        }
        
        fun addListener(key: String, listener: () -> Unit) {
            listeners.getOrPut(key) { mutableListOf() }.add(listener)
        }
        
        fun getReadCount() = readCount.get()
        fun getCacheSize() = cache.size
    }
    
    private lateinit var mockCache: MockCache
    
    @Before
    fun setUp() {
        mockCache = MockCache()
    }
    
    @Test
    fun `test cache hit - second read should not call source`() {
        var sourceValue = 100
        
        // First read - should call source
        val first = mockCache.getInt("test_key", 0) { sourceValue }
        assertEquals(100, first)
        assertEquals(1, mockCache.getReadCount())
        
        // Change source value
        sourceValue = 200
        
        // Second read - should return cached value, not call source
        val second = mockCache.getInt("test_key", 0) { sourceValue }
        assertEquals(100, second) // Still 100 from cache
        assertEquals(1, mockCache.getReadCount()) // No additional read
    }
    
    @Test
    fun `test cache invalidate - next read should call source`() {
        var sourceValue = 100
        
        // First read
        mockCache.getInt("test_key", 0) { sourceValue }
        assertEquals(1, mockCache.getReadCount())
        
        // Invalidate
        mockCache.invalidate("test_key")
        
        // Change source value
        sourceValue = 200
        
        // Next read should call source again
        val value = mockCache.getInt("test_key", 0) { sourceValue }
        assertEquals(200, value) // New value
        assertEquals(2, mockCache.getReadCount()) // Additional read
    }
    
    @Test
    fun `test clear - all cache entries should be removed`() {
        mockCache.getInt("key1", 0) { 1 }
        mockCache.getInt("key2", 0) { 2 }
        mockCache.getInt("key3", 0) { 3 }
        
        assertEquals(3, mockCache.getCacheSize())
        
        mockCache.clear()
        
        assertEquals(0, mockCache.getCacheSize())
    }
    
    @Test
    fun `test addListener - callback should be invoked on invalidate`() {
        var callbackCount = 0
        
        mockCache.addListener("test_key") { callbackCount++ }
        mockCache.addListener("test_key") { callbackCount++ }
        
        mockCache.invalidate("test_key")
        
        assertEquals(2, callbackCount) // Both listeners called
    }
    
    @Test
    fun `test multiple keys - independent caching`() {
        mockCache.getInt("key1", 0) { 100 }
        mockCache.getInt("key2", 0) { 200 }
        
        assertEquals(2, mockCache.getReadCount())
        assertEquals(2, mockCache.getCacheSize())
        
        // Invalidate only key1
        mockCache.invalidate("key1")
        
        assertEquals(1, mockCache.getCacheSize())
        
        // key2 should still be cached
        val key2Value = mockCache.getInt("key2", 0) { 999 }
        assertEquals(200, key2Value) // From cache
        assertEquals(2, mockCache.getReadCount()) // No additional read
    }
    
    @Test
    fun `test thread safety - concurrent reads should not corrupt cache`() {
        val threads = mutableListOf<Thread>()
        val results = ConcurrentHashMap<Int, Int>()
        
        // 10 threads reading same key
        repeat(10) { threadId ->
            threads.add(Thread {
                val value = mockCache.getInt("shared_key", 0) { 42 }
                results[threadId] = value
            })
        }
        
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        
        // All threads should get same value
        results.values.forEach { assertEquals(42, it) }
    }
    
    @Test
    fun `test listener not called for unrelated key`() {
        var callbackCount = 0
        
        mockCache.addListener("key1") { callbackCount++ }
        
        mockCache.invalidate("key2") // Different key
        
        assertEquals(0, callbackCount) // Listener not called
    }
}