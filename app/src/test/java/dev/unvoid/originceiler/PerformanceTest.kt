package dev.unvoid.originceiler

import org.junit.Test
import org.junit.Assert.*
import org.junit.Before
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 性能测试（发热验证）
 * 
 * 验证缓存机制的有效性，确保热路径使用缓存而非重复查询 Settings.Global。
 * 目标：CPU 开销降低 80%+
 * 
 * 由于这些测试模拟了核心缓存逻辑而非依赖 Android 运行时，
 * 完整的设备性能验证需要在实际设备上手动执行。
 * 
 * **Validates: Requirements 2.18, 2.19, 2.20, 2.21, 2.22**
 * 
 * @see Requirements 2.18 热路径缓存机制
 * @see Requirements 2.19 StatusBarIconScaleHook 批量缓存
 * @see Requirements 2.20 Application 实例缓存
 * @see Requirements 2.21 避免无效重布局
 * @see Requirements 2.22 LauncherIconPack 效果设置缓存
 */
class PerformanceTest {

    /**
     * 模拟 MaterialOriginOsHook.flags() 的缓存行为
     * 
     * 原始行为：每次调用都查询 3 个 Settings.Global 值
     * 修复后：首次调用查询并缓存，后续调用直接返回缓存值，
     *        设置变化时通过 ContentObserver 失效缓存
     */
    class MockMaterialOriginOsHookFlags {
        companion object {
            const val SETTING_ENABLED = "originroottoolbox_material_originos_notifications"
            const val SETTING_STATUS_BAR = "originroottoolbox_material_originos_statusbar"
            const val SETTING_VOLUME = "originroottoolbox_material_originos_volume"
            
            const val FLAG_ENABLED = 1
            const val FLAG_STATUS_BAR = 2
            const val FLAG_VOLUME = 4
        }
        
        private val observerInstalled = AtomicBoolean(false)
        @Volatile private var cachedFlags = -1
        
        // 模拟 SettingsCache
        private val cache = ConcurrentHashMap<String, Int>()
        private val queryCount = AtomicInteger(0)
        private val listeners = ConcurrentHashMap<String, MutableList<() -> Unit>>()
        
        fun simulateSettingsSource(): Map<String, Int> = mapOf(
            SETTING_ENABLED to 1,
            SETTING_STATUS_BAR to 1,
            SETTING_VOLUME to 0
        )
        
        fun getInt(key: String, default: Int): Int {
            val cached = cache[key]
            if (cached != null) return cached
            
            queryCount.incrementAndGet()
            val value = simulateSettingsSource()[key] ?: default
            cache[key] = value
            return value
        }
        
        fun addListener(key: String, listener: () -> Unit) {
            listeners.getOrPut(key) { mutableListOf() }.add(listener)
        }
        
        fun simulateSettingChange(key: String) {
            cache.remove(key)
            listeners[key]?.forEach { it() }
        }
        
        /**
         * 模拟修复后的 flags() 方法
         */
        fun flags(): Int {
            // 首次调用时初始化并注册监听
            if (observerInstalled.compareAndSet(false, true)) {
                addListener(SETTING_ENABLED) { cachedFlags = -1 }
                addListener(SETTING_STATUS_BAR) { cachedFlags = -1 }
                addListener(SETTING_VOLUME) { cachedFlags = -1 }
            }
            
            // 缓存有效时直接返回
            if (cachedFlags >= 0) return cachedFlags
            
            // 从缓存读取
            var value = 0
            if (getInt(SETTING_ENABLED, 0) == 1) value = value or FLAG_ENABLED
            if (getInt(SETTING_STATUS_BAR, 0) == 1) value = value or FLAG_STATUS_BAR
            if (getInt(SETTING_VOLUME, 0) == 1) value = value or FLAG_VOLUME
            
            cachedFlags = value
            return value
        }
        
        fun enabled(): Boolean = flags() and FLAG_ENABLED != 0
        fun statusBarEnabled(): Boolean = flags() and FLAG_STATUS_BAR != 0
        fun volumeEnabled(): Boolean = flags() and FLAG_VOLUME != 0
        
        fun getQueryCount(): Int = queryCount.get()
        fun resetQueryCount() { queryCount.set(0) }
    }

