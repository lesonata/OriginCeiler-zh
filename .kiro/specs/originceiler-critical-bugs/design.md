# OriginCeiler 关键 Bug 修复设计

## Overview

本文档为 OriginCeiler-zh 项目的五个关键 bug 提供详细的修复方案设计。这些 bug 主要涉及设置同步机制、缓存策略、hook 隔离和布局计算等核心问题。修复方案遵循最小修改原则，确保可回滚性，并保留所有现有功能（包括玻璃效果）。

设计目标：
1. 修改范围最小化，便于回滚
2. 保留 Liquid Glass 和 Kyant Glass 等所有现有功能
3. 通过缓存机制优化减少重复查询
4. 通过 hook 隔离防止单功能故障影响全局
5. 修复图标间距计算问题

## Glossary

- **Bug_Condition (C)**: 触发 bug 的条件，如用户修改设置后 hook 读取到旧值
- **Property (P)**: 期望行为，如设置修改后 hook 应读取到新值
- **Preservation**: 修复不应影响的现有行为，如玻璃效果、原生功能
- **Settings.Global**: Android 系统级设置存储，跨进程共享
- **ContentObserver**: Android 机制，用于监听设置变化
- **Hook**: Xposed 框架注入目标进程的代码，用于修改目标行为
- **热路径**: 高频调用的代码路径，如每帧渲染、每次布局

## Bug Details

### Bug 1: 功能不生效 & 设置丢失

**Bug Condition**: 用户在模块应用修改设置后，目标进程（SystemUI/Launcher）中的 hook 读取到旧值或默认值。

**Formal Specification:**
```
FUNCTION isBugCondition(input)
  INPUT: input of type SettingChangeEvent
  OUTPUT: boolean
  
  RETURN input.settingWriteSucceeded == true
         AND input.targetProcessRunning == true
         AND hook.readValue(input.settingKey) != input.newValue
END FUNCTION
```

**根本原因分析**:
1. `MaterialOriginOsHook.flags()` 使用 1 秒缓存 (`cachedFlagsAt`)，但缓存刷新依赖 `SystemClock.uptimeMillis()` 比较
2. `StatusBarIconScaleHook` 通过 `ContentObserver` 监听设置变化，但 `refreshCustomised()` 每次都执行 9 次 `Settings.Global.getInt()` 调用
3. `LauncherIconPack.bitmap()` 和 `applyEffects()` 在每次调用时都读取 4 个设置值，无缓存

**Examples**:
- 用户开启 Material You 状态栏图标，设置保存成功，但状态栏图标未改变（需等待 1 秒缓存过期或重启 SystemUI）
- 用户修改电池图标缩放比例，设置保存成功，但电池图标尺寸未改变（ContentObserver 触发但未正确应用）

### Bug 2: 桌面窗口风格无法切换

**Bug Condition**: 用户在模块设置中切换桌面图标包/风格，设置保存成功，但桌面图标外观不变。

**Formal Specification:**
```
FUNCTION isBugCondition(input)
  INPUT: input of type IconStyleChangeEvent
  OUTPUT: boolean
  
  RETURN input.styleSettingWriteSucceeded == true
         AND input.launcherProcessRestarted == true
         AND launcher.iconAppearance == input.oldStyle
END FUNCTION
```

**根本原因分析**:
1. `LauncherIconSettingsHook.scheduleRefresh()` 使用 `handler.postDelayed()` 延迟 500ms 重启桌面
2. `restartLauncher()` 调用 `File("/data/bbkcore/theme/icons").deleteRecursively()` 清理图标缓存
3. 但 `icon_in_db_dirty` 标记可能被 Launcher 忽略，或图标缓存存在于内存中未被清理
4. `AlarmManager.setWindow()` 重启机制在某些情况下可能失败

**Examples**:
- 用户选择 AOSP 主题图标，桌面重启后仍显示 vivo 原生图标
- 用户切换 ColorOS 图标风格，重启后部分图标未更新

### Bug 3: Material You 音量面板导致其他模块失效

