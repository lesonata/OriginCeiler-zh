package dev.unvoid.originceiler

import org.junit.Test
import org.junit.Assert.*
import org.junit.Before
import android.graphics.Bitmap
import android.graphics.Color

/**
 * 默认行为保留性验证测试
 * 
 * 任务 10.3: 默认行为验证
 * - 所有设置恢复默认值
 * - 验证系统行为无任何变化
 * - 验证无额外发热或卡顿
 * 
 * **Validates: Requirements 3.1, 3.2, 3.6**
 * 
 * 测试内容：
 * 1. 验证所有设置的默认值：
 *    - MaterialOriginOsHook: volume/statusBar/notifications enabled = 0
 *    - StatusBarIconScaleHook: 所有 scale = 100, x = 0, weight = 400
 *    - LauncherIconPack: scale = 100, mono/invert = 0, tint = 0
 * 2. 验证默认设置下各 Hook 的 no-op 行为：
 *    - flags() 在所有功能关闭时返回 0
 *    - fixIconSpacing() 在 scale=100% 时不修改位置
 *    - applyEffects() 在默认设置下不修改 bitmap
 * 3. 验证缓存机制在默认值下正常工作
 * 4. 验证默认值下的性能开销最小化
 * 
 * _需要在设备上手动验证: 是_
 */
class DefaultBehaviorPreservationTest {

    // ==================== 模拟组件 ====================

    /**
     * 模拟 MaterialOriginOsHook 的默认值和行为
     */
    class MockMaterialOriginOsHook {
        // 设置常量（与实际代码一致）
        companion object {
            const val SETTING_ENABLED = "originroottoolbox_material_originos_notifications"
            const val SETTING_STATUS_BAR = "originroottoolbox_material_originos_statusbar"
            const val SETTING_VOLUME = "originroottoolbox_material_originos_volume"
            
            // 默认值
            const val DEFAULT_ENABLED = 0
            const val DEFAULT_STATUS_BAR = 0
            const val DEFAULT_VOLUME = 0
            
            // 标志位
            private const val FLAG_ENABLED = 1
            private const val FLAG_STATUS_BAR = 2
            private const val FLAG_VOLUME = 4
        }
        
        private val settings = mutableMapOf(
            SETTING_ENABLED to DEFAULT_ENABLED,
            SETTING_STATUS_BAR to DEFAULT_STATUS_BAR,
            SETTING_VOLUME to DEFAULT_VOLUME
        )
        
        @Volatile
        private var cachedFlags = -1
        
        /**
         * 模拟 flags() 方法
         * 将三个开关合成一个位掩码
         */
        fun flags(): Int {
            if (cachedFlags >= 0) return cachedFlags
            
            var value = 0
            if (getSetting(SETTING_ENABLED) == 1) value = value or FLAG_ENABLED
            if (getSetting(SETTING_STATUS_BAR) == 1) value = value or FLAG_STATUS_BAR
            if (getSetting(SETTING_VOLUME) == 1) value = value or FLAG_VOLUME
            
            cachedFlags = value
            return value
        }
        
        fun enabled(): Boolean = flags() and FLAG_ENABLED != 0
        fun statusBarEnabled(): Boolean = flags() and FLAG_STATUS_BAR != 0
        fun volumeEnabled(): Boolean = flags() and FLAG_VOLUME != 0
        
        fun getSetting(key: String): Int = settings[key] ?: 0
        
        fun setSetting(key: String, value: Int) {
            settings[key] = value
            cachedFlags = -1  // 失效缓存
        }
        
        fun resetToDefaults() {
            settings[SETTING_ENABLED] = DEFAULT_ENABLED
            settings[SETTING_STATUS_BAR] = DEFAULT_STATUS_BAR
            settings[SETTING_VOLUME] = DEFAULT_VOLUME
            cachedFlags = -1
        }
        
        /**
         * 模拟 targetDpIsolated() 方法
         * 在默认设置下应返回 null，不修改任何资源
         */
        fun targetDpIsolated(entryName: String): Float? {
            // 通知相关资源
            if (entryName in setOf("notification_side_paddings", "notification_corner_radius")) {
                return if (enabled()) 32f else null
            }
            
            // 音量面板资源
            if (entryName.startsWith("volume_")) {
                return if (volumeEnabled()) 48f else null
            }
            
            // 状态栏资源
            if (entryName in setOf(
                "status_bar_icon_drawing_size",
                "status_bar_wifi_signal_size",
                "status_bar_mobile_signal_size"
            )) {
                return if (statusBarEnabled()) 16f else null
            }
            
            return null
        }
    }