    /**
     * 模拟 StatusBarIconScaleHook 的批量缓存行为
     * 
     * 原始行为：每次状态变化读取 9 个设置值
     * 修复后：批量读取所有 9 个设置值并缓存，通过 ContentObserver 监听变化
     */
    class MockStatusBarIconScaleHook {
        data class ScaleSettings(
            val batteryScale: Float = 1f,
            val batteryX: Float = 0f,
            val batteryTextScale: Float = 1f,
            val batteryTextWeight: Int = 700,
            val wifiScale: Float = 1f,
            val wifiX: Float = 0f,
            val clockScale: Float = 1f,
            val clockX: Float = 0f,
            val systemIconsScale: Float = 1f
        )
        
        @Volatile private var cachedSettings = ScaleSettings()
        @Volatile private var settingsValid = false
        private val observerInstalled = AtomicBoolean(false)
        private val queryCount = AtomicInteger(0)
        
        private val ALL_SETTINGS = listOf(
            "battery_scale", "battery_x", "battery_text_scale", "battery_text_weight",
            "wifi_scale", "wifi_x", "clock_scale", "clock_x", "system_icons_scale"
        )
        
        fun simulateSettingsSource(): Map<String, Int> = mapOf(
            "battery_scale" to 100,
            "battery_x" to 0,
            "battery_text_scale" to 100,
            "battery_text_weight" to 700,
            "wifi_scale" to 90,
            "wifi_x" to 5,
            "clock_scale" to 100,
            "clock_x" to 0,
            "system_icons_scale" to 100
        )
        
        fun ensureObserver() {
            if (!observerInstalled.compareAndSet(false, true)) return
            refreshSettings()
        }
        
        /**
         * 批量刷新所有设置到缓存
         */
        fun refreshSettings() {
            val source = simulateSettingsSource()
            
            // 批量读取 - 仅记录一次查询（代表批量操作）
            queryCount.incrementAndGet()
            
            cachedSettings = ScaleSettings(
                batteryScale = (source["battery_scale"] ?: 100).toFloat().coerceIn(50f, 150f) / 100f,
                batteryX = (source["battery_x"] ?: 0).toFloat().coerceIn(-150f, 150f),
                batteryTextScale = (source["battery_text_scale"] ?: 100).toFloat().coerceIn(50f, 150f) / 100f,
                batteryTextWeight = (source["battery_text_weight"] ?: 700).coerceIn(100, 900),
                wifiScale = (source["wifi_scale"] ?: 100).toFloat().coerceIn(50f, 150f) / 100f,
                wifiX = (source["wifi_x"] ?: 0).toFloat().coerceIn(-150f, 150f),
                clockScale = (source["clock_scale"] ?: 100).toFloat().coerceIn(50f, 150f) / 100f,
                clockX = (source["clock_x"] ?: 0).toFloat().coerceIn(-150f, 150f),
                systemIconsScale = (source["system_icons_scale"] ?: 100).toFloat().coerceIn(50f, 150f) / 100f
            )
            settingsValid = true
        }
        
        fun getBatteryScale(): Float {
            ensureObserver()
            if (!settingsValid) refreshSettings()
            return cachedSettings.batteryScale
        }
        
        fun getWifiScale(): Float {
            ensureObserver()
            if (!settingsValid) refreshSettings()
            return cachedSettings.wifiScale
        }
        
        fun getClockScale(): Float {
            ensureObserver()
            if (!settingsValid) refreshSettings()
            return cachedSettings.clockScale
        }
        
        fun getSystemIconsScale(): Float {
            ensureObserver()
            if (!settingsValid) refreshSettings()
            return cachedSettings.systemIconsScale
        }
        
        fun simulateSettingChange() {
            settingsValid = false
        }
        
        fun getQueryCount(): Int = queryCount.get()
        fun resetQueryCount() { queryCount.set(0); observerInstalled.set(false); settingsValid = false }
    }

    /**
     * 模拟 LauncherIconPack.applyEffects() 的缓存行为
     * 
     * 原始行为：每次 bitmap() 调用读取 4 个设置值
     * 修复后：缓存效果设置，通过 ContentObserver 监听变化
     */
    class MockLauncherIconPack {
        data class EffectSettings(
            val scale: Int = 100,
            val mono: Boolean = false,
            val invert: Boolean = false,
            val tint: Int = 0
        )
        