**Bug Condition**: 开启 Material You 音量面板功能后，其他依赖资源 hook 的模块功能失效。

**Formal Specification:**
```
FUNCTION isBugCondition(input)
  INPUT: input of type ResourceHookEvent
  OUTPUT: boolean
  
  RETURN input.volumePanelEnabled == true
         AND input.targetResourceId NOT IN volumePanel.targetResources
         AND hook.modifiedResource(input.targetResourceId)
END FUNCTION
```

**根本原因分析**:
1. `MaterialOriginOsHook.hookDimension()` hook 了 `Resources.getDimension*` 所有调用
2. `targetDp()` 检查资源名时，`volumeEnabled()` 返回 true 时会修改 `volume_dialog_*` 资源
3. 同时 `statusBarEnabled()` 返回 true 时会修改状态栏资源
4. 但这两个条件检查存在竞态：当 `cachedFlags` 过期时多线程同时调用 `flags()` 可能导致状态不一致

**Examples**:
- 开启 Material You 音量面板后，状态栏图标尺寸异常
- 音量面板功能开启后，通知中心布局错乱

### Bug 4: 状态栏图标重叠

**Bug Condition**: 应用自定义缩放后，状态栏图标之间重叠。

**Formal Specification:**
```
FUNCTION isBugCondition(input)
  INPUT: input of type IconScaleEvent
  OUTPUT: boolean
  
  RETURN input.scaleValue != 1.0
         AND icon[i].visualRight > icon[i+1].visualLeft
END FUNCTION
```

**根本原因分析**:
1. `fixIconSpacing()` 计算逻辑存在问题：
   - 只处理 `scale < 1f` 的情况，忽略了 `scale > 1f`
   - `extraSpace * 0.5f` 补偿因子过小，无法完全补偿缩放带来的间距变化
   - 未考虑图标原始宽度差异（WiFi 图标、信号图标、电池图标宽度不同）
2. `MaterialOriginOsHook.fitToSlot()` 使用 `InsetDrawable` 时计算正确，但只考虑了替换图比原图大的情况

**Examples**:
- 将系统图标缩放设置为 90%，WiFi 图标与信号图标重叠
- 将电池图标缩放设置为 110%，电池图标溢出到时钟区域

### Bug 5: 发热严重

**Bug Condition**: 模块活跃时 CPU 占用高，设备发热严重。

**Formal Specification:**
```
FUNCTION isBugCondition(input)
  INPUT: input of type PerformanceEvent
  OUTPUT: boolean
  
  RETURN input.moduleActive == true
         AND (input.settingsQueryCount > threshold
              OR input.reflectionCallCount > threshold
              OR input.layoutLoopDetected == true)
END FUNCTION
```

**根本原因分析**:
1. `MaterialOriginOsHook`: 热路径上每次都调用 `flags()`，虽有 1 秒缓存但仍有开销
2. `StatusBarIconScaleHook`: 每次状态变化读取 9 个设置值，`get*Scale/X()` 方法无缓存
3. `LauncherIconPack.applyEffects()`: 每次 `bitmap()` 调用读取 4 个设置值
4. `CircleToSearchHook`: `currentApplication()` 通过反射获取 Application，虽已缓存但调用链仍有开销

**Examples**:
- 充电时模块导致 SystemUI 进程 CPU 占用持续 15%+
- 状态栏频繁更新（每秒显示时间）导致设备发热

## Expected Behavior

### Preservation Requirements

**Unchanged Behaviors:**
- 玻璃效果（Liquid Glass、Kyant Glass）必须正常渲染
- SafeMode (`persist.originceiler.safe_mode=1`) 必须完全跳过所有 hook
- 默认设置值（100% 缩放、功能关闭）时不应有任何可见影响
- 现有正常工作的功能（圆形搜索、Pixel 主屏布局、iOS 通知中心）继续正常工作
- Material You 音量面板关闭时显示 OriginOS 原生样式
- 桌面图标包设置为"系统图标"时显示 vivo/iQOO 原生图标

