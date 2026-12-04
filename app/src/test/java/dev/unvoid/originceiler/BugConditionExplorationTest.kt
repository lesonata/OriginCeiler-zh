package dev.unvoid.originceiler

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap

/**
 * Bug 条件探索性属性测试
 * 
 * **Validates: Requirements 1.1, 1.2, 6.1, 6.2, 6.5**
 * 
 * 此测试验证 OriginCeiler 中的缓存和设置读取机制是否存在性能问题。
 * 
 * **EXPECTED OUTCOME**: 测试 FAIL（确认 bug 存在）
 * 
 * Bug 条件:
 * 1. MaterialOriginOsHook.flags() 使用 1 秒缓存，导致设置修改后延迟生效
 * 2. StatusBarIconScaleHook 每次调用都执行 9 次 Settings.Global.getInt() 查询
 * 3. LauncherIconPack.applyEffects() 每次调用都读取 4 个设置值，无缓存
 * 
 * @author Kiro Bug Exploration Test
 */
class BugConditionExplorationTest {

    /**
     * Property 1.1: MaterialOriginOsHook 的 1 秒缓存机制分析
     * 
     * Bug Condition: 用户修改设置后，hook 在最多 1 秒内仍返回旧值。
     * 
     * 代码分析:
     * ```kotlin
     * private fun flags(): Int {
     *     val now = android.os.SystemClock.uptimeMillis()
     *     if (cachedFlagsAt != 0L && now - cachedFlagsAt < 1000L) return cachedFlags
     *     // ... 过期后才读取新值
     * }
     * ```
     * 
     * 问题: 缓存有效期为 1 秒，在此期间任何设置修改都不会生效。
     * 对于热路径（每帧调用），这意味着最坏情况下用户需等待 1 秒才能看到效果。
     */
    @Test
    fun `Property 1_1 - MaterialOriginOsHook flags cache causes 1 second delay`() {
        // 模拟 MaterialOriginOsHook 的缓存行为
        val cache = FlagsCacheSimulator()
        
        // 1. 首次读取，缓存设置值
        cache.updateSetting("enabled", 1)
        val firstRead = cache.flags()
        assertEquals("首次读取应该返回正确值", 1, firstRead and 1)
        
        // 2. 立即修改设置
        cache.updateSetting("enabled", 0)
        
        // 3. 在 1 秒缓存期内再次读取
        val readDuringCache = cache.flags()
        
        // Bug Condition: 缓存期内返回旧值
        // 此断言预期 FAIL - 验证 bug 存在
        assertEquals(
            "【BUG DETECTED】设置修改后 1 秒内，flags() 仍返回旧值 (缓存了 enabled=1)",
            0, readDuringCache and 1
        )
    }
    
    /**
     * Property 1.2: 缓存期内设置同步延迟
     * 
     * 验证在不同时间点读取设置值的行为。
     * 
     * 预期反例: "修改设置后 500ms 内 hook 仍返回旧值"
     */
    @Test
    fun `Property 1_2 - Setting sync delay within cache window`() {
        val cache = FlagsCacheSimulator()
        
        // 记录设置修改和读取的时间线
        val timeline = mutableListOf<Pair<Long, String>>()
        val startTime = System.currentTimeMillis()
        
        // 初始状态
        cache.updateSetting("statusbar", 0)
        cache.flags() // 缓存旧值
        timeline.add((System.currentTimeMillis() - startTime) to "cached:statusbar=0")
        
        // 修改设置
        cache.updateSetting("statusbar", 1)
        timeline.add((System.currentTimeMillis() - startTime) to "setting_changed:statusbar=1")
        
        // 在缓存有效期内多次读取
        val reads = mutableListOf<Int>()
        repeat(5) {
            Thread.sleep(100) // 每 100ms 读取一次
            reads.add(cache.flags() and 2) // FLAG_STATUS_BAR = 2
            timeline.add((System.currentTimeMillis() - startTime) to "read:${reads.last()}")
        }
        
        // Bug Condition: 至少有一次读取应该返回旧值（因为在 1 秒缓存期内）
        val oldValueReads = reads.count { it == 0 }
        
        // 此断言预期 FAIL - 如果缓存机制存在 bug
        assertEquals(
            "【BUG DETECTED】在 500ms 内的 5 次读取中，${oldValueReads} 次返回旧值 (预期 0 次)\n" +
            "时间线: ${timeline.joinToString("\n")}",
            0, oldValueReads
        )
    }

