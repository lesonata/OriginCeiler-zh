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
 *
 * ## 设计目的
 * 解决 OriginCeiler 模块中多处热路径重复查询 Settings.Global 导致的性能问题：
 * - `MaterialOriginOsHook.flags()` 每次缓存过期都执行 3 次跨进程查询
 * - `StatusBarIconScaleHook` 每次状态变化读取 9 个设置值
 * - `LauncherIconPack.applyEffects()` 每次调用读取 4 个设置值
 *
 * ## 工作原理
 * 1. 首次访问设置时，从 Settings.Global 读取并缓存值
 * 2. 同时为该设置 key 注册 ContentObserver
 * 3. 当设置变化时，ContentObserver 触发缓存失效和监听器回调
 * 4. 下次访问时重新从 Settings.Global 读取
 *
 * ## 线程安全
 * - 使用 ConcurrentHashMap 存储缓存和监听器
 * - 使用 AtomicBoolean 确保初始化只执行一次
 * - ContentObserver 回调在主线程执行
 *
 * ## 使用示例
 * ```kotlin
 * // 在 hook 安装时初始化
 * SettingsCache.init(context)
 *
 * // 获取设置值（优先从缓存读取）
 * val enabled = SettingsCache.getInt(context, "originceiler_enabled", 0)
 *
 * // 注册变化监听器
 * SettingsCache.addListener("originceiler_enabled") {
 *     // 设置变化时的处理逻辑
 * }
 * ```
 *
 * @see Requirements 2.1, 2.2, 2.18, 2.19
 */
/**
 * 缓存条目数据结构
 * 
 * @property intValue 整数值缓存
 * @property stringValue 字符串值缓存（可为空）
 * @property timestamp 缓存创建时间戳，用于调试和监控
 */
data class CacheEntry(
    val intValue: Int,
    val stringValue: String?,
    val timestamp: Long = System.currentTimeMillis()
)

object SettingsCache {
    /**
     * 缓存存储，使用 ConcurrentHashMap 保证线程安全
     * Key: 设置项的名称（如 "originceiler_enabled"）
     * Value: 缓存条目，包含值和时间戳
     */
    private val cache = ConcurrentHashMap<String, CacheEntry>()
    
    /**
     * 初始化标志，使用 AtomicBoolean 确保 init() 只执行一次
     * 防止多次调用导致重复注册 ContentObserver
     */
    private val observerInstalled = AtomicBoolean(false)
    
    /**
     * 已注册 ContentObserver 的 key 集合
     * 使用 ConcurrentHashMap.newKeySet() 保证线程安全的去重
     * 防止同一 key 重复注册 observer
     * @see Requirements 2.2, 2.3
     */
    private val observedKeys = ConcurrentHashMap.newKeySet<String>()
    
    /**
     * 设置变化监听器映射
     * Key: 设置项名称
     * Value: 监听器列表，当设置变化时依次调用
     * @see Requirements 2.1, 2.2
     */
    private val listeners = ConcurrentHashMap<String, MutableList<() -> Unit>>()
    
    /**
     * 主线程 Handler，用于 ContentObserver 回调
     * ContentObserver.onChange() 将在主线程执行，确保 UI 安全
     */
    private val mainHandler = Handler(Looper.getMainLooper())
    
    /**
     * 应用上下文引用，用于后续注册 ContentObserver 和访问 ContentResolver
     * 使用 @Volatile 确保多线程可见性
     */
    @Volatile
    private var contextRef: Context? = null
    
    /**
     * 初始化缓存管理器。
     * 应在 hook 安装时调用一次，保存应用上下文引用以供后续使用。
     * 
     * 使用 AtomicBoolean.compareAndSet 确保：
     * - 线程安全的单次初始化
     * - 多次调用不会重复执行初始化逻辑
     * 
     * @param context 任意 Context，内部会获取 applicationContext 避免内存泄漏
     * @see Requirements 2.18
     */
    fun init(context: Context) {
        if (!observerInstalled.compareAndSet(false, true)) return
        contextRef = context.applicationContext
    }
    