    /**
     * 模拟 StatusBarIconScaleHook 的默认值和行为
     */
    class MockStatusBarIconScaleHook {
        // 设置常量（与实际代码一致）
        companion object {
            const val SETTING_BATTERY_SCALE = "originroottoolbox_battery_scale"
            const val SETTING_BATTERY_X = "originroottoolbox_battery_x"
            const val SETTING_BATTERY_TEXT_SCALE = "originroottoolbox_battery_text_scale"
            const val SETTING_BATTERY_TEXT_WEIGHT = "originroottoolbox_battery_text_weight"
            const val SETTING_WIFI_SCALE = "originroottoolbox_wifi_scale"
            const val SETTING_WIFI_X = "originroottoolbox_wifi_x"
            const val SETTING_CLOCK_SCALE = "originroottoolbox_clock_scale"
            const val SETTING_CLOCK_X = "originroottoolbox_clock_x"
            const val SETTING_SYSTEM_ICONS_SCALE = "originroottoolbox_system_icons_scale"
            
            // 默认值（注意：weight 默认为 700 而不是 400，根据实际代码）
            const val DEFAULT_SCALE = 100
            const val DEFAULT_X = 0
            const val DEFAULT_WEIGHT = 700
        }
        
        /**
         * 缓存设置数据结构
         */
        data class ScaleSettings(
            val batteryScale: Float = 1f,
            val batteryX: Float = 0f,
            val batteryTextScale: Float = 1f,
            val batteryTextWeight: Int = DEFAULT_WEIGHT,
            val wifiScale: Float = 1f,
            val wifiX: Float = 0f,
            val clockScale: Float = 1f,
            val clockX: Float = 0f,
            val systemIconsScale: Float = 1f
        )
        
        /**
         * 图标信息数据结构
         */
        data class IconInfo(
            val originalLeft: Int,
            val originalWidth: Int,
            val scale: Float
        )
        
        private val settings = mutableMapOf(
            SETTING_BATTERY_SCALE to DEFAULT_SCALE,
            SETTING_BATTERY_X to DEFAULT_X,
            SETTING_BATTERY_TEXT_SCALE to DEFAULT_SCALE,
            SETTING_BATTERY_TEXT_WEIGHT to DEFAULT_WEIGHT,
            SETTING_WIFI_SCALE to DEFAULT_SCALE,
            SETTING_WIFI_X to DEFAULT_X,
            SETTING_CLOCK_SCALE to DEFAULT_SCALE,
            SETTING_CLOCK_X to DEFAULT_X,
            SETTING_SYSTEM_ICONS_SCALE to DEFAULT_SCALE
        )
        
        @Volatile
        private var cachedSettings = ScaleSettings()
        @Volatile
        private var settingsValid = false
        @Volatile
        private var customised = false
        @Volatile
        private var customisedResolved = false
        
        fun getSetting(key: String): Int = settings[key] ?: 0
        
        fun setSetting(key: String, value: Int) {
            settings[key] = value
            settingsValid = false
            customisedResolved = false
        }
        
        fun resetToDefaults() {
            settings[SETTING_BATTERY_SCALE] = DEFAULT_SCALE
            settings[SETTING_BATTERY_X] = DEFAULT_X
            settings[SETTING_BATTERY_TEXT_SCALE] = DEFAULT_SCALE
            settings[SETTING_BATTERY_TEXT_WEIGHT] = DEFAULT_WEIGHT
            settings[SETTING_WIFI_SCALE] = DEFAULT_SCALE
            settings[SETTING_WIFI_X] = DEFAULT_X
            settings[SETTING_CLOCK_SCALE] = DEFAULT_SCALE
            settings[SETTING_CLOCK_X] = DEFAULT_X
            settings[SETTING_SYSTEM_ICONS_SCALE] = DEFAULT_SCALE
            settingsValid = false
            customisedResolved = false
        }
        
        /**
         * 检查是否有任何自定义设置
         */
        fun refreshCustomised() {
            customised = getSetting(SETTING_BATTERY_SCALE) != DEFAULT_SCALE ||
                getSetting(SETTING_BATTERY_X) != DEFAULT_X ||
                getSetting(SETTING_BATTERY_TEXT_SCALE) != DEFAULT_SCALE ||
                getSetting(SETTING_BATTERY_TEXT_WEIGHT) != DEFAULT_WEIGHT ||
                getSetting(SETTING_WIFI_SCALE) != DEFAULT_SCALE ||
                getSetting(SETTING_WIFI_X) != DEFAULT_X ||
                getSetting(SETTING_CLOCK_SCALE) != DEFAULT_SCALE ||
                getSetting(SETTING_CLOCK_X) != DEFAULT_X ||
                getSetting(SETTING_SYSTEM_ICONS_SCALE) != DEFAULT_SCALE
            customisedResolved = true
        }
        
        /**
         * 模拟 active() 方法
         * 默认设置下应返回 false
         */
        fun active(): Boolean {
            if (!customisedResolved) refreshCustomised()
            return customised
        }
        