    /**
     * Property 6.1: StatusBarIconScaleHook 重复查询分析
     * 
     * Bug Condition: 每次状态栏图标状态变化时执行 9 次 Settings.Global.getInt() 查询
     * 
     * 代码分析:
     * ```kotlin
     * // 每个 get*Scale/X() 方法都独立查询
     * private fun getBatteryScale(context: Context): Float {
     *     return Settings.Global.getInt(context.contentResolver, SETTING_BATTERY_SCALE, 100)...
     * }
     * // 总共 9 个这样的方法: batteryScale, batteryX, batteryTextScale, batteryTextWeight,
     * // wifiScale, wifiX, clockScale, clockX, systemIconsScale
     * ```
     */
    @Test
    fun `Property 6_1 - StatusBarIconScaleHook makes 9 Settings queries per call`() {
        val queryCounter = SettingsQueryCounter()
        
        // 模拟一次 applyAllTracked() 调用
        queryCounter.reset()
        simulateApplyAllTracked(queryCounter)
        
        val queriesPerApply = queryCounter.totalQueries
        
        // Bug Condition: 每次应用时查询 9 次
        // 实际代码中 refreshCustomised() 也查询 9 次，所以一次完整更新可能是 18 次
        assertTrue(
            "【BUG DETECTED】单次 applyAllTracked() 执行了 $queriesPerApply 次设置查询 " +
            "(每个 scale/x 方法都独立查询，共 9 个方法)",
            queriesPerApply <= 1
        )
        
        // 进一步验证: 模拟多次状态变化
        queryCounter.reset()
        repeat(10) {
            simulateApplyAllTracked(queryCounter)
        }
        
        val totalAfter10Updates = queryCounter.totalQueries
        println("【性能问题】10 次状态更新共执行 $totalAfter10Updates 次设置查询")
        
        // 理想情况: 使用缓存后应该是 0 次查询（通过 ContentObserver 推送更新）
        assertTrue(
            "【BUG DETECTED】10 次更新共查询 $totalAfter10Updates 次 " +
            "(预期: 使用缓存后应为 0 或 10 次，而非 ${10 * 9}=90 次)",
            totalAfter10Updates <= 10
        )
    }

    /**
     * Property 6.2: StatusBarIconScaleHook 的 refreshCustomised 分析
     * 
     * Bug Condition: refreshCustomised() 每次都执行 9 次设置查询来检查是否需要自定义
     */
    @Test
    fun `Property 6_2 - refreshCustomised queries 9 settings every time`() {
        val queryCounter = SettingsQueryCounter()
        
        // 模拟 refreshCustomised() 的行为
        queryCounter.reset()
        simulateRefreshCustomised(queryCounter)
        
        val queriesPerRefresh = queryCounter.totalQueries
        
        // Bug Condition: 每次刷新都查询所有 9 个设置
        assertEquals(
            "【BUG DETECTED】refreshCustomised() 执行了 $queriesPerRefresh 次查询 " +
            "(检查 9 个设置是否为默认值)",
            0, queriesPerRefresh // 预期: 应该使用缓存，不需要每次查询
        )
    }