    /**
     * 获取 Int 类型设置值，优先从缓存读取。
     * 如果缓存不存在，从 Settings.Global 读取并缓存。
     * 
     * 工作流程：
     * 1. 确保 key 对应的 ContentObserver 已注册
     * 2. 检查缓存是否命中
     * 3. 缓存未命中时从 Settings.Global 读取
     * 4. 将读取的值存入缓存
     * 
     * @param context 用于获取 ContentResolver 的 Context
     * @param key Settings.Global 中的设置键名
     * @param default 当设置不存在或读取失败时的默认值
     * @return 设置值，优先返回缓存值
     * @see Requirements 2.18, 2.19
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
     * 如果缓存不存在，从 Settings.Global 读取并缓存。
     * 
     * 工作流程：
     * 1. 确保 key 对应的 ContentObserver 已注册
     * 2. 检查缓存是否命中
     * 3. 缓存未命中时从 Settings.Global 读取
     * 4. 将读取的值存入缓存
     * 
     * @param context 用于获取 ContentResolver 的 Context
     * @param key Settings.Global 中的设置键名
     * @param default 当设置不存在或读取失败时的默认值
     * @return 设置值，优先返回缓存值
     * @see Requirements 2.18, 2.19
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
     * 确保指定 key 的 ContentObserver 已注册。
     * 
     * 工作原理：
     * 1. 检查 key 是否已在 observedKeys 集合中
     * 2. 如果未注册，创建新的 ContentObserver 并注册到 ContentResolver
     * 3. 当设置变化时，ContentObserver.onChange() 被调用：
     *    - 移除该 key 的缓存条目
     *    - 触发所有已注册的监听器
     * 
     * 线程安全：
     * - 使用 ConcurrentHashMap.newKeySet() 保证并发安全的集合操作
     * - 虽然 contains + add 不是原子操作，但重复注册只会导致多个 observer
     *   监听同一 key，不会造成数据一致性问题
     * - ContentObserver 回调在主线程执行
     * 
     * @param context 用于获取 ContentResolver 的 Context
     * @param key 需要监听的设置键名
     * @see Requirements 2.1, 2.2, 2.3
     */
    private fun ensureObserver(context: Context, key: String) {
        // 检查是否已注册 observer
        if (observedKeys.contains(key)) return
        observedKeys.add(key)
        
        // 获取 ContentResolver，优先使用缓存的 applicationContext
        val resolver = (contextRef ?: context.applicationContext).contentResolver
        
        // 创建 ContentObserver，当设置变化时失效缓存并通知监听器
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                // 移除该 key 的缓存，下次访问时重新从 Settings.Global 读取
                cache.remove(key)
                // 通知所有注册的监听器
                listeners[key]?.forEach { it() }
            }
        }
        
        // 注册 ContentObserver 监听 Settings.Global 中指定 key 的变化
        resolver.registerContentObserver(
            Settings.Global.getUriFor(key),
            false,  // notifyForDescendants: false 表示只监听精确匹配的 URI
            observer
        )
    }
    /**
     * 注册设置变化监听器，当设置变化时回调。
     * 
     * 当 ContentObserver 检测到指定 key 的设置变化时，
     * 会遍历并调用该 key 对应的所有监听器。
     * 
     * 线程安全：
     * - listeners 使用 ConcurrentHashMap 保证并发安全
     * - 监听器回调在主线程执行（由 ContentObserver 的 mainHandler 保证）
     * 
     * @param key 要监听的设置键名
     * @param listener 设置变化时的回调函数
     * @see Requirements 2.2
     */
    fun addListener(key: String, listener: () -> Unit) {
        listeners.getOrPut(key) { mutableListOf() }.add(listener)
    }
    
    /**
     * 强制刷新指定 key 的缓存。
     * 
     * 移除指定 key 的缓存条目，下次访问该 key 时会重新从 Settings.Global 读取。
     * 适用于需要立即刷新某个特定设置缓存的场景。
     * 
     * @param key 要失效的缓存键名
     * @see Requirements 2.18
     */
    fun invalidate(key: String) {
        cache.remove(key)
    }
    
    /**
     * 清空所有缓存。
     * 
     * 移除所有缓存条目，下次访问任何设置时都会重新从 Settings.Global 读取。
     * 适用于需要完全重置缓存状态的场景。
     * 
     * @see Requirements 2.18
     */
    fun clear() {
        cache.clear()
    }
}