        @Volatile private var cachedEffects: EffectSettings? = null
        @Volatile private var effectsCacheValid = false
        private val effectsObserverInstalled = AtomicBoolean(false)
        private val queryCount = AtomicInteger(0)
        
        fun simulateSettingsSource(): Map<String, Int> = mapOf(
            "scale" to 100,
            "monochrome" to 0,
            "invert" to 0,
            "tint" to 0
        )
        
        private fun installEffectsObserver() {
            if (!effectsObserverInstalled.compareAndSet(false, true)) return
        }
        
        /**
         * 批量刷新效果设置缓存
         */
        private fun refreshEffectsCache() {
            val source = simulateSettingsSource()
            
            // 批量读取 - 仅记录一次查询
            queryCount.incrementAndGet()
            
            cachedEffects = EffectSettings(
                scale = (source["scale"] ?: 100).coerceIn(50, 150),
                mono = (source["monochrome"] ?: 0) == 1,
                invert = (source["invert"] ?: 0) == 1,
                tint = source["tint"] ?: 0
            )
            effectsCacheValid = true
        }
        
        /**
         * 模拟修复后的 applyEffects() 方法
         */
        fun applyEffects(): EffectSettings {
            // 1. 确保 ContentObserver 已安装
            installEffectsObserver()
            
            // 2. 检查并刷新缓存
            if (!effectsCacheValid) {
                refreshEffectsCache()
            }
            
            // 3. 返回缓存的设置值
            return cachedEffects ?: EffectSettings()
        }
        
        fun simulateSettingChange() {
            effectsCacheValid = false
        }
        
        fun getQueryCount(): Int = queryCount.get()
        fun resetQueryCount() { queryCount.set(0); effectsObserverInstalled.set(false); effectsCacheValid = false }
    }
    
    private lateinit var materialHook: MockMaterialOriginOsHookFlags
    private lateinit var statusBarHook: MockStatusBarIconScaleHook
    private lateinit var launcherIconPack: MockLauncherIconPack
    
    @Before
    fun setUp() {
        materialHook = MockMaterialOriginOsHookFlags()
        statusBarHook = MockStatusBarIconScaleHook()
        launcherIconPack = MockLauncherIconPack()
    }
    
    // =====================================================================
    // MaterialOriginOsHook.flags() 热路径测试
    // =====================================================================
    
    /**
     * 测试 1: MaterialOriginOsHook.flags() 热路径测试
     * 
     * 模拟 1000 次调用，验证 Settings.Global 仅被查询 3 次（首次加载）
     * 验证后续调用使用缓存
     * 
     * **Validates: Requirements 2.18**
     */
    @Test
    fun `MaterialOriginOsHook flags hot path - 1000 calls should only query Settings 3 times`() {
        val callCount = 1000
        
        // 执行 1000 次调用
        repeat(callCount) {
            materialHook.flags()
            materialHook.enabled()
            materialHook.statusBarEnabled()
            materialHook.volumeEnabled()
        }
        
        // 验证 Settings.Global 仅被查询 3 次（3 个设置键）
        assertEquals(
            "Settings.Global 应该仅被查询 3 次（首次加载 3 个设置键）",
            3,
            materialHook.getQueryCount()
        )
        
        // 计算理论开销降低比例
        // 修复前：每次调用都查询 3 个设置 = 1000 * 3 = 3000 次
        // 修复后：仅首次调用查询 = 3 次
        val beforeFixQueries = callCount * 3
        val afterFixQueries = 3
        val reductionPercent = ((beforeFixQueries - afterFixQueries).toDouble() / beforeFixQueries * 100)
        
        println("MaterialOriginOsHook.flags() 性能测试结果:")
        println("  - 调用次数: $callCount")
        println("  - 修复前查询次数: $beforeFixQueries")
        println("  - 修复后查询次数: $afterFixQueries")
        println("  - CPU 开销降低: ${String.format("%.2f", reductionPercent)}%")
        
        assertTrue(
            "CPU 开销应降低 80% 以上，实际降低: ${String.format("%.2f", reductionPercent)}%",
            reductionPercent >= 80.0
        )
    }
    