**Scope:**
所有不涉及被修复 bug 的输入路径应完全不受影响。这包括：
- 用户未修改任何设置时的默认行为
- SafeMode 下的系统行为
- 玻璃效果相关的渲染路径
- 未开启相关功能时的系统行为

## Hypothesized Root Cause

基于代码分析，主要问题的根本原因是：

1. **缓存机制不完善**: `MaterialOriginOsHook.flags()` 和 `StatusBarIconScaleHook` 的缓存策略需要优化
2. **ContentObserver 未充分使用**: 多数设置读取仍是按需查询而非监听推送
3. **Hook 隔离不足**: 资源 hook 影响范围过广，不同功能之间存在干扰
4. **间距计算算法错误**: `fixIconSpacing()` 的补偿因子计算不正确
5. **图标缓存清理不彻底**: Launcher 重启时图标缓存未完全清理

## Correctness Properties

Property 1: Bug Condition - 设置同步延迟

_For any_ 设置修改操作，当用户在模块应用内修改设置且保存成功时，目标进程中的 hook 应在 100ms 内（通过 ContentObserver 推送）或下次缓存刷新时读取到新值。

**Validates: Requirements 2.1, 2.2, 2.3**

Property 2: Bug Condition - 桌面图标风格切换

_For any_ 桌面图标风格切换操作，当用户选择新风格并触发桌面重启时，重启后的桌面应显示新选择的图标风格，包括正确清理图标缓存和设置 `icon_in_db_dirty` 标记。

**Validates: Requirements 2.7, 2.8, 2.9**

Property 3: Bug Condition - Hook 资源隔离

_For any_ 资源 hook 操作，当特定功能（如 Material You 音量面板）开启时，该功能的资源修改仅影响目标资源，不应波及其他模块依赖的资源。

**Validates: Requirements 2.11, 2.12, 2.13**

Property 4: Bug Condition - 状态栏图标间距

_For any_ 状态栏图标缩放操作，当应用非 1.0 缩放值时，图标间距应根据缩放比例正确计算，确保视觉上保持等距且不重叠。

**Validates: Requirements 2.14, 2.15, 2.16, 2.17**

Property 5: Bug Condition - 性能优化

_For any_ 热路径调用，hook 方法应使用带有效期的缓存机制，避免每次调用都执行跨进程 Settings 查询或反射调用，CPU 开销应降低 80% 以上。

**Validates: Requirements 2.18, 2.19, 2.20, 2.21, 2.22**

Property 6: Preservation - 现有功能不受影响

_For any_ 修复操作，玻璃效果、SafeMode、默认行为和其他已正常工作的功能应保持完全不变。

**Validates: Requirements 3.1, 3.2, 3.3, 3.4, 3.5, 3.6, 3.7, 3.8, 3.9, 3.10**

## Fix Implementation

### Changes Required

#### Fix 1: 统一缓存管理器（新增组件）

**File**: `app/src/main/java/dev/unvoid/originceiler/SettingsCache.kt` (新建)

**Purpose**: 提供统一的设置缓存机制，通过 ContentObserver 监听变化，减少跨进程查询。

