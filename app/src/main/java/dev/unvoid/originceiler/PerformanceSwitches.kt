package dev.unvoid.originceiler

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Performance optimization switches (P0-2 through P2-1) from the OriginCeiler AI修复任务书.
 * Each switch defaults to ON (1) and can be turned off to roll back that specific optimization.
 * 
 * Switch naming: sw_p02, sw_p03, sw_p04, sw_p05, sw_p12, sw_p13, sw_p14, sw_p21
 * Storage: Settings.Global (same mechanism as KyantGlass settings)
 */
object PerformanceSwitches {
    const val PREFIX = "originceiler_perf_"
    
    // P0-2: 收窄光照重绘扇出 - 只 invalidate 带光照标记且可见的玻璃面
    const val KEY_SW_P02 = PREFIX + "sw_p02"
    
    // P0-3: 光照回调与 apply 解绑 - 轻回调只写 lightAngle uniform
    const val KEY_SW_P03 = PREFIX + "sw_p03"
    
    // P0-4: 桌面进程独立总开关 - 桌面 hook 与玻璃效果单独成组
    const val KEY_SW_P04 = PREFIX + "sw_p04"
    
    // P0-5: 安全模式兜底 - 紧急入口 + 自动兜底机制
    const val KEY_SW_P05 = PREFIX + "sw_p05"
    
    // P1-2: saveLayerAlpha 跳过无用离屏层
    const val KEY_SW_P12 = PREFIX + "sw_p12"
    
    // P1-3: popIn 模糊滤镜量化缓存
    const val KEY_SW_P13 = PREFIX + "sw_p13"
    
    // P1-4: 按温度自动降级玻璃
    const val KEY_SW_P14 = PREFIX + "sw_p14"
    
    // P2-1: 背景图半尺寸捕获
    const val KEY_SW_P21 = PREFIX + "sw_p21"
    
    // All switches default to ON (1)
    val DEFAULTS = mapOf(
        KEY_SW_P02 to 1,
        KEY_SW_P03 to 1,
        KEY_SW_P04 to 1,
        KEY_SW_P05 to 1,
        KEY_SW_P12 to 1,
        KEY_SW_P13 to 1,
        KEY_SW_P14 to 1,
        KEY_SW_P21 to 1
    )
    
    @Volatile private var values = HashMap<String, Int>()
    private val observerInstalled = AtomicBoolean(false)
    private val listeners = mutableListOf<() -> Unit>()
    
