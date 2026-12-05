package dev.unvoid.originceiler

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.LruCache
import android.view.VelocityTracker
import de.robv.android.xposed.XposedBridge
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 统一的内存优化管理器
 * 
 * 功能：
 * 1. 低内存自动降级 - 监听系统内存状态，自动降低玻璃效果质量
 * 2. 低电量/过热降帧 - 根据电池状态动态调整光照刷新率
 * 3. 图标 LruCache - 限制图标缓存数量，避免内存膨胀
 * 4. VelocityTracker 复用 - 减少频繁分配/回收
 * 5. blurScratch 限制 - 限制模糊缓冲区大小
 */
object MemoryOptimizer {
    private const val TAG = "OriginMemoryOptimizer"
    
    // ================================================================
    // 1. 低内存降级
    // ================================================================
    
    /** 内存状态级别 */
    enum class MemoryLevel {
        NORMAL,      // 正常：完整效果
        LOW,         // 偏低：静态模糊
        CRITICAL     // 严重不足：纯色
    }
    
    @Volatile var currentMemoryLevel = MemoryLevel.NORMAL
        private set
    
    @Volatile private var memoryCallbackRegistered = false
    private val memoryListeners = mutableListOf<(MemoryLevel) -> Unit>()
    
    // 内存阈值（字节）
    private const val MEMORY_LOW_THRESHOLD = 150 * 1024 * 1024L      // 150MB
    private const val MEMORY_CRITICAL_THRESHOLD = 80 * 1024 * 1024L  // 80MB
    private const val MEMORY_RECOVERY_THRESHOLD = 250 * 1024 * 1024L // 250MB
    