**Implementation**:
```kotlin
package dev.unvoid.originceiler

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 统一的设置缓存管理器，通过 ContentObserver 监听设置变化，
 * 仅在设置变化时刷新缓存，而非每次访问都跨进程查询。
 */
object SettingsCache {
    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val observerInstalled = AtomicBoolean(false)
    private val observedKeys = ConcurrentHashMap.newKeySet<String>()
    private val listeners = ConcurrentHashMap<String, MutableList<() -> Unit>>()
    private val mainHandler = Handler(Looper.getMainLooper())
    
    @Volatile
    private var contextRef: Context? = null
    
    data class CacheEntry(
        val intValue: Int,
        val stringValue: String?,
        val timestamp: Long = System.currentTimeMillis()
    )
    
    /**
     * 初始化缓存管理器，安装 ContentObserver。
     * 应在 hook 安装时调用一次。
     */
    fun init(context: Context) {
        if (!observerInstalled.compareAndSet(false, true)) return
        contextRef = context.applicationContext
    }
    
    /**
     * 获取 Int 类型设置值，优先从缓存读取。
     * 如果缓存不存在，从 Settings.Global 读取并缓存。
     */
    fun getInt(context: Context, key: String, default: Int): Int {
        ensureObserver(context, key)
        val entry = cache[key]
        if (entry != null) return entry.intValue
        val value = runCatching {
            Settings.Global.getInt(context.contentResolver, key, default)
        }.getOrDefault(default)
        cache[key] = CacheEntry(value, null)
        return value
    }
    
    /**
     * 获取 String 类型设置值，优先从缓存读取。
     */
    fun getString(context: Context, key: String, default: String?): String? {
        ensureObserver(context, key)
        val entry = cache[key]
        if (entry != null) return entry.stringValue ?: default
        val value = runCatching {
            Settings.Global.getString(context.contentResolver, key)
        }.getOrNull() ?: default
        cache[key] = CacheEntry(0, value)
        return value
    }
    
    /**
     * 注册设置变化监听器，当设置变化时回调。
     */
    fun addListener(key: String, listener: () -> Unit) {
        listeners.getOrPut(key) { mutableListOf() }.add(listener)
    }
    
    /**
     * 强制刷新指定 key 的缓存。
     */
    fun invalidate(key: String) {
        cache.remove(key)
    }
    
    /**
     * 清空所有缓存。
     */
    fun clear() {
        cache.clear()
    }
    
    private fun ensureObserver(context: Context, key: String) {
        if (observedKeys.contains(key)) return
        observedKeys.add(key)
        
        val resolver = (contextRef ?: context.applicationContext).contentResolver
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                cache.remove(key)
                listeners[key]?.forEach { it() }
            }
        }
        resolver.registerContentObserver(
            Settings.Global.getUriFor(key),
            false,
            observer
        )
    }
}
```

#### Fix 2: MaterialOriginOsHook 缓存优化

**File**: `app/src/main/java/dev/unvoid/originceiler/MaterialOriginOsHook.kt`

**Changes**:

1. **替换 `flags()` 方法使用 SettingsCache**:
```kotlin
// 修改前
private fun flags(): Int {
    val now = android.os.SystemClock.uptimeMillis()
    if (cachedFlagsAt != 0L && now - cachedFlagsAt < 1000L) return cachedFlags
    // ... 每次过期都读取 3 个设置
}

// 修改后
private fun flags(): Int {
    val application = application() ?: return cachedFlags
    val context = application.applicationContext
    
    // 首次调用时初始化缓存并注册监听
    if (!flagsObserverInstalled.compareAndSet(false, true)) {
        SettingsCache.init(context)
        SettingsCache.addListener(SETTING_ENABLED) { cachedFlags = -1 }
        SettingsCache.addListener(SETTING_STATUS_BAR) { cachedFlags = -1 }
        SettingsCache.addListener(SETTING_VOLUME) { cachedFlags = -1 }
    }
    
    // 缓存有效时直接返回
    if (cachedFlags >= 0) return cachedFlags
    
    // 从统一缓存读取，不再直接调用 Settings.Global
    var value = 0
    if (SettingsCache.getInt(context, SETTING_ENABLED, 0) == 1) value = value or FLAG_ENABLED
    if (SettingsCache.getInt(context, SETTING_STATUS_BAR, 0) == 1) value = value or FLAG_STATUS_BAR
    if (SettingsCache.getInt(context, SETTING_VOLUME, 0) == 1) value = value or FLAG_VOLUME
    
    cachedFlags = value
    return value
}

// 新增字段
private val flagsObserverInstalled = AtomicBoolean(false)
// 修改 cachedFlags 初始值为 -1 表示未初始化
@Volatile private var cachedFlags = -1
```