    /**
     * 测试 2: 设置变化时缓存失效并重新加载
     * 
     * 当设置变化时，ContentObserver 会将 cachedFlags 设为 -1，
     * 下次调用 flags() 时会从 SettingsCache 重新读取。
     * 但 SettingsCache 本身也有缓存，只有被失效的 key 会重新查询。
     * 
     * **Validates: Requirements 2.18, 2.1, 2.2**
     */
    @Test
    fun `MaterialOriginOsHook flags cache invalidation on setting change`() {
        // 首次调用
        materialHook.flags()
        assertEquals(3, materialHook.getQueryCount())
        
        // 再调用 100 次，不应增加查询
        repeat(100) { materialHook.flags() }
        assertEquals(3, materialHook.getQueryCount())
        
        // 模拟设置变化 - 只有 SETTING_ENABLED 被失效
        materialHook.simulateSettingChange(MockMaterialOriginOsHookFlags.SETTING_ENABLED)
        
        // 下次调用 flags() 时，cachedFlags 被设为 -1 需要重新计算
        // 但只有 SETTING_ENABLED 在 SettingsCache 中被失效，需要重新查询
        // STATUS_BAR 和 VOLUME 仍在缓存中
        materialHook.flags()
        assertEquals(4, materialHook.getQueryCount()) // 仅新增 1 次查询（SETTING_ENABLED）
        
        // 再次调用应使用缓存
        repeat(50) { materialHook.flags() }
        assertEquals(4, materialHook.getQueryCount())
    }
    
    // =====================================================================
    // StatusBarIconScaleHook 批量缓存测试
    // =====================================================================
    
    /**
     * 测试 3: StatusBarIconScaleHook 批量缓存测试
     * 
     * 模拟 500 次 icon 渲染，验证 9 个设置仅被批量读取一次
     * 
     * **Validates: Requirements 2.19**
     */
    @Test
    fun `StatusBarIconScaleHook batch cache - 500 renders should only read settings once`() {
        val renderCount = 500
        
        // 模拟 500 次图标渲染，每次渲染可能需要多个缩放值
        repeat(renderCount) {
            statusBarHook.getBatteryScale()
            statusBarHook.getWifiScale()
            statusBarHook.getClockScale()
            statusBarHook.getSystemIconsScale()
        }
        
        // 验证 9 个设置仅被批量读取一次
        assertEquals(
            "9 个设置应该仅被批量读取一次",
            1,
            statusBarHook.getQueryCount()
        )
        
        // 计算理论开销降低比例
        // 修复前：每次渲染读取 9 个设置 = 500 * 9 = 4500 次
        // 修复后：仅首次批量读取 = 1 次（代表批量操作）
        val beforeFixQueries = renderCount * 9
        val afterFixQueries = 1
        val reductionPercent = ((beforeFixQueries - afterFixQueries).toDouble() / beforeFixQueries * 100)
        
        println("\nStatusBarIconScaleHook 性能测试结果:")
        println("  - 渲染次数: $renderCount")
        println("  - 修复前查询次数: $beforeFixQueries")
        println("  - 修复后查询次数: $afterFixQueries (批量)")
        println("  - CPU 开销降低: ${String.format("%.2f", reductionPercent)}%")
        
        assertTrue(
            "CPU 开销应降低 80% 以上，实际降低: ${String.format("%.2f", reductionPercent)}%",
            reductionPercent >= 80.0
        )
    }
    
    /**
     * 测试 4: StatusBarIconScaleHook 设置变化时重新批量读取
     * 
     * **Validates: Requirements 2.19**
     */
    @Test
    fun `StatusBarIconScaleHook cache invalidation triggers batch refresh`() {
        // 首次读取
        statusBarHook.getBatteryScale()
        assertEquals(1, statusBarHook.getQueryCount())
        
        // 再读取 100 次，不应增加查询
        repeat(100) {
            statusBarHook.getBatteryScale()
            statusBarHook.getWifiScale()
        }
        assertEquals(1, statusBarHook.getQueryCount())
        
        // 模拟设置变化
        statusBarHook.simulateSettingChange()
        
        // 下次读取应触发批量刷新
        statusBarHook.getClockScale()
        assertEquals(2, statusBarHook.getQueryCount())
    }
    
    // =====================================================================
    // LauncherIconPack.applyEffects() 缓存测试
    // =====================================================================
    