    /**
     * Property 6.5: LauncherIconPack.applyEffects 重复查询分析
     * 
     * Bug Condition: 每次 bitmap() 调用都读取 4 个设置值 (scale, monochrome, invert, tint)
     * 
     * 代码分析:
     * ```kotlin
     * private fun applyEffects(icon: Bitmap): Bitmap {
     *     val resolver = context.contentResolver
     *     val scale = Settings.Global.getInt(resolver, SETTING_SCALE, 100)...
     *     val mono = Settings.Global.getInt(resolver, SETTING_MONOCHROME, 0) == 1
     *     val invert = Settings.Global.getInt(resolver, SETTING_INVERT, 0) == 1
     *     val tint = Settings.Global.getInt(resolver, SETTING_TINT, 0)
     *     // 每次调用都执行 4 次跨进程查询
     * }
     * ```
     */
    @Test
    fun `Property 6_5 - LauncherIconPack applyEffects makes 4 queries per call`() {
        val queryCounter = SettingsQueryCounter()
        
        // 模拟 100 次 applyEffects() 调用（桌面可能有 100+ 个图标）
        queryCounter.reset()
        repeat(100) {
            simulateApplyEffects(queryCounter)
        }
        
        val totalQueries = queryCounter.totalQueries
        
        // Bug Condition: 100 个图标 × 4 次查询 = 400 次跨进程查询
        assertTrue(
            "【BUG DETECTED】100 次 applyEffects() 执行了 $totalQueries 次设置查询 " +
            "(每次 4 个: scale, mono, invert, tint)\n" +
            "预期: 使用缓存后应为 0 或 4 次（仅首次或设置变化时查询）",
            totalQueries <= 4
        )
    }

    /**
     * 综合测试: 热路径性能影响
     * 
     * 模拟 1 秒内的典型使用场景:
     * - 状态栏每秒刷新多次（电量变化、时钟更新、图标状态变化）
     * - 桌面图标渲染
     */
    @Test
    fun `Integration - Total Settings queries in 1 second of typical usage`() {
        val queryCounter = SettingsQueryCounter()
        queryCounter.reset()
        
        // 模拟 1 秒内的操作:
        // - MaterialOriginOsHook: 每帧检查 flags()，60fps = 60 次调用
        //   但由于 1 秒缓存，实际查询 3 次（每个设置 1 次）
        simulateMaterialOriginOsFlags(queryCounter, 60)
        val materialQueries = queryCounter.totalQueries
        println("MaterialOriginOsHook 60 次 flags() 调用: $materialQueries 次查询")
        
        // - StatusBarIconScaleHook: 假设 5 次状态变化
        //   每次 refreshCustomised() 9 次 + applyAllTracked() 中各方法各 9 次
        queryCounter.reset()
        repeat(5) {
            simulateRefreshCustomised(queryCounter)
            simulateApplyAllTracked(queryCounter)
        }
        val statusBarQueries = queryCounter.totalQueries
        println("StatusBarIconScaleHook 5 次更新: $statusBarQueries 次查询")
        
        // - LauncherIconPack: 假设渲染 50 个图标
        queryCounter.reset()
        repeat(50) {
            simulateApplyEffects(queryCounter)
        }
        val launcherQueries = queryCounter.totalQueries
        println("LauncherIconPack 50 次 applyEffects(): $launcherQueries 次查询")
        
        val totalQueries = materialQueries + statusBarQueries + launcherQueries
        
        // 预期的理想值: 使用缓存后，应该接近 0
        // 实际值可能是: 3 + (5 * 18) + (50 * 4) = 3 + 90 + 200 = 293 次
        assertTrue(
            "【BUG DETECTED - 发热根本原因】1 秒内典型使用场景共执行 $totalQueries 次跨进程设置查询\n" +
            "分解:\n" +
            "  - MaterialOriginOsHook: $materialQueries 次 (60 次 flags() 调用)\n" +
            "  - StatusBarIconScaleHook: $statusBarQueries 次 (5 次状态更新)\n" +
            "  - LauncherIconPack: $launcherQueries 次 (50 个图标)\n" +
            "预期: 使用统一缓存 + ContentObserver 后应 < 20 次",
            totalQueries <= 20
        )
    }

    // ==================== 模拟器类 ====================

    /**
     * 模拟 MaterialOriginOsHook 的 flags() 缓存行为
     */
    class FlagsCacheSimulator {
        private val settings = ConcurrentHashMap<String, Int>()
        private var cachedFlags = 0
        private var cachedFlagsAt = 0L
        private var settingsQueryCount = 0
        