2. **添加资源 hook 隔离机制**:
```kotlin
// 在 hookDimension() 中添加隔离检查
private fun hookDimension(methodName: String, result: (Float) -> Any) {
    XposedBridge.hookAllMethods(Resources::class.java, methodName, object : XC_MethodHook(Int.MAX_VALUE) {
        override fun afterHookedMethod(param: MethodHookParam) {
            val resources = param.thisObject as? Resources ?: return
            val id = param.args.firstOrNull() as? Int ?: return
            
            // 新增：获取目标 dp 时传入 caller 信息用于隔离
            val targetDp = targetDpIsolated(resources, id) ?: return
            param.result = result(targetDp * resources.displayMetrics.density)
        }
    })
}

// 新增：带隔离的资源尺寸查询
private fun targetDpIsolated(resources: Resources, id: Int): Float? {
    val entryName = systemUiEntryName(resources, id) ?: return null
    
    // 通知相关资源：仅当 enabled() 为 true 时修改
    if (entryName in notificationResources) {
        return if (enabled()) notificationDp(entryName) else null
    }
    
    // 音量面板资源：仅当 volumeEnabled() 为 true 时修改，且不影响其他资源
    if (entryName.startsWith("volume_")) {
        return if (volumeEnabled()) volumeDp(resources, entryName) else null
    }
    
    // 状态栏资源：仅当 statusBarEnabled() 为 true 时修改
    if (entryName in statusBarResources) {
        return if (statusBarEnabled()) statusBarDp(entryName) else null
    }
    
    return null
}

private val notificationResources = setOf("notification_side_paddings", "notification_corner_radius")
private val statusBarResources = setOf(
    "status_bar_icon_drawing_size", "status_bar_icon_drawing_size_dark",
    "status_bar_wifi_signal_size", "status_bar_mobile_signal_size",
    // ... 其他状态栏资源
)
```

#### Fix 3: StatusBarIconScaleHook 缓存优化和间距修复

**File**: `app/src/main/java/dev/unvoid/originceiler/StatusBarIconScaleHook.kt`

**Changes**:

1. **优化设置读取，使用批量缓存**:
```kotlin
// 新增：缓存的设置值结构
private data class ScaleSettings(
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

@Volatile
private var cachedSettings = ScaleSettings()
@Volatile
private var settingsValid = false

// 修改 ensureObserver() 在设置变化时刷新所有缓存
private fun ensureObserver(context: Context) {
    if (!observerInstalled.compareAndSet(false, true)) return
    val resolver = context.applicationContext.contentResolver
    val observer = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            settingsValid = false // 标记缓存失效
            refreshSettings(context)
            refreshCustomised(context)
            applyAllTracked(context)
        }
    }
    // 注册所有设置的 observer
    ALL_SETTINGS.forEach { key ->
        resolver.registerContentObserver(Settings.Global.getUriFor(key), false, observer)
    }
    // 立即读取一次
    refreshSettings(context)
}

// 新增：批量刷新所有设置到缓存
private fun refreshSettings(context: Context) {
    val cr = context.applicationContext.contentResolver
    cachedSettings = ScaleSettings(
        batteryScale = Settings.Global.getInt(cr, SETTING_BATTERY_SCALE, 100).toFloat().coerceIn(50f, 150f) / 100f,
        batteryX = Settings.Global.getInt(cr, SETTING_BATTERY_X, 0).toFloat().coerceIn(-150f, 150f),
        batteryTextScale = Settings.Global.getInt(cr, SETTING_BATTERY_TEXT_SCALE, 100).toFloat().coerceIn(50f, 150f) / 100f,
        batteryTextWeight = Settings.Global.getInt(cr, SETTING_BATTERY_TEXT_WEIGHT, 700).coerceIn(100, 900),
        wifiScale = Settings.Global.getInt(cr, SETTING_WIFI_SCALE, 100).toFloat().coerceIn(50f, 150f) / 100f,
        wifiX = Settings.Global.getInt(cr, SETTING_WIFI_X, 0).toFloat().coerceIn(-150f, 150f),
        clockScale = Settings.Global.getInt(cr, SETTING_CLOCK_SCALE, 100).toFloat().coerceIn(50f, 150f) / 100f,
        clockX = Settings.Global.getInt(cr, SETTING_CLOCK_X, 0).toFloat().coerceIn(-150f, 150f),
        systemIconsScale = Settings.Global.getInt(cr, SETTING_SYSTEM_ICONS_SCALE, 100).toFloat().coerceIn(50f, 150f) / 100f
    )
    settingsValid = true
}

// 修改所有 get*Scale/X() 方法使用缓存
private fun getBatteryScale(context: Context): Float {
    if (!settingsValid) refreshSettings(context)
    return cachedSettings.batteryScale
}
// ... 其他类似方法

private val ALL_SETTINGS = listOf(
    SETTING_BATTERY_SCALE, SETTING_BATTERY_X, SETTING_BATTERY_TEXT_SCALE, SETTING_BATTERY_TEXT_WEIGHT,
    SETTING_WIFI_SCALE, SETTING_WIFI_X, SETTING_CLOCK_SCALE, SETTING_CLOCK_X, SETTING_SYSTEM_ICONS_SCALE
)
```