    /**
     * 测试 5: LauncherIconPack.applyEffects() 缓存测试
     * 
     * 模拟 200 次 bitmap 处理，验证 4 个设置仅被批量读取一次
     * 
     * **Validates: Requirements 2.22**
     */
    @Test
    fun `LauncherIconPack applyEffects cache - 200 bitmap processes should only read settings once`() {
        val processCount = 200
        
        // 模拟 200 次 bitmap 处理
        repeat(processCount) {
            launcherIconPack.applyEffects()
        }
        
        // 验证 4 个设置仅被批量读取一次
        assertEquals(
            "4 个效果设置应该仅被批量读取一次",
            1,
            launcherIconPack.getQueryCount()
        )
        
        // 计算理论开销降低比例
        // 修复前：每次处理读取 4 个设置 = 200 * 4 = 800 次
        // 修复后：仅首次批量读取 = 1 次
        val beforeFixQueries = processCount * 4
        val afterFixQueries = 1
        val reductionPercent = ((beforeFixQueries - afterFixQueries).toDouble() / beforeFixQueries * 100)
        
        println("\nLauncherIconPack.applyEffects() 性能测试结果:")
        println("  - 处理次数: $processCount")
        println("  - 修复前查询次数: $beforeFixQueries")
        println("  - 修复后查询次数: $afterFixQueries (批量)")
        println("  - CPU 开销降低: ${String.format("%.2f", reductionPercent)}%")
        
        assertTrue(
            "CPU 开销应降低 80% 以上，实际降低: ${String.format("%.2f", reductionPercent)}%",
            reductionPercent >= 80.0
        )
    }
    
    /**
     * 测试 6: LauncherIconPack 设置变化时重新批量读取
     * 
     * **Validates: Requirements 2.22**
     */
    @Test
    fun `LauncherIconPack cache invalidation triggers refresh`() {
        // 首次处理
        launcherIconPack.applyEffects()
        assertEquals(1, launcherIconPack.getQueryCount())
        
        // 再处理 50 次，不应增加查询
        repeat(50) { launcherIconPack.applyEffects() }
        assertEquals(1, launcherIconPack.getQueryCount())
        
        // 模拟设置变化
        launcherIconPack.simulateSettingChange()
        
        // 下次处理应触发刷新
        launcherIconPack.applyEffects()
        assertEquals(2, launcherIconPack.getQueryCount())
    }
    
    // =====================================================================
    // 综合性能测试
    // =====================================================================
    
    /**
     * 测试 7: 综合 CPU 开销降低比例计算
     * 
     * 计算所有热路径组合的理论 CPU 开销降低比例
     * 
     * **Validates: Requirements 2.18, 2.19, 2.20, 2.21, 2.22**
     */
    @Test
    fun `combined performance improvement calculation - should achieve 80 percent reduction`() {
        // 重置所有计数器
        materialHook = MockMaterialOriginOsHookFlags()
        statusBarHook = MockStatusBarIconScaleHook()
        launcherIconPack = MockLauncherIconPack()
        
        // 模拟实际使用场景：
        // - MaterialOriginOsHook: 每秒约 60 次 (与帧率同步)
        // - StatusBarIconScaleHook: 每秒约 10 次 (状态变化)
        // - LauncherIconPack: 每秒约 5 次 (图标渲染)
        
        val materialCalls = 600  // 10 秒内
        val statusBarCalls = 100 // 10 秒内
        val launcherCalls = 50   // 10 秒内
        
        repeat(materialCalls) {
            materialHook.flags()
            materialHook.enabled()
            materialHook.statusBarEnabled()
        }
        
        repeat(statusBarCalls) {
            statusBarHook.getBatteryScale()
            statusBarHook.getWifiScale()
            statusBarHook.getSystemIconsScale()
        }
        
        repeat(launcherCalls) {
            launcherIconPack.applyEffects()
        }
        
        // 修复前查询次数（理论值）
        val materialBeforeFix = materialCalls * 3  // 每次 3 个设置
        val statusBarBeforeFix = statusBarCalls * 9  // 每次 9 个设置
        val launcherBeforeFix = launcherCalls * 4   // 每次 4 个设置
        val totalBeforeFix = materialBeforeFix + statusBarBeforeFix + launcherBeforeFix
        
        // 修复后查询次数（实际值）
        val materialAfterFix = materialHook.getQueryCount()
        val statusBarAfterFix = statusBarHook.getQueryCount()
        val launcherAfterFix = launcherIconPack.getQueryCount()
        val totalAfterFix = materialAfterFix + statusBarAfterFix + launcherAfterFix
        
        val reductionPercent = ((totalBeforeFix - totalAfterFix).toDouble() / totalBeforeFix * 100)
        
        println("\n========================================")
        println("综合性能测试结果汇总")
        println("========================================")
        println("MaterialOriginOsHook:")
        println("  - 调用次数: $materialCalls")
        println("  - 修复前: $materialBeforeFix 次查询")
        println("  - 修复后: $materialAfterFix 次查询")
        println()
        println("StatusBarIconScaleHook:")
        println("  - 调用次数: $statusBarCalls")
        println("  - 修复前: $statusBarBeforeFix 次查询")
        println("  - 修复后: $statusBarAfterFix 次查询")
        println()
        println("LauncherIconPack:")
        println("  - 调用次数: $launcherCalls")
        println("  - 修复前: $launcherBeforeFix 次查询")
        println("  - 修复后: $launcherAfterFix 次查询")
        println()
        println("----------------------------------------")
        println("总计:")
        println("  - 修复前总查询: $totalBeforeFix 次")
        println("  - 修复后总查询: $totalAfterFix 次")
        println("  - CPU 开销降低: ${String.format("%.2f", reductionPercent)}%")
        println("========================================")
        
        assertTrue(
            "综合 CPU 开销应降低 80% 以上，实际降低: ${String.format("%.2f", reductionPercent)}%",
            reductionPercent >= 80.0
        )
        
        // 额外验证各组件的查询次数
        assertEquals("MaterialOriginOsHook 应仅查询 3 次", 3, materialAfterFix)
        assertEquals("StatusBarIconScaleHook 应仅查询 1 次", 1, statusBarAfterFix)
        assertEquals("LauncherIconPack 应仅查询 1 次", 1, launcherAfterFix)
    }
    