    fun ensureConfig(context: Context) {
        if (!observerInstalled.compareAndSet(false, true)) return
        val cr = context.applicationContext?.contentResolver ?: context.contentResolver
        fun load() {
            val newValues = HashMap<String, Int>()
            DEFAULTS.keys.forEach { key ->
                newValues[key] = runCatching { 
                    Settings.Global.getInt(cr, key, DEFAULTS[key] ?: 1) 
                }.getOrDefault(DEFAULTS[key] ?: 1)
            }
            values = newValues
        }
        load()
        runCatching {
            cr.registerContentObserver(Settings.Global.CONTENT_URI, true, 
                object : android.database.ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean, uri: android.net.Uri?) {
                        if (uri?.lastPathSegment?.startsWith(PREFIX) != true) return
                        load()
                        synchronized(listeners) { listeners.toList() }.forEach { runCatching { it() } }
                    }
                })
        }
    }
    
    fun isEnabled(key: String): Boolean = values[key] ?: DEFAULTS[key] ?: 1 == 1
    
    fun onConfigChanged(listener: () -> Unit) {
        synchronized(listeners) { listeners += listener }
    }
    
    // ---------------------------------------------------------------- P1-1: Glass quality tiers
    
    /**
     * P1-1: Three-tier quality for each glass surface.
     * 0 = realtime filter chain (default)
     * 1 = static blur (re-capture only on background change)
     * 2 = solid color (zero filters)
     */
    enum class GlassTier(val value: Int) {
        REALTIME(0),
        STATIC_BLUR(1),
        SOLID_COLOR(2)
    }
    
    /** Per-surface tier storage: surface ID -> tier */
    private val surfaceTiers = HashMap<String, GlassTier>()
    /** User's chosen tier (not affected by auto-downgrade) */
    private val userTiers = HashMap<String, GlassTier>()
    
    fun getSurfaceTier(surfaceId: String): GlassTier {
        return surfaceTiers[surfaceId] ?: GlassTier.REALTIME
    }
    
    fun setSurfaceTier(surfaceId: String, tier: GlassTier, isUserChoice: Boolean = true) {
        surfaceTiers[surfaceId] = tier
        if (isUserChoice) userTiers[surfaceId] = tier
    }
    
    fun getUserTier(surfaceId: String): GlassTier {
        return userTiers[surfaceId] ?: GlassTier.REALTIME
    }
    
    // ---------------------------------------------------------------- P1-4: Temperature-based auto-downgrade
    
    @Volatile private var currentThermalState = 0
    @Volatile private var currentBatteryTemp = 0f
    @Volatile private var lastDowngradeTime = 0L
    @Volatile private var autoDowngraded = false
    private const val RECOVERY_HOLD_MS = 5 * 60 * 1000L // 5 minutes
    
    // Thresholds (can be adjusted)
    const val THERMAL_STATE_STATIC_BLUR = 3  // 热状态 >= 3 -> 静态模糊
    const val THERMAL_STATE_SOLID_COLOR = 4  // 热状态 >= 4 -> 纯色
    const val BATTERY_TEMP_STATIC_BLUR = 43f // 电池 >= 43°C -> 静态模糊
    const val THERMAL_STATE_RECOVERY = 2     // 热状态 <= 2 才恢复
    const val BATTERY_TEMP_RECOVERY = 40f    // 电池 <= 40°C 才恢复
    
    fun updateThermalState(state: Int, batteryTemp: Float) {
        if (!isEnabled(KEY_SW_P14)) return
        
        currentThermalState = state
        currentBatteryTemp = batteryTemp
        
        val now = SystemClock.uptimeMillis()
        val shouldDowngradeToSolid = state >= THERMAL_STATE_SOLID_COLOR
        val shouldDowngradeToStatic = state >= THERMAL_STATE_STATIC_BLUR || batteryTemp >= BATTERY_TEMP_STATIC_BLUR
        val canRecover = state <= THERMAL_STATE_RECOVERY && batteryTemp <= BATTERY_TEMP_RECOVERY &&
                         (now - lastDowngradeTime >= RECOVERY_HOLD_MS)
        
        when {
            shouldDowngradeToSolid -> {
                downgradeAllSurfaces(GlassTier.SOLID_COLOR)
                lastDowngradeTime = now
                autoDowngraded = true
            }
            shouldDowngradeToStatic -> {
                downgradeAllSurfaces(GlassTier.STATIC_BLUR)
                lastDowngradeTime = now
                autoDowngraded = true
            }
            canRecover && autoDowngraded -> {
                restoreUserTiers()
                autoDowngraded = false
            }
        }
    }
    
    private fun downgradeAllSurfaces(tier: GlassTier) {
        surfaceTiers.keys.toList().forEach { id ->
            val current = surfaceTiers[id] ?: GlassTier.REALTIME
            if (current.value < tier.value) {
                surfaceTiers[id] = tier
            }
        }
    }
    
    private fun restoreUserTiers() {
        userTiers.forEach { (id, tier) ->
            surfaceTiers[id] = tier
        }
    }
    
    // ---------------------------------------------------------------- Memory-based auto-downgrade
    
    @Volatile private var memoryDowngraded = false
    
    /**
     * 低内存时自动降级所有玻璃效果
     * 由 MemoryOptimizer 调用
     */
    fun downgradeForMemory(tier: GlassTier) {
        downgradeAllSurfaces(tier)
        memoryDowngraded = true
    }
    
    /**
     * 内存恢复后还原用户设置
     */
    fun restoreFromMemoryDowngrade() {
        if (memoryDowngraded) {
            restoreUserTiers()
            memoryDowngraded = false
        }
    }
    
    // ---------------------------------------------------------------- P0-5: Desktop safety mode
    
    @Volatile var desktopSafetyModeActive = false
        private set
    @Volatile var lastSafetyTriggerTime = 0L
        private set
    private var noFrameCount = 0
    private const val NO_FRAME_THRESHOLD = 10 // 连续 10 次无帧检测触发安全模式
    
    /**
     * Emergency entry point: immediately disable all desktop effects.
     * Can be called from the module's settings activity without returning to desktop.
     */
    fun activateDesktopSafetyMode() {
        desktopSafetyModeActive = true
        lastSafetyTriggerTime = SystemClock.uptimeMillis()
        // This will cause isDesktopEffectsEnabled() to return false
    }
    
    fun deactivateDesktopSafetyMode() {
        desktopSafetyModeActive = false
        noFrameCount = 0
    }
    
    /**
     * Auto-fallback: called when desktop frame rendering is monitored.
     * If no frames are rendered for too long, auto-trigger safety mode.
     */
    fun reportDesktopFrameStatus(hasFrame: Boolean) {
        if (!isEnabled(KEY_SW_P05)) return
        
        if (hasFrame) {
            noFrameCount = 0
        } else {
            noFrameCount++
            if (noFrameCount >= NO_FRAME_THRESHOLD && !desktopSafetyModeActive) {
                activateDesktopSafetyMode()
            }
        }
    }
    
    /**
     * Check if desktop effects should be enabled.
     * Returns false if:
     * - sw_p04 is off (desktop group disabled by user)
     * - Desktop safety mode is active (P0-5 triggered)
     */
    fun isDesktopEffectsEnabled(): Boolean {
        if (!isEnabled(KEY_SW_P04)) return false
        if (desktopSafetyModeActive) return false
        return true
    }
}