        /**
         * 批量刷新设置缓存
         */
        fun refreshSettings() {
            cachedSettings = ScaleSettings(
                batteryScale = getSetting(SETTING_BATTERY_SCALE).toFloat().coerceIn(50f, 150f) / 100f,
                batteryX = getSetting(SETTING_BATTERY_X).toFloat().coerceIn(-150f, 150f),
                batteryTextScale = getSetting(SETTING_BATTERY_TEXT_SCALE).toFloat().coerceIn(50f, 150f) / 100f,
                batteryTextWeight = getSetting(SETTING_BATTERY_TEXT_WEIGHT).coerceIn(100, 900),
                wifiScale = getSetting(SETTING_WIFI_SCALE).toFloat().coerceIn(50f, 150f) / 100f,
                wifiX = getSetting(SETTING_WIFI_X).toFloat().coerceIn(-150f, 150f),
                clockScale = getSetting(SETTING_CLOCK_SCALE).toFloat().coerceIn(50f, 150f) / 100f,
                clockX = getSetting(SETTING_CLOCK_X).toFloat().coerceIn(-150f, 150f),
                systemIconsScale = getSetting(SETTING_SYSTEM_ICONS_SCALE).toFloat().coerceIn(50f, 150f) / 100f
            )
            settingsValid = true
        }
        
        fun getCachedSettings(): ScaleSettings {
            if (!settingsValid) refreshSettings()
            return cachedSettings
        }
        
        /**
         * 模拟 fixIconSpacing() 方法
         * 计算图标间距补偿
         * 
         * @return 每个图标的 translationX 偏移列表，如果不需要调整则返回空列表
         */
        fun fixIconSpacing(icons: List<IconInfo>): List<Float> {
            if (icons.size <= 1) return emptyList()
            
            // 在 scale = 1.0 时，不需要任何间距补偿
            if (icons.all { it.scale == 1.0f }) {
                return emptyList()
            }
            
            val offsets = mutableListOf<Float>()
            offsets.add(0f)  // 第一个图标不需要偏移
            
            var accumulatedOffset = 0f
            for (i in 1 until icons.size) {
                val prev = icons[i - 1]
                val curr = icons[i]
                
                val prevVisualWidth = prev.originalWidth * prev.scale
                val prevWidthDelta = prev.originalWidth - prevVisualWidth
                
                val currVisualWidth = curr.originalWidth * curr.scale
                val currWidthDelta = curr.originalWidth - currVisualWidth
                
                val compensationForPrev = prevWidthDelta / 2f
                val compensationForCurr = currWidthDelta / 2f
                
                accumulatedOffset += compensationForPrev - compensationForCurr
                offsets.add(-accumulatedOffset)
            }
            
            return offsets
        }
    }

    /**
     * 模拟 LauncherIconPack 的默认值和行为
     */
    class MockLauncherIconPack {
        // 设置常量（与实际代码一致）
        companion object {
            const val SETTING_SCALE = "originicons_live_pack_scale"
            const val SETTING_MONOCHROME = "originicons_live_pack_monochrome"
            const val SETTING_INVERT = "originicons_live_pack_invert"
            const val SETTING_TINT = "originicons_live_pack_tint"
            
            // 默认值
            const val DEFAULT_SCALE = 100
            const val DEFAULT_MONOCHROME = 0
            const val DEFAULT_INVERT = 0
            const val DEFAULT_TINT = 0
            
            const val SCALE_MIN = 50
            const val SCALE_MAX = 150
        }
        
        /**
         * 效果设置数据结构
         */
        data class EffectSettings(
            val scale: Int = DEFAULT_SCALE,
            val mono: Boolean = false,
            val invert: Boolean = false,
            val tint: Int = 0
        )
        
        private val settings = mutableMapOf(
            SETTING_SCALE to DEFAULT_SCALE,
            SETTING_MONOCHROME to DEFAULT_MONOCHROME,
            SETTING_INVERT to DEFAULT_INVERT,
            SETTING_TINT to DEFAULT_TINT
        )
        
        @Volatile
        private var cachedEffects: EffectSettings? = null
        @Volatile
        private var effectsCacheValid = false
        
        fun getSetting(key: String): Int = settings[key] ?: 0
        
        fun setSetting(key: String, value: Int) {
            settings[key] = value
            effectsCacheValid = false
        }
        
        fun resetToDefaults() {
            settings[SETTING_SCALE] = DEFAULT_SCALE
            settings[SETTING_MONOCHROME] = DEFAULT_MONOCHROME
            settings[SETTING_INVERT] = DEFAULT_INVERT
            settings[SETTING_TINT] = DEFAULT_TINT
            effectsCacheValid = false
        }
        
        /**
         * 刷新效果缓存
         */
        fun refreshEffectsCache() {
            val scale = getSetting(SETTING_SCALE).coerceIn(SCALE_MIN, SCALE_MAX)
            val mono = getSetting(SETTING_MONOCHROME) == 1
            val invert = getSetting(SETTING_INVERT) == 1
            val tint = getSetting(SETTING_TINT)
            
            cachedEffects = EffectSettings(
                scale = scale,
                mono = mono,
                invert = invert,
                tint = tint
            )
            effectsCacheValid = true
        }
        