2. **修复图标间距计算算法**:
```kotlin
/**
 * 修复后的图标间距算法：
 * 1. 计算每个图标缩放后的实际宽度
 * 2. 计算原始布局期望的间距
 * 3. 根据缩放比例调整 translationX 以保持视觉等距
 */
private fun fixIconSpacing(container: ViewGroup, wifiScale: Float, iconsScale: Float) {
    val count = container.childCount
    if (count <= 1) return
    
    // 收集所有可见图标及其布局信息
    val visibleIcons = mutableListOf<IconInfo>()
    for (i in 0 until count) {
        val child = container.getChildAt(i) ?: continue
        if (child.visibility == View.GONE || child.width <= 0) continue
        val isWifi = isWifiView(child)
        val scale = if (isWifi) wifiScale else iconsScale
        visibleIcons.add(IconInfo(child, child.left, child.width, scale))
    }
    
    if (visibleIcons.size <= 1) return
    
    // 计算缩放补偿
    var accumulatedOffset = 0f
    for (i in 1 until visibleIcons.size) {
        val prev = visibleIcons[i - 1]
        val curr = visibleIcons[i]
        
        // 原始间距（布局系统计算的）
        val originalGap = curr.originalLeft - (prev.originalLeft + prev.originalWidth)
        
        // 缩放后前一个图标的视觉右边界
        val prevVisualWidth = prev.originalWidth * prev.scale
        val prevWidthDelta = prev.originalWidth - prevVisualWidth
        
        // 当前图标的视觉宽度
        val currVisualWidth = curr.originalWidth * curr.scale
        val currWidthDelta = curr.originalWidth - currVisualWidth
        
        // 补偿值：前一个图标缩小导致的空白 + 当前图标需要居中的偏移
        // 目标：保持图标之间的视觉间距与原始间距比例一致
        val compensationForPrev = prevWidthDelta / 2f
        val compensationForCurr = currWidthDelta / 2f
        
        // 总偏移量：累积前面所有图标的缩放影响
        accumulatedOffset += compensationForPrev - compensationForCurr
        
        // 应用偏移
        val baseTranslationX = curr.view.translationX
        val targetTranslationX = -accumulatedOffset
        
        if (baseTranslationX != targetTranslationX) {
            curr.view.translationX = targetTranslationX
            
            // 同步更新 ViewState
            val state = getViewState(container, curr.view)
            if (state != null) {
                setFloatField(state, "translationX", targetTranslationX)
            }
        }
    }
}

private data class IconInfo(
    val view: View,
    val originalLeft: Int,
    val originalWidth: Int,
    val scale: Float
)
```

#### Fix 4: LauncherIconSettingsHook 图标缓存清理优化

**File**: `app/src/main/java/dev/unvoid/originceiler/LauncherIconSettingsHook.kt`

**Changes**:

1. **增强图标缓存清理机制**:
```kotlin
private fun restartLauncher(context: Context, clearThemeIcons: Boolean) {
    val resolver = context.contentResolver
    
    // 同步 vivo 主题图标标记
    val themed = if (Settings.Global.getInt(resolver, SETTING_THEMED, 0) == 1) 1 else 0
    runCatching {
        Settings.System.putInt(resolver, "themed_icon_enabled", themed)
        Settings.Secure.putInt(resolver, "themed_icon_enabled", themed)
        Settings.System.putInt(resolver, "key_icon_color_follow_system", themed)
        Settings.System.putString(resolver, "key_system_color_change", (System.currentTimeMillis() / 1000).toString())
    }.onFailure { XposedBridge.log("OriginRootToolbox: icon settings flag sync failed: $it") }
    
    // 增强的图标缓存清理
    if (clearThemeIcons) {
        runCatching {
            // 清理主题图标目录
            File("/data/bbkcore/theme/icons").deleteRecursively()
            // 清理 Launcher 图标缓存目录
            context.cacheDir?.let { cacheDir ->
                File(cacheDir, "icon_cache").deleteRecursively()
                File(cacheDir, "app_icons").deleteRecursively()
            }
            // 触发 icon DB 重建
            context.contentResolver.notifyChange(
                android.net.Uri.parse("content://com.bbk.launcher2.settings/favorites"),
                null
            )
        }.onFailure { XposedBridge.log("OriginRootToolbox: icon cache clear failed: $it") }
    }
    
    // 标记 icon DB 需要重建
    val prefs = context.getSharedPreferences(LAUNCHER_PREFS, Context.MODE_PRIVATE)
    prefs.edit()
        .putBoolean("icon_in_db_dirty", true)
        .putLong("icon_cache_clear_time", System.currentTimeMillis()) // 新增：强制时间戳变化
        .commit() // 使用 commit() 确保同步写入
    
    // 重启桌面
    scheduleRestart(context)
}

// 新增：更可靠的重启机制
private fun scheduleRestart(context: Context) {
    val options = if (Build.VERSION.SDK_INT >= 34) {
        ActivityOptions.makeBasic()
            .setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            .toBundle()
    } else null
    
    val reopen = PendingIntent.getActivity(
        context,
        System.currentTimeMillis().toInt(), // 使用时间戳确保每次都是新的 PendingIntent
        Intent().setClassName(LAUNCHER, ACTIVITY_CLASS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
        options
    )
    
    // 尝试使用 AlarmManager
    val alarmSet = runCatching {
        context.getSystemService(AlarmManager::class.java)
            ?.setWindow(AlarmManager.RTC, System.currentTimeMillis() + 400, 300, reopen) != null
    }.getOrDefault(false)
    
    if (!alarmSet) {
        // 回退：直接使用 Handler 延迟执行
        XposedBridge.log("OriginRootToolbox: alarm failed, using handler fallback")
        handler.postDelayed({
            runCatching { reopen.send() }
        }, 500)
        return
    }
    
    // 确认 alarm 设置成功后再终止进程
    handler.postDelayed({
        Process.killProcess(Process.myPid())
    }, 100)
}
```

#### Fix 5: LauncherIconPack 效果设置缓存

**File**: `app/src/main/java/dev/unvoid/originceiler/LauncherIconPack.kt`

**Changes**:

```kotlin
// 新增：效果设置缓存
private data class EffectSettings(
    val scale: Float = 1f,
    val mono: Boolean = false,
    val invert: Boolean = false,
    val tint: Int = 0
)

@Volatile
private var cachedEffects = EffectSettings()
@Volatile
private var effectsCacheValid = false
private val effectsObserverInstalled = AtomicBoolean(false)

// 修改 applyEffects() 使用缓存
private fun applyEffects(icon: Bitmap): Bitmap {
    // 确保 observer 已安装
    if (!effectsObserverInstalled.compareAndSet(false, true)) {
        installEffectsObserver()
    }
    
    // 刷新缓存（如果失效）
    if (!effectsCacheValid) {
        refreshEffectsCache()
    }
    
    val (scale, mono, invert, tint) = cachedEffects
    
    if (scale == 1f && !mono && !invert && tint == 0) return icon
    
    // ... 原有的效果应用逻辑保持不变
}

private fun installEffectsObserver() {
    val resolver = context.contentResolver
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            effectsCacheValid = false
        }
    }
    listOf(SETTING_SCALE, SETTING_MONOCHROME, SETTING_INVERT, SETTING_TINT).forEach { key ->
        resolver.registerContentObserver(Settings.Global.getUriFor(key), false, observer)
    }
}

private fun refreshEffectsCache() {
    val resolver = context.contentResolver
    cachedEffects = EffectSettings(
        scale = Settings.Global.getInt(resolver, SETTING_SCALE, 100).coerceIn(SCALE_MIN, SCALE_MAX) / 100f,
        mono = Settings.Global.getInt(resolver, SETTING_MONOCHROME, 0) == 1,
        invert = Settings.Global.getInt(resolver, SETTING_INVERT, 0) == 1,
        tint = Settings.Global.getInt(resolver, SETTING_TINT, 0)
    )
    effectsCacheValid = true
}
```