        companion object {
            const val FLAG_ENABLED = 1
            const val FLAG_STATUS_BAR = 2
            const val FLAG_VOLUME = 4
        }
        
        fun updateSetting(key: String, value: Int) {
            settings[key] = value
        }
        
        fun flags(): Int {
            val now = System.currentTimeMillis()
            // 模拟 1 秒缓存
            if (cachedFlagsAt != 0L && now - cachedFlagsAt < 1000L) {
                return cachedFlags
            }
            
            // 缓存过期，重新读取
            settingsQueryCount += 3 // 读取 3 个设置
            var value = 0
            if (settings.getOrDefault("enabled", 0) == 1) value = value or FLAG_ENABLED
            if (settings.getOrDefault("statusbar", 0) == 1) value = value or FLAG_STATUS_BAR
            if (settings.getOrDefault("volume", 0) == 1) value = value or FLAG_VOLUME
            
            cachedFlags = value
            cachedFlagsAt = now
            return value
        }
        
        fun getQueryCount() = settingsQueryCount
    }
    
    /**
     * 模拟设置查询计数器
     */
    class SettingsQueryCounter {
        private val queryCount = AtomicInteger(0)
        
        fun query(key: String): Int {
            queryCount.incrementAndGet()
            return 100 // 返回默认值
        }
        
        val totalQueries: Int get() = queryCount.get()
        
        fun reset() {
            queryCount.set(0)
        }
    }
    
    // ==================== 模拟方法 ====================
    
    /**
     * 模拟 StatusBarIconScaleHook.applyAllTracked()
     * 实际代码中调用 9 个 get*Scale/X() 方法
     */
    private fun simulateApplyAllTracked(counter: SettingsQueryCounter) {
        // 模拟 9 个设置查询
        counter.query("SETTING_BATTERY_SCALE")
        counter.query("SETTING_BATTERY_X")
        counter.query("SETTING_BATTERY_TEXT_SCALE")
        counter.query("SETTING_BATTERY_TEXT_WEIGHT")
        counter.query("SETTING_WIFI_SCALE")
        counter.query("SETTING_WIFI_X")
        counter.query("SETTING_CLOCK_SCALE")
        counter.query("SETTING_CLOCK_X")
        counter.query("SETTING_SYSTEM_ICONS_SCALE")
    }
    
    /**
     * 模拟 StatusBarIconScaleHook.refreshCustomised()
     * 实际代码中也查询 9 个设置来判断是否自定义
     */
    private fun simulateRefreshCustomised(counter: SettingsQueryCounter) {
        // 检查所有 9 个设置是否为默认值
        counter.query("SETTING_BATTERY_SCALE")
        counter.query("SETTING_BATTERY_X")
        counter.query("SETTING_BATTERY_TEXT_SCALE")
        counter.query("SETTING_BATTERY_TEXT_WEIGHT")
        counter.query("SETTING_WIFI_SCALE")
        counter.query("SETTING_WIFI_X")
        counter.query("SETTING_CLOCK_SCALE")
        counter.query("SETTING_CLOCK_X")
        counter.query("SETTING_SYSTEM_ICONS_SCALE")
    }
    
    /**
     * 模拟 LauncherIconPack.applyEffects()
     * 实际代码中查询 4 个设置
     */
    private fun simulateApplyEffects(counter: SettingsQueryCounter) {
        counter.query("SETTING_SCALE")
        counter.query("SETTING_MONOCHROME")
        counter.query("SETTING_INVERT")
        counter.query("SETTING_TINT")
    }
    
    /**
     * 模拟 MaterialOriginOsHook.flags() 多次调用
     * 由于 1 秒缓存，实际只在首次和缓存过期时查询
     */
    private fun simulateMaterialOriginOsFlags(counter: SettingsQueryCounter, times: Int) {
        // 首次调用: 查询 3 个设置
        counter.query("SETTING_ENABLED")
        counter.query("SETTING_STATUS_BAR")
        counter.query("SETTING_VOLUME")
        // 后续在 1 秒内的调用都使用缓存，不产生查询
        // 这里模拟的是最好情况，实际上如果设置变化，可能需要更多查询
    }
}