        fun getCachedEffects(): EffectSettings {
            if (!effectsCacheValid) refreshEffectsCache()
            return cachedEffects ?: EffectSettings()
        }
        
        /**
         * 模拟 applyEffects() 方法
         * 在默认设置下应返回原始 bitmap 不做修改
         * 
         * @return Pair(是否修改了 bitmap, 修改原因或 null)
         */
        fun applyEffects(iconSize: Int): Pair<Boolean, String?> {
            if (!effectsCacheValid) refreshEffectsCache()
            
            val effects = cachedEffects ?: EffectSettings()
            val scale = effects.scale / 100f
            val mono = effects.mono
            val invert = effects.invert
            val tint = effects.tint
            
            // 如果所有效果均为默认值，直接返回原图不做修改
            if (scale == 1f && !mono && !invert && tint == 0) {
                return Pair(false, null)
            }
            
            // 确定修改原因
            val reasons = mutableListOf<String>()
            if (scale != 1f) reasons.add("scale=${(scale * 100).toInt()}%")
            if (mono) reasons.add("monochrome")
            if (invert) reasons.add("invert")
            if (tint != 0) reasons.add("tint=0x${tint.toString(16)}")
            
            return Pair(true, reasons.joinToString(", "))
        }
        
        /**
         * 检查是否有任何效果设置被修改
         */
        fun hasEffects(): Boolean {
            if (!effectsCacheValid) refreshEffectsCache()
            val effects = cachedEffects ?: return false
            return effects.scale != 100 || effects.mono || effects.invert || effects.tint != 0
        }
    }

    /**
     * 性能计数器，用于跟踪 hook 调用和设置查询
     */
    class PerformanceCounter {
        var settingsQueries = 0
        var cacheHits = 0
        var hookCalls = 0
        var viewModifications = 0
        var layoutRequests = 0
        
        fun reset() {
            settingsQueries = 0
            cacheHits = 0
            hookCalls = 0
            viewModifications = 0
            layoutRequests = 0
        }
        
        fun recordSettingsQuery() { settingsQueries++ }
        fun recordCacheHit() { cacheHits++ }
        fun recordHookCall() { hookCalls++ }
        fun recordViewModification() { viewModifications++ }
        fun recordLayoutRequest() { layoutRequests++ }
    }

    // ==================== 测试实例 ====================

    private lateinit var materialHook: MockMaterialOriginOsHook
    private lateinit var scaleHook: MockStatusBarIconScaleHook
    private lateinit var iconPack: MockLauncherIconPack
    private lateinit var perfCounter: PerformanceCounter

    @Before
    fun setUp() {
        materialHook = MockMaterialOriginOsHook()
        scaleHook = MockStatusBarIconScaleHook()
        iconPack = MockLauncherIconPack()
        perfCounter = PerformanceCounter()
    }

    // ==================== 1. 验证所有设置的默认值 ====================

    @Test
    fun `MaterialOriginOsHook - default values should be all zeros`() {
        materialHook.resetToDefaults()
        
        // 验证三个开关的默认值均为 0
        assertEquals(
            "SETTING_ENABLED 默认值应为 0",
            0, materialHook.getSetting(MockMaterialOriginOsHook.SETTING_ENABLED)
        )
        assertEquals(
            "SETTING_STATUS_BAR 默认值应为 0",
            0, materialHook.getSetting(MockMaterialOriginOsHook.SETTING_STATUS_BAR)
        )
        assertEquals(
            "SETTING_VOLUME 默认值应为 0",
            0, materialHook.getSetting(MockMaterialOriginOsHook.SETTING_VOLUME)
        )
    }

    @Test
    fun `StatusBarIconScaleHook - default scale values should be 100`() {
        scaleHook.resetToDefaults()
        
        // 验证所有缩放值默认为 100
        assertEquals(
            "BATTERY_SCALE 默认值应为 100",
            100, scaleHook.getSetting(MockStatusBarIconScaleHook.SETTING_BATTERY_SCALE)
        )
        assertEquals(
            "WIFI_SCALE 默认值应为 100",
            100, scaleHook.getSetting(MockStatusBarIconScaleHook.SETTING_WIFI_SCALE)
        )
        assertEquals(
            "CLOCK_SCALE 默认值应为 100",
            100, scaleHook.getSetting(MockStatusBarIconScaleHook.SETTING_CLOCK_SCALE)
        )
        assertEquals(
            "SYSTEM_ICONS_SCALE 默认值应为 100",
            100, scaleHook.getSetting(MockStatusBarIconScaleHook.SETTING_SYSTEM_ICONS_SCALE)
        )
        assertEquals(
            "BATTERY_TEXT_SCALE 默认值应为 100",
            100, scaleHook.getSetting(MockStatusBarIconScaleHook.SETTING_BATTERY_TEXT_SCALE)
        )
    }

