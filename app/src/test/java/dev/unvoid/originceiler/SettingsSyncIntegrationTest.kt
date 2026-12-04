package dev.unvoid.originceiler

import org.junit.Test
import org.junit.Assert.*
import org.junit.Before
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 设置同步流程集成测试
 * 
 * 测试内容：
 * 1. ContentObserver 机制：设置变化 → 缓存失效 → 下次读取获取新值
 * 2. addListener() 回调机制：设置变化 → 监听器被调用
 * 3. 缓存命中性能：热路径多次读取只首次从源读取
 * 
 * 由于是本地单元测试环境，使用模拟类测试核心逻辑。
 * 实际 ContentObserver 在设备上的触发延迟需要手动验证。
 * 
 * **Validates: Requirements 2.1, 2.2, 2.3**
 * 
 * _需要在设备上手动验证: 是_
 * - 设备验证内容：修改设置后 ContentObserver 触发延迟 < 100ms
 */
class SettingsSyncIntegrationTest {

    /**
     * 模拟 Settings.Global 存储
     * 模拟跨进程设置存储，支持值变化和观察者通知
     */
    class MockSettingsGlobal {
        private val storage = ConcurrentHashMap<String, Int>()
        private val observers = ConcurrentHashMap<String, MutableList<() -> Unit>>()
        private val readLatencyMs = 5L // 模拟跨进程调用延迟
        
        fun getInt(key: String, default: Int): Int {
            Thread.sleep(readLatencyMs) // 模拟跨进程延迟
            return storage.getOrDefault(key, default)
        }
        
        fun putInt(key: String, value: Int) {
            storage[key] = value
            // 模拟 ContentResolver 通知 observers
            notifyChange(key)
        }
        
        fun registerContentObserver(key: String, observer: () -> Unit) {
            observers.getOrPut(key) { mutableListOf() }.add(observer)
        }
        
        private fun notifyChange(key: String) {
            observers[key]?.forEach { it() }
        }
    }
    
    /**
     * 模拟 SettingsCache 的完整实现
     * 包含 ContentObserver 注册、缓存失效和监听器回调
     */
    class MockSettingsCache(private val settingsGlobal: MockSettingsGlobal) {
        private val cache = ConcurrentHashMap<String, CacheEntry>()
        private val observedKeys = ConcurrentHashMap.newKeySet<String>()
        private val listeners = ConcurrentHashMap<String, MutableList<() -> Unit>>()
        private val readFromSourceCount = AtomicInteger(0)
        
        data class CacheEntry(
            val intValue: Int,
            val timestamp: Long = System.currentTimeMillis()
        )
        
        fun getInt(key: String, default: Int): Int {
            ensureObserver(key)
            val entry = cache[key]
            if (entry != null) return entry.intValue
            
            // 缓存未命中，从源读取
            readFromSourceCount.incrementAndGet()
            val value = settingsGlobal.getInt(key, default)
            cache[key] = CacheEntry(value)
            return value
        }
        
        fun addListener(key: String, listener: () -> Unit) {
            listeners.getOrPut(key) { mutableListOf() }.add(listener)
        }
        
        fun invalidate(key: String) {
            cache.remove(key)
        }
        
        fun clear() {
            cache.clear()
        }
        
        fun getReadFromSourceCount() = readFromSourceCount.get()
        fun isCached(key: String) = cache.containsKey(key)
        
        private fun ensureObserver(key: String) {
            if (observedKeys.contains(key)) return
            observedKeys.add(key)
            
            // 注册 ContentObserver，当设置变化时：
            // 1. 移除缓存
            // 2. 通知所有监听器
            settingsGlobal.registerContentObserver(key) {
                cache.remove(key)
                listeners[key]?.forEach { it() }
            }
        }
    }
    
    private lateinit var settingsGlobal: MockSettingsGlobal
    private lateinit var settingsCache: MockSettingsCache
    
    @Before
    fun setUp() {
        settingsGlobal = MockSettingsGlobal()
        settingsCache = MockSettingsCache(settingsGlobal)
    }
    
    // ========== ContentObserver 机制测试 ==========
    