    /**
     * 初始化内存监控（在应用启动时调用）
     */
    fun initMemoryMonitor(context: Context) {
        if (memoryCallbackRegistered) return
        
        runCatching {
            val appContext = context.applicationContext ?: context
            appContext.registerComponentCallbacks(object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    handleTrimMemory(appContext, level)
                }
                
                override fun onConfigurationChanged(newConfig: Configuration) {}
                
                override fun onLowMemory() {
                    updateMemoryLevel(MemoryLevel.CRITICAL)
                    trimAllCaches()
                }
            })
            memoryCallbackRegistered = true
            log("Memory monitor initialized")
        }.onFailure {
            log("Failed to init memory monitor: $it")
        }
    }
    
    private fun handleTrimMemory(context: Context, level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                updateMemoryLevel(MemoryLevel.CRITICAL)
                trimAllCaches()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                updateMemoryLevel(MemoryLevel.LOW)
                trimIconCache()
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> {
                // 中等压力，检查实际内存
                checkMemoryAndUpdate(context)
            }
            level <= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                // 应用回到前台或内存充足
                checkMemoryAndUpdate(context)
            }
        }
    }
    
    /**
     * 主动检查内存状态并更新级别
     */
    fun checkMemoryAndUpdate(context: Context) {
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            
            val newLevel = when {
                memInfo.availMem < MEMORY_CRITICAL_THRESHOLD -> MemoryLevel.CRITICAL
                memInfo.availMem < MEMORY_LOW_THRESHOLD -> MemoryLevel.LOW
                memInfo.availMem > MEMORY_RECOVERY_THRESHOLD && currentMemoryLevel != MemoryLevel.NORMAL -> MemoryLevel.NORMAL
                else -> currentMemoryLevel
            }
            
            if (newLevel != currentMemoryLevel) {
                updateMemoryLevel(newLevel)
            }
        }
    }
    
    private fun updateMemoryLevel(level: MemoryLevel) {
        if (currentMemoryLevel == level) return
        
        val oldLevel = currentMemoryLevel
        currentMemoryLevel = level
        log("Memory level: $oldLevel -> $level")
        
        // 通知 PerformanceSwitches 进行玻璃降级
        when (level) {
            MemoryLevel.CRITICAL -> {
                PerformanceSwitches.downgradeForMemory(PerformanceSwitches.GlassTier.SOLID_COLOR)
            }
            MemoryLevel.LOW -> {
                PerformanceSwitches.downgradeForMemory(PerformanceSwitches.GlassTier.STATIC_BLUR)
            }
            MemoryLevel.NORMAL -> {
                PerformanceSwitches.restoreFromMemoryDowngrade()
            }
        }
        
        // 通知监听器
        synchronized(memoryListeners) {
            memoryListeners.toList().forEach { runCatching { it(level) } }
        }
    }
    
    fun addMemoryListener(listener: (MemoryLevel) -> Unit) {
        synchronized(memoryListeners) { memoryListeners += listener }
    }
    
    // ================================================================
    // 2. 低电量/过热降帧
    // ================================================================
    
    @Volatile var isLowBattery = false
        private set
    @Volatile var isThermalThrottling = false
        private set
    @Volatile private var batteryMonitorRegistered = false
    
    private const val LOW_BATTERY_THRESHOLD = 20 // 20%
    private const val BATTERY_TEMP_THROTTLE = 42f // 42°C
    
    /**
     * 初始化电池监控
     */
    fun initBatteryMonitor(context: Context) {
        if (batteryMonitorRegistered) return
        
        runCatching {
            val appContext = context.applicationContext ?: context
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            appContext.registerReceiver(null, filter)?.let { intent ->
                updateBatteryState(intent)
            }
            batteryMonitorRegistered = true
        }
    }
    
    fun updateBatteryState(intent: Intent) {
        runCatching {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val percent = if (scale > 0) (level * 100 / scale) else 100
            isLowBattery = percent <= LOW_BATTERY_THRESHOLD
            
            // 电池温度（单位：0.1°C）
            val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
            val wasThermal = isThermalThrottling
            isThermalThrottling = temp >= BATTERY_TEMP_THROTTLE
            
            // 同时更新 PerformanceSwitches 的温度状态
            if (isThermalThrottling != wasThermal) {
                val thermalState = if (isThermalThrottling) 3 else 0
                PerformanceSwitches.updateThermalState(thermalState, temp)
            }
        }
    }
    
    /**
     * 获取当前光照刷新间隔（毫秒）
     * 根据电池/温度状态动态调整
     */
    fun getLightRedrawGapMs(baseGap: Long): Long {
        return when {
            currentMemoryLevel == MemoryLevel.CRITICAL -> 1000L  // 1fps
            isThermalThrottling -> 500L   // 2fps
            isLowBattery -> 333L          // 3fps
            currentMemoryLevel == MemoryLevel.LOW -> 250L  // 4fps
            else -> baseGap               // 默认 ~6fps
        }
    }
    
    /**
     * 获取当前光照重绘阈值（度）
     */
    fun getLightRedrawStep(baseStep: Float): Float {
        return when {
            currentMemoryLevel == MemoryLevel.CRITICAL -> baseStep * 3f
            isThermalThrottling -> baseStep * 2f
            isLowBattery -> baseStep * 1.5f
            else -> baseStep
        }
    }
    
    // ================================================================
    // 3. 图标 LruCache
    // ================================================================
    
    private const val ICON_CACHE_MAX_SIZE = 50
    
    /** 通用图标缓存（Drawable）*/
    val iconCache = object : LruCache<String, Drawable>(ICON_CACHE_MAX_SIZE) {
        override fun sizeOf(key: String, value: Drawable): Int = 1
    }
    
    /** 通用 Bitmap 图标缓存 */
    val bitmapIconCache = object : LruCache<String, Bitmap>(ICON_CACHE_MAX_SIZE) {
        override fun sizeOf(key: String, value: Bitmap): Int {
            return value.byteCount / 1024 // KB
        }
        
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            // 被驱逐的 Bitmap 不主动 recycle，因为可能被其他地方引用
            // 由 GC 处理
        }
    }
    
    fun trimIconCache() {
        iconCache.evictAll()
        bitmapIconCache.evictAll()
        log("Icon cache trimmed")
    }
    
    // ================================================================
    // 4. VelocityTracker 复用池
    // ================================================================
    
    private val velocityTrackerPool = mutableListOf<VelocityTracker>()
    private val velocityTrackerLock = Any()
    private const val VELOCITY_TRACKER_POOL_SIZE = 4
    
    /**
     * 获取 VelocityTracker（优先从池中获取）
     */
    fun obtainVelocityTracker(): VelocityTracker {
        synchronized(velocityTrackerLock) {
            if (velocityTrackerPool.isNotEmpty()) {
                val tracker = velocityTrackerPool.removeAt(velocityTrackerPool.size - 1)
                tracker.clear()
                return tracker
            }
        }
        return VelocityTracker.obtain()
    }
    
    /**
     * 回收 VelocityTracker 到池中
     */
    fun recycleVelocityTracker(tracker: VelocityTracker?) {
        tracker ?: return
        synchronized(velocityTrackerLock) {
            if (velocityTrackerPool.size < VELOCITY_TRACKER_POOL_SIZE) {
                tracker.clear()
                velocityTrackerPool.add(tracker)
            } else {
                tracker.recycle()
            }
        }
    }
    
    // ================================================================
    // 5. BlurScratch 限制
    // ================================================================
    
    /** 模糊缓冲区最大像素数（约 8MB for ARGB_8888） */
    const val MAX_BLUR_SCRATCH_PIXELS = 1920 * 1080
    
    /** 是否应该降采样（当图像尺寸超过限制时） */
    fun shouldDownsampleForBlur(width: Int, height: Int): Boolean {
        return width * height > MAX_BLUR_SCRATCH_PIXELS
    }
    
    /** 计算降采样比例 */
    fun getBlurDownsampleScale(width: Int, height: Int): Float {
        val pixels = width * height
        if (pixels <= MAX_BLUR_SCRATCH_PIXELS) return 1f
        return kotlin.math.sqrt(MAX_BLUR_SCRATCH_PIXELS.toFloat() / pixels)
    }
    
    // ================================================================
    // 工具方法
    // ================================================================
    
    private fun trimAllCaches() {
        trimIconCache()
        // 通知 ScreenBackdropSource 清理
        ScreenBackdropSource.invalidate()
        log("All caches trimmed due to low memory")
    }
    
    private fun log(msg: String) {
        runCatching { XposedBridge.log("$TAG: $msg") }
    }
}