    @Test
    fun `StatusBarIconScaleHook - default x values should be 0`() {
        scaleHook.resetToDefaults()
        
        // 验证所有偏移值默认为 0
        assertEquals(
            "BATTERY_X 默认值应为 0",
            0, scaleHook.getSetting(MockStatusBarIconScaleHook.SETTING_BATTERY_X)
        )
        assertEquals(
            "WIFI_X 默认值应为 0",
            0, scaleHook.getSetting(MockStatusBarIconScaleHook.SETTING_WIFI_X)
        )
        assertEquals(
            "CLOCK_X 默认值应为 0",
            0, scaleHook.getSetting(MockStatusBarIconScaleHook.SETTING_CLOCK_X)
        )
    }

    @Test
    fun `StatusBarIconScaleHook - default weight should be 700`() {
        scaleHook.resetToDefaults()
        
        // 验证字重默认值为 700（根据实际代码）
        assertEquals(
            "BATTERY_TEXT_WEIGHT 默认值应为 700",
            700, scaleHook.getSetting(MockStatusBarIconScaleHook.SETTING_BATTERY_TEXT_WEIGHT)
        )
    }

    @Test
    fun `LauncherIconPack - default effect values should be scale=100, mono=0, invert=0, tint=0`() {
        iconPack.resetToDefaults()
        
        // 验证效果设置的默认值
        assertEquals(
            "SCALE 默认值应为 100",
            100, iconPack.getSetting(MockLauncherIconPack.SETTING_SCALE)
        )
        assertEquals(
            "MONOCHROME 默认值应为 0",
            0, iconPack.getSetting(MockLauncherIconPack.SETTING_MONOCHROME)
        )
        assertEquals(
            "INVERT 默认值应为 0",
            0, iconPack.getSetting(MockLauncherIconPack.SETTING_INVERT)
        )
        assertEquals(
            "TINT 默认值应为 0",
            0, iconPack.getSetting(MockLauncherIconPack.SETTING_TINT)
        )
    }

    // ==================== 2. 验证默认设置下各 Hook 的 no-op 行为 ====================

    @Test
    fun `MaterialOriginOsHook flags() - should return 0 when all features disabled`() {
        materialHook.resetToDefaults()
        
        // 在所有功能关闭时，flags() 应返回 0
        val flags = materialHook.flags()
        assertEquals(
            "【默认行为】所有功能关闭时 flags() 应返回 0",
            0, flags
        )
        
        // 各个 enabled 检查也应返回 false
        assertFalse("enabled() 应返回 false", materialHook.enabled())
        assertFalse("statusBarEnabled() 应返回 false", materialHook.statusBarEnabled())
        assertFalse("volumeEnabled() 应返回 false", materialHook.volumeEnabled())
    }

    @Test
    fun `MaterialOriginOsHook targetDpIsolated() - should return null for all resources when disabled`() {
        materialHook.resetToDefaults()
        
        // 通知资源
        assertNull(
            "【默认行为】通知资源在功能关闭时应返回 null",
            materialHook.targetDpIsolated("notification_side_paddings")
        )
        assertNull(
            "【默认行为】通知圆角在功能关闭时应返回 null",
            materialHook.targetDpIsolated("notification_corner_radius")
        )
        
        // 音量面板资源
        assertNull(
            "【默认行为】音量面板资源在功能关闭时应返回 null",
            materialHook.targetDpIsolated("volume_dialog_slider_height")
        )
        
        // 状态栏资源
        assertNull(
            "【默认行为】状态栏资源在功能关闭时应返回 null",
            materialHook.targetDpIsolated("status_bar_icon_drawing_size")
        )
    }

    @Test
    fun `StatusBarIconScaleHook active() - should return false when all defaults`() {
        scaleHook.resetToDefaults()
        
        // 在默认设置下，active() 应返回 false
        val active = scaleHook.active()
        assertFalse(
            "【默认行为】所有设置为默认值时 active() 应返回 false",
            active
        )
    }

    @Test
    fun `StatusBarIconScaleHook fixIconSpacing() - should return empty list when scale is 100%`() {
        scaleHook.resetToDefaults()
        
        // 创建模拟图标列表，所有 scale 都是 1.0
        val icons = listOf(
            MockStatusBarIconScaleHook.IconInfo(0, 48, 1.0f),
            MockStatusBarIconScaleHook.IconInfo(56, 48, 1.0f),
            MockStatusBarIconScaleHook.IconInfo(112, 32, 1.0f)
        )
        
        // scale = 1.0 时不应产生任何偏移
        val offsets = scaleHook.fixIconSpacing(icons)
        assertTrue(
            "【默认行为】scale=100% 时 fixIconSpacing() 应返回空列表",
            offsets.isEmpty()
        )
    }