    @Test
    fun `ContentObserver - setting change triggers cache invalidation`() {
        val key = "originceiler_enabled"
        
        // 初始设置值
        settingsGlobal.putInt(key, 0)
        
        // 首次读取，建立缓存和 observer
        val initial = settingsCache.getInt(key, 0)
        assertEquals(0, initial)
        assertTrue(settingsCache.isCached(key))
        
        // 修改设置（模拟用户在模块应用中修改）
        settingsGlobal.putInt(key, 1)
        
        // 缓存应被 ContentObserver 自动失效
        assertFalse("Cache should be invalidated after setting change", settingsCache.isCached(key))
        
        // 下次读取应获取新值
        val newValue = settingsCache.getInt(key, 0)
        assertEquals(1, newValue)
    }
    
    @Test
    fun `ContentObserver - multiple settings independently observed`() {
        val key1 = "originceiler_enabled"
        val key2 = "originceiler_volume"
        val key3 = "originceiler_statusbar"
        
        // 初始化设置
        settingsGlobal.putInt(key1, 0)
        settingsGlobal.putInt(key2, 0)
        settingsGlobal.putInt(key3, 0)
        
        // 读取所有设置，建立缓存
        settingsCache.getInt(key1, 0)
        settingsCache.getInt(key2, 0)
        settingsCache.getInt(key3, 0)
        
        assertTrue(settingsCache.isCached(key1))
        assertTrue(settingsCache.isCached(key2))
        assertTrue(settingsCache.isCached(key3))
        
        // 只修改 key2
        settingsGlobal.putInt(key2, 1)
        
        // 只有 key2 的缓存应被失效
        assertTrue("key1 cache should remain", settingsCache.isCached(key1))
        assertFalse("key2 cache should be invalidated", settingsCache.isCached(key2))
        assertTrue("key3 cache should remain", settingsCache.isCached(key3))
        
        // key2 应读取新值
        assertEquals(1, settingsCache.getInt(key2, 0))
    }
    
    @Test
    fun `ContentObserver - rapid setting changes handled correctly`() {
        val key = "originceiler_scale"
        
        settingsGlobal.putInt(key, 100)
        settingsCache.getInt(key, 100)
        
        // 快速连续修改设置
        settingsGlobal.putInt(key, 90)
        settingsGlobal.putInt(key, 80)
        settingsGlobal.putInt(key, 70)
        
        // 最终读取应获取最新值
        val finalValue = settingsCache.getInt(key, 100)
        assertEquals(70, finalValue)
    }
    
    // ========== addListener 回调机制测试 ==========
    
    @Test
    fun `addListener - callback invoked on setting change`() {
        val key = "originceiler_enabled"
        val callbackInvoked = AtomicBoolean(false)
        
        settingsGlobal.putInt(key, 0)
        
        // 注册监听器
        settingsCache.addListener(key) {
            callbackInvoked.set(true)
        }
        
        // 首次读取建立 observer
        settingsCache.getInt(key, 0)
        
        // 修改设置
        settingsGlobal.putInt(key, 1)
        
        // 监听器应被调用
        assertTrue("Listener callback should be invoked", callbackInvoked.get())
    }
    
    @Test
    fun `addListener - multiple listeners for same key all invoked`() {
        val key = "originceiler_volume"
        val callback1Count = AtomicInteger(0)
        val callback2Count = AtomicInteger(0)
        val callback3Count = AtomicInteger(0)
        
        settingsGlobal.putInt(key, 0)
        
        // 注册多个监听器
        settingsCache.addListener(key) { callback1Count.incrementAndGet() }
        settingsCache.addListener(key) { callback2Count.incrementAndGet() }
        settingsCache.addListener(key) { callback3Count.incrementAndGet() }
        
        // 首次读取建立 observer
        settingsCache.getInt(key, 0)
        
        // 修改设置
        settingsGlobal.putInt(key, 1)
        
        // 所有监听器都应被调用
        assertEquals("Callback 1 should be invoked", 1, callback1Count.get())
        assertEquals("Callback 2 should be invoked", 1, callback2Count.get())
        assertEquals("Callback 3 should be invoked", 1, callback3Count.get())
    }
    