## Testing Strategy

### Validation Approach

测试策略采用两阶段方法：
1. **探索性测试**: 在未修复代码上验证 bug 存在
2. **修复验证**: 确认修复后 bug 不再出现且不引入回归

### Exploratory Bug Condition Checking

**Goal**: 在实现修复前确认 bug 存在并理解根本原因。

**Test Cases**:
1. **设置同步延迟测试**: 修改设置后立即检查 hook 读取的值（预期失败：读取到旧值）
2. **图标风格切换测试**: 切换图标包后检查桌面显示（预期失败：显示旧图标）
3. **资源 hook 隔离测试**: 开启音量面板后检查状态栏资源（预期失败：资源被错误修改）
4. **图标间距测试**: 设置 90% 缩放后检查图标位置（预期失败：图标重叠）
5. **性能测试**: 监控热路径上的 Settings 查询次数（预期失败：每次调用都查询）

**Expected Counterexamples**:
- 设置修改后 1 秒内 hook 读取到旧值
- 桌面重启后仍显示旧图标
- 音量面板开启后状态栏图标尺寸异常
- 90% 缩放时图标 i 的右边界 > 图标 i+1 的左边界

### Fix Checking

**Goal**: 验证修复后 bug 不再出现。

**Pseudocode:**
```
FOR ALL input WHERE isBugCondition(input) DO
  result := fixedFunction(input)
  ASSERT expectedBehavior(result)
END FOR
```

**Test Cases**:
1. 修改设置后 100ms 内 hook 应读取到新值
2. 切换图标风格后桌面应显示新图标
3. 开启音量面板不应影响状态栏资源
4. 任意缩放值下图标不应重叠
5. 热路径调用不应触发 Settings 查询（使用缓存）

### Preservation Checking

**Goal**: 验证修复不引入回归。

**Pseudocode:**
```
FOR ALL input WHERE NOT isBugCondition(input) DO
  ASSERT originalFunction(input) = fixedFunction(input)
END FOR
```

**Testing Approach**: 属性测试（Property-based testing）推荐用于保留性检查，因为：
- 自动生成大量测试用例覆盖输入域
- 捕获手动测试可能遗漏的边界情况
- 为所有非 bug 输入提供强保证

**Test Cases**:
1. **玻璃效果保留**: 验证 Liquid Glass 和 Kyant Glass 效果正常渲染
2. **SafeMode 保留**: 验证 SafeMode 下所有 hook 被跳过
3. **默认值行为**: 验证默认设置值时系统行为无变化
4. **其他功能保留**: 验证圆形搜索、Pixel 主屏布局等功能正常

### Unit Tests

- 测试 `SettingsCache` 的缓存命中和失效逻辑
- 测试 `fixIconSpacing()` 对各种缩放值的计算结果
- 测试资源 hook 隔离逻辑的边界条件
- 测试 Launcher 图标缓存清理的完整性

### Property-Based Tests

- 生成随机缩放值验证图标间距计算正确性
- 生成随机设置组合验证 hook 隔离逻辑
- 生成随机时序验证缓存一致性

### Integration Tests

- 完整的设置修改 → hook 生效流程测试
- 完整的图标风格切换 → 桌面重启 → 图标更新流程测试
- 多模块同时开启时的资源 hook 隔离测试
- 长时间运行下的性能和稳定性测试