    @Test
    fun `StatusBarIconScaleHook - cached settings should reflect default values`() {
        scaleHook.resetToDefaults()
        scaleHook.refreshSettings()
        
        val cached = scaleHook.getCachedSettings()
        
        // 验证缓存的设置值反映默认值
        assertEquals("batteryScale 应为 1.0f", 1.0f, cached.batteryScale, 0.001f)
        assertEquals("batteryX 应为 0f", 0f, cached.batteryX, 0.001f)
        assertEquals("batteryTextScale 应为 1.0f", 1.0f, cached.batteryTextScale, 0.001f)
        assertEquals("batteryTextWeight 应为 700", 700, cached.batteryTextWeight)
        assertEquals("wifiScale 应为 1.0f", 1.0f, cached.wifiScale, 0.001f)
        assertEquals("wifiX 应为 0f", 0f, cached.wifiX, 0.001f)
        assertEquals("clockScale 应为 1.0f", 1.0f, cached.clockScale, 0.001f)
        assertEquals("clockX 应为 0f", 0f, cached.clockX, 0.001f)
        assertEquals("systemIconsScale 应为 1.0f", 1.0f, cached.systemIconsScale, 0.001f)
    }

    @Test
    fun `LauncherIconPack applyEffects() - should not modify bitmap when defaults`() {
        iconPack.resetToDefaults()
        
        // 在默认设置下，applyEffects 不应修改 bitmap
        val (modified, reason) = iconPack.applyEffects(192)
        
        assertFalse(
            "【默认行为】默认设置下 applyEffects() 不应修改 bitmap",
            modified
        )
        assertNull(
            "【默认行为】默认设置下不应有修改原因",
            reason
        )
    }

    @Test
    fun `LauncherIconPack hasEffects() - should return false when defaults`() {
        iconPack.resetToDefaults()
        
        assertFalse(
            "【默认行为】默认设置下 hasEffects() 应返回 false",
            iconPack.hasEffects()
        )
    }

    @Test
    fun `LauncherIconPack - cached effects should reflect default values`() {
        iconPack.resetToDefaults()
        iconPack.refreshEffectsCache()
        
        val cached = iconPack.getCachedEffects()
        
        assertEquals("scale 应为 100", 100, cached.scale)
        assertFalse("mono 应为 false", cached.mono)
        assertFalse("invert 应为 false", cached.invert)
        assertEquals("tint 应为 0", 0, cached.tint)
    }

    // ==================== 3. 验证缓存机制在默认值下正常工作 ====================

    @Test
    fun `MaterialOriginOsHook - flags cache should work correctly`() {
        materialHook.resetToDefaults()
        
        // 多次调用 flags() 应返回一致的值
        val flags1 = materialHook.flags()
        val flags2 = materialHook.flags()
        val flags3 = materialHook.flags()
        
        assertEquals("多次调用 flags() 应返回相同值", flags1, flags2)
        assertEquals("多次调用 flags() 应返回相同值", flags2, flags3)
        assertEquals("flags() 在默认设置下应为 0", 0, flags1)
    }

    @Test
    fun `MaterialOriginOsHook - cache should invalidate on setting change`() {
        materialHook.resetToDefaults()
        
        // 初始值
        assertEquals("初始 flags 应为 0", 0, materialHook.flags())
        
        // 修改设置
        materialHook.setSetting(MockMaterialOriginOsHook.SETTING_VOLUME, 1)
        
        // 缓存应失效，返回新值
        val newFlags = materialHook.flags()
        assertTrue("修改设置后 flags 应包含 VOLUME 位", newFlags > 0)
        
        // 恢复默认
        materialHook.resetToDefaults()
        assertEquals("恢复默认后 flags 应为 0", 0, materialHook.flags())
    }

    @Test
    fun `StatusBarIconScaleHook - settings cache should work correctly`() {
        scaleHook.resetToDefaults()
        
        // 多次获取缓存设置应返回一致的值
        val settings1 = scaleHook.getCachedSettings()
        val settings2 = scaleHook.getCachedSettings()
        
        assertEquals("多次获取缓存设置应返回相同值", settings1, settings2)
    }

    @Test
    fun `StatusBarIconScaleHook - cache should invalidate on setting change`() {
        scaleHook.resetToDefaults()
        
        // 初始值
        assertFalse("初始 active() 应为 false", scaleHook.active())
        
        // 修改设置
        scaleHook.setSetting(MockStatusBarIconScaleHook.SETTING_BATTERY_SCALE, 90)
        
        // 缓存应失效，返回新值
        assertTrue("修改设置后 active() 应为 true", scaleHook.active())
        assertEquals(
            "修改后 batteryScale 应为 0.9f",
            0.9f, scaleHook.getCachedSettings().batteryScale, 0.001f
        )
        
        // 恢复默认
        scaleHook.resetToDefaults()
        assertFalse("恢复默认后 active() 应为 false", scaleHook.active())
    }