    @Test
    fun `addListener - listener for unrelated key not invoked`() {
        val key1 = "originceiler_enabled"
        val key2 = "originceiler_volume"
        val key1Callback = AtomicBoolean(false)
        
        settingsGlobal.putInt(key1, 0)
        settingsGlobal.putInt(key2, 0)
        
        // 注册 key1 的监听器
        settingsCache.addListener(key1) {
            key1Callback.set(true)
        }
        
        // 读取两个 key 建立 observer
        settingsCache.getInt(key1, 0)
        settingsCache.getInt(key2, 0)
        
        // 只修改 key2
        settingsGlobal.putInt(key2, 1)
        
        // key1 的监听器不应被调用
        assertFalse("key1 listener should NOT be invoked", key1Callback.get())
    }
    
    @Test
    fun `addListener - callback reflects updated values`() {
        val key = "originceiler_scale"
        val capturedValues = mutableListOf<Int>()
        
        settingsGlobal.putInt(key, 100)
        
        // 注册监听器，在回调中读取新值
        settingsCache.addListener(key) {
            // 注意：此时缓存已失效，读取会获取最新值
            val newValue = settingsCache.getInt(key, 100)
            capturedValues.add(newValue)
        }
        
        // 首次读取
        settingsCache.getInt(key, 100)
        
        // 连续修改设置
        settingsGlobal.putInt(key, 90)
        settingsGlobal.putInt(key, 80)
        
        // 验证监听器捕获了正确的值
        assertEquals(2, capturedValues.size)
        assertEquals(90, capturedValues[0])
        assertEquals(80, capturedValues[1])
    }
    
    // ========== 缓存命中性能测试（模拟热路径） ==========
    
    @Test
    fun `cache hit - multiple reads only first from source`() {
        val key = "originceiler_flags"
        settingsGlobal.putInt(key, 7)
        
        // 模拟热路径：多次读取同一设置
        repeat(100) {
            settingsCache.getInt(key, 0)
        }
        
        // 只有首次应从源读取
        assertEquals("Should only read from source once", 1, settingsCache.getReadFromSourceCount())
    }
    
    @Test
    fun `cache hit - MaterialOriginOsHook flags simulation`() {
        // 模拟 MaterialOriginOsHook.flags() 的三个设置
        val enabledKey = "originceiler_enabled"
        val statusBarKey = "originceiler_statusbar"
        val volumeKey = "originceiler_volume"
        
        settingsGlobal.putInt(enabledKey, 1)
        settingsGlobal.putInt(statusBarKey, 1)
        settingsGlobal.putInt(volumeKey, 0)
        
        // 模拟 flags() 被高频调用（如每帧渲染）
        repeat(1000) {
            // 每次 flags() 调用读取 3 个设置
            settingsCache.getInt(enabledKey, 0)
            settingsCache.getInt(statusBarKey, 0)
            settingsCache.getInt(volumeKey, 0)
        }
        
        // 应该只有 3 次从源读取（每个 key 一次）
        assertEquals("Should only read each key once from source", 3, settingsCache.getReadFromSourceCount())
    }
    
    @Test
    fun `cache hit - StatusBarIconScaleHook 9 settings simulation`() {
        // 模拟 StatusBarIconScaleHook 的 9 个设置
        val scaleKeys = listOf(
            "originceiler_battery_scale",
            "originceiler_battery_x",
            "originceiler_battery_text_scale",
            "originceiler_battery_text_weight",
            "originceiler_wifi_scale",
            "originceiler_wifi_x",
            "originceiler_clock_scale",
            "originceiler_clock_x",
            "originceiler_system_icons_scale"
        )
        
        scaleKeys.forEachIndexed { index, key ->
            settingsGlobal.putInt(key, 100 + index)
        }
        
        // 模拟状态栏频繁更新
        repeat(500) {
            scaleKeys.forEach { key ->
                settingsCache.getInt(key, 100)
            }
        }
        
        // 应该只有 9 次从源读取
        assertEquals("Should only read each of 9 keys once", 9, settingsCache.getReadFromSourceCount())
    }
    
    @Test
    fun `cache hit - LauncherIconPack 4 settings simulation`() {
        // 模拟 LauncherIconPack.applyEffects() 的 4 个设置
        val effectKeys = listOf(
            "originceiler_icon_scale",
            "originceiler_icon_mono",
            "originceiler_icon_invert",
            "originceiler_icon_tint"
        )
        
        effectKeys.forEachIndexed { index, key ->
            settingsGlobal.putInt(key, index)
        }
        
        // 模拟 bitmap() 被频繁调用
        repeat(200) {
            effectKeys.forEach { key ->
                settingsCache.getInt(key, 0)
            }
        }
        
        // 应该只有 4 次从源读取
        assertEquals("Should only read each of 4 keys once", 4, settingsCache.getReadFromSourceCount())
    }
    