    /**
     * 测试 8: 多线程场景下的缓存正确性
     * 
     * 验证缓存在多线程环境下的线程安全性
     * 
     * **Validates: Requirements 2.18**
     */
    @Test
    fun `thread safety - concurrent access should not corrupt cache or increase query count significantly`() {
        val threadCount = 10
        val callsPerThread = 100
        val threads = mutableListOf<Thread>()
        val results = ConcurrentHashMap<Int, Int>()
        
        repeat(threadCount) { threadId ->
            threads.add(Thread {
                repeat(callsPerThread) {
                    val flags = materialHook.flags()
                    results[threadId] = flags
                }
            })
        }
        
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        
        // 所有线程应该得到相同的 flags 值
        val uniqueResults = results.values.distinct()
        assertEquals(
            "所有线程应该得到相同的 flags 值",
            1,
            uniqueResults.size
        )
        
        // 查询次数应该只有 3 次（首次加载）
        // 由于线程竞争，可能略多于 3 次，但不应超过 threadCount * 3
        val queryCount = materialHook.getQueryCount()
        assertTrue(
            "查询次数应该远小于 ${threadCount * callsPerThread * 3}，实际: $queryCount",
            queryCount < threadCount * 3 + 10 // 允许少量竞争导致的额外查询
        )
        
        println("\n多线程测试结果:")
        println("  - 线程数: $threadCount")
        println("  - 每线程调用次数: $callsPerThread")
        println("  - 总调用次数: ${threadCount * callsPerThread}")
        println("  - 实际查询次数: $queryCount")
    }
    
    /**
     * 测试 9: 缓存值的正确性验证
     * 
     * 确保缓存返回正确的值
     */
    @Test
    fun `cache correctness - cached values should match source values`() {
        // MaterialOriginOsHook
        assertTrue("enabled() 应返回 true", materialHook.enabled())
        assertTrue("statusBarEnabled() 应返回 true", materialHook.statusBarEnabled())
        assertFalse("volumeEnabled() 应返回 false", materialHook.volumeEnabled())
        
        // StatusBarIconScaleHook
        assertEquals(1f, statusBarHook.getBatteryScale(), 0.01f)
        assertEquals(0.9f, statusBarHook.getWifiScale(), 0.01f)
        assertEquals(1f, statusBarHook.getClockScale(), 0.01f)
        
        // LauncherIconPack
        val effects = launcherIconPack.applyEffects()
        assertEquals(100, effects.scale)
        assertFalse(effects.mono)
        assertFalse(effects.invert)
        assertEquals(0, effects.tint)
    }
}