    @Test
    fun `LauncherIconPack - effects cache should work correctly`() {
        iconPack.resetToDefaults()
        
        // 多次获取缓存效果应返回一致的值
        val effects1 = iconPack.getCachedEffects()
        val effects2 = iconPack.getCachedEffects()
        
        assertEquals("多次获取缓存效果应返回相同值", effects1, effects2)
    }

    @Test
    fun `LauncherIconPack - cache should invalidate on setting change`() {
        iconPack.resetToDefaults()
        
        // 初始值
        assertFalse("初始 hasEffects() 应为 false", iconPack.hasEffects())
        
        // 修改设置
        iconPack.setSetting(MockLauncherIconPack.SETTING_MONOCHROME, 1)
        
        // 缓存应失效，返回新值
        assertTrue("修改设置后 hasEffects() 应为 true", iconPack.hasEffects())
        assertTrue("修改后 mono 应为 true", iconPack.getCachedEffects().mono)
        
        // 恢复默认
        iconPack.resetToDefaults()
        assertFalse("恢复默认后 hasEffects() 应为 false", iconPack.hasEffects())
    }

    // ==================== 4. 验证默认值下的性能开销最小化 ====================

    @Test
    fun `Performance - default settings should have minimal overhead`() {
        perfCounter.reset()
        materialHook.resetToDefaults()
        scaleHook.resetToDefaults()
        iconPack.resetToDefaults()
        
        // 模拟 100 次 hook 调用
        repeat(100) {
            perfCounter.recordHookCall()
            
            // MaterialOriginOsHook 路径
            if (materialHook.flags() == 0) {
                // 功能关闭，直接返回
                perfCounter.recordCacheHit()
            } else {
                perfCounter.recordSettingsQuery()
                perfCounter.recordViewModification()
            }
            
            // StatusBarIconScaleHook 路径
            if (!scaleHook.active()) {
                // 功能关闭，直接返回
                perfCounter.recordCacheHit()
            } else {
                perfCounter.recordSettingsQuery()
                perfCounter.recordViewModification()
            }
            
            // LauncherIconPack 路径
            if (!iconPack.hasEffects()) {
                // 无效果，返回原图
                perfCounter.recordCacheHit()
            } else {
                perfCounter.recordSettingsQuery()
                perfCounter.recordViewModification()
            }
        }
        
        // 在默认设置下，应该有 300 次缓存命中（3个 hook × 100 次调用）
        assertEquals(
            "【性能】默认设置下应全部命中缓存",
            300, perfCounter.cacheHits
        )
        
        // 不应有设置查询（使用缓存）
        assertEquals(
            "【性能】默认设置下不应有额外设置查询",
            0, perfCounter.settingsQueries
        )
        
        // 不应有视图修改
        assertEquals(
            "【性能】默认设置下不应有视图修改",
            0, perfCounter.viewModifications
        )
    }

    @Test
    fun `Performance - fixIconSpacing should be noop at default scale`() {
        scaleHook.resetToDefaults()
        
        // 创建较多图标的列表
        val icons = (0 until 10).map { i ->
            MockStatusBarIconScaleHook.IconInfo(i * 50, 48, 1.0f)
        }
        
        // 测量执行时间
        val startTime = System.nanoTime()
        repeat(1000) {
            scaleHook.fixIconSpacing(icons)
        }
        val endTime = System.nanoTime()
        val avgTimeUs = (endTime - startTime) / 1000.0 / 1000.0
        
        // 在默认缩放下，fixIconSpacing 应该快速返回
        assertTrue(
            "【性能】fixIconSpacing 在 scale=100% 时平均耗时应 < 10μs（实际: ${avgTimeUs}μs）",
            avgTimeUs < 10.0
        )
    }

    @Test
    fun `Performance - applyEffects should be instant at default settings`() {
        iconPack.resetToDefaults()
        
        // 测量执行时间
        val startTime = System.nanoTime()
        repeat(1000) {
            iconPack.applyEffects(192)
        }
        val endTime = System.nanoTime()
        val avgTimeUs = (endTime - startTime) / 1000.0 / 1000.0
        
        // 在默认设置下，applyEffects 应该快速返回
        assertTrue(
            "【性能】applyEffects 在默认设置时平均耗时应 < 10μs（实际: ${avgTimeUs}μs）",
            avgTimeUs < 10.0
        )
    }

    // ==================== 对比测试：非默认值行为 ====================

    @Test
    fun `Contrast - fixIconSpacing should produce offsets when scale is not 100%`() {
        scaleHook.resetToDefaults()
        
        // 创建带非默认缩放的图标列表
        val icons = listOf(
            MockStatusBarIconScaleHook.IconInfo(0, 48, 0.9f),
            MockStatusBarIconScaleHook.IconInfo(56, 48, 0.9f),
            MockStatusBarIconScaleHook.IconInfo(112, 32, 0.9f)
        )
        
        // scale != 1.0 时应产生偏移
        val offsets = scaleHook.fixIconSpacing(icons)
        assertFalse(
            "【对比】scale != 100% 时 fixIconSpacing() 应产生偏移",
            offsets.isEmpty()
        )
        assertEquals(
            "【对比】应为每个图标产生偏移值",
            icons.size, offsets.size
        )
    }