    @Test
    fun `cache invalidate then rehit - correct read count`() {
        val key = "originceiler_enabled"
        settingsGlobal.putInt(key, 0)
        
        // 首次读取
        repeat(10) { settingsCache.getInt(key, 0) }
        assertEquals(1, settingsCache.getReadFromSourceCount())
        
        // 设置变化，缓存失效
        settingsGlobal.putInt(key, 1)
        
        // 再次读取
        repeat(10) { settingsCache.getInt(key, 0) }
        assertEquals(2, settingsCache.getReadFromSourceCount())
        
        // 最终值正确
        assertEquals(1, settingsCache.getInt(key, 0))
    }
    
    // ========== 完整设置同步流程测试 ==========
    
    @Test
    fun `full sync flow - setting change to hook read new value`() {
        val enabledKey = "originceiler_enabled"
        var cachedFlags = -1 // 模拟 hook 中的缓存标志
        
        settingsGlobal.putInt(enabledKey, 0)
        
        // 注册监听器，当设置变化时刷新 cachedFlags
        settingsCache.addListener(enabledKey) {
            cachedFlags = -1 // 标记需要刷新
        }
        
        // 模拟 flags() 方法
        fun flags(): Int {
            if (cachedFlags >= 0) return cachedFlags
            cachedFlags = settingsCache.getInt(enabledKey, 0)
            return cachedFlags
        }
        
        // 初始调用
        assertEquals(0, flags())
        assertEquals(0, cachedFlags)
        
        // 用户修改设置
        settingsGlobal.putInt(enabledKey, 1)
        
        // cachedFlags 应被 listener 重置
        assertEquals(-1, cachedFlags)
        
        // 下次 flags() 调用应读取新值
        assertEquals(1, flags())
        assertEquals(1, cachedFlags)
    }
    
    @Test
    fun `concurrent access - thread safety verified`() {
        val key = "originceiler_concurrent"
        settingsGlobal.putInt(key, 42)
        
        val latch = CountDownLatch(10)
        val results = ConcurrentHashMap<Int, Int>()
        val errors = mutableListOf<Throwable>()
        
        // 10 个线程并发访问
        repeat(10) { threadId ->
            Thread {
                try {
                    repeat(100) {
                        val value = settingsCache.getInt(key, 0)
                        results[threadId] = value
                    }
                } catch (e: Throwable) {
                    errors.add(e)
                } finally {
                    latch.countDown()
                }
            }.start()
        }
        
        assertTrue("Threads should complete within 5s", latch.await(5, TimeUnit.SECONDS))
        assertTrue("No errors should occur", errors.isEmpty())
        
        // 所有线程应读取到正确值
        results.values.forEach { assertEquals(42, it) }
    }
    
    // ========== 边界情况测试 ==========
    
    @Test
    fun `edge case - default value when setting not exists`() {
        val key = "originceiler_nonexistent"
        
        // 未设置过的 key 应返回默认值
        val value = settingsCache.getInt(key, 999)
        assertEquals(999, value)
    }
    
    @Test
    fun `edge case - listener registered before first read`() {
        val key = "originceiler_preregistered"
        val callbackInvoked = AtomicBoolean(false)
        
        settingsGlobal.putInt(key, 0)
        
        // 先注册监听器
        settingsCache.addListener(key) {
            callbackInvoked.set(true)
        }
        
        // 然后首次读取（建立 observer）
        settingsCache.getInt(key, 0)
        
        // 修改设置
        settingsGlobal.putInt(key, 1)
        
        // 监听器应被调用
        assertTrue(callbackInvoked.get())
    }
    
    @Test
    fun `edge case - clear cache then read`() {
        val key = "originceiler_clear"
        settingsGlobal.putInt(key, 123)
        
        // 建立缓存
        settingsCache.getInt(key, 0)
        assertEquals(1, settingsCache.getReadFromSourceCount())
        
        // 清空缓存
        settingsCache.clear()
        assertFalse(settingsCache.isCached(key))
        
        // 重新读取应从源读取
        val value = settingsCache.getInt(key, 0)
        assertEquals(123, value)
        assertEquals(2, settingsCache.getReadFromSourceCount())
    }
}