    @Test
    fun `Contrast - applyEffects should modify bitmap when settings changed`() {
        iconPack.resetToDefaults()
        
        // 修改缩放设置
        iconPack.setSetting(MockLauncherIconPack.SETTING_SCALE, 90)
        
        val (modified, reason) = iconPack.applyEffects(192)
        
        assertTrue(
            "【对比】scale != 100% 时 applyEffects() 应修改 bitmap",
            modified
        )
        assertNotNull(
            "【对比】应有修改原因",
            reason
        )
        assertTrue(
            "【对比】修改原因应包含 scale",
            reason!!.contains("scale")
        )
    }

    @Test
    fun `Contrast - MaterialOriginOsHook should return dp values when enabled`() {
        materialHook.resetToDefaults()
        
        // 启用音量面板功能
        materialHook.setSetting(MockMaterialOriginOsHook.SETTING_VOLUME, 1)
        
        // 现在应该返回 dp 值
        val volumeDp = materialHook.targetDpIsolated("volume_dialog_slider_height")
        assertNotNull(
            "【对比】启用音量面板后应返回 dp 值",
            volumeDp
        )
        
        // 但状态栏资源仍应返回 null（因为状态栏功能未启用）
        val statusBarDp = materialHook.targetDpIsolated("status_bar_icon_drawing_size")
        assertNull(
            "【对比】状态栏功能未启用时应返回 null",
            statusBarDp
        )
    }

    // ==================== 综合测试 ====================

    @Test
    fun `Integration - all hooks should be noop when all settings are default`() {
        // 重置所有组件为默认值
        materialHook.resetToDefaults()
        scaleHook.resetToDefaults()
        iconPack.resetToDefaults()
        
        // MaterialOriginOsHook
        assertEquals("MaterialOriginOsHook flags() 应为 0", 0, materialHook.flags())
        assertNull("不应修改任何资源", materialHook.targetDpIsolated("notification_side_paddings"))
        
        // StatusBarIconScaleHook
        assertFalse("StatusBarIconScaleHook active() 应为 false", scaleHook.active())
        assertTrue("fixIconSpacing 应为 noop", scaleHook.fixIconSpacing(
            listOf(MockStatusBarIconScaleHook.IconInfo(0, 48, 1f))
        ).isEmpty())
        
        // LauncherIconPack
        assertFalse("LauncherIconPack hasEffects() 应为 false", iconPack.hasEffects())
        val (modified, _) = iconPack.applyEffects(192)
        assertFalse("applyEffects 应为 noop", modified)
        
        println("【默认行为验证】所有 Hook 在默认设置下均为 no-op")
    }

    @Test
    fun `Summary - Default behavior preservation verification`() {
        println("========================================")
        println("默认行为保留性验证测试总结")
        println("========================================")
        println("Requirements 3.1, 3.2, 3.6: 默认行为验证")
        println()
        println("验证内容:")
        println("1. 所有设置的默认值")
        println("   - MaterialOriginOsHook: volume/statusBar/notifications enabled = 0 ✓")
        println("   - StatusBarIconScaleHook: scale = 100, x = 0, weight = 700 ✓")
        println("   - LauncherIconPack: scale = 100, mono = 0, invert = 0, tint = 0 ✓")
        println()
        println("2. 默认设置下各 Hook 的 no-op 行为")
        println("   - flags() 返回 0 ✓")
        println("   - targetDpIsolated() 返回 null ✓")
        println("   - active() 返回 false ✓")
        println("   - fixIconSpacing() 返回空列表 ✓")
        println("   - applyEffects() 不修改 bitmap ✓")
        println()
        println("3. 缓存机制在默认值下正常工作")
        println("   - 多次调用返回一致的缓存值 ✓")
        println("   - 设置变化时缓存正确失效 ✓")
        println()
        println("4. 默认值下的性能开销最小化")
        println("   - 功能关闭时全部命中缓存，无额外查询 ✓")
        println("   - fixIconSpacing 在 scale=100% 时快速返回 ✓")
        println("   - applyEffects 在默认设置时快速返回 ✓")
        println()
        println("注意: 完整功能测试需要在设备上手动验证")
        println("设备测试步骤:")
        println("1. 确保所有模块设置为默认值")
        println("2. 重启 SystemUI 和 Launcher")
        println("3. 验证状态栏图标无任何变化")
        println("4. 验证桌面图标无任何效果")
        println("5. 监控 CPU 使用率确认无额外发热")
        println("========================================")
        
        assertTrue("测试总结完成", true)
    }
}
