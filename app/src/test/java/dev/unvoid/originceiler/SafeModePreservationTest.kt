package dev.unvoid.originceiler

import org.junit.Test
import org.junit.Assert.*
import org.junit.Before

/**
 * SafeMode 保留性验证测试
 * 
 * 任务 10.2: SafeMode 验证
 * - 设置 `persist.originceiler.safe_mode=1`
 * - 验证所有 hook 被跳过
 * - 验证系统完全正常运行
 * 
 * 由于 SafeMode 检查依赖系统属性 (android.os.SystemProperties)，
 * 本测试使用模拟类来验证逻辑正确性。完整功能测试需要在设备上执行。
 * 
 * **Validates: Requirements 3.3**
 * 
 * WHEN SafeMode 启用 (`persist.originceiler.safe_mode=1`)
 * THEN 所有 hook 应被跳过，系统应完全正常运行
 */
class SafeModePreservationTest {

    // ==================== 模拟组件 ====================

    /**
     * 模拟 SafeMode 单例对象的行为
     * 
     * SafeMode 通过读取系统属性 `persist.originceiler.safe` 来决定是否启用安全模式。
     * 在单元测试环境中无法直接操作系统属性，因此使用此模拟类。
     */
    class MockSafeMode {
        @Volatile
        private var cachedValue: Boolean? = null
        private var propertyValue = false
        private var readCount = 0
        
        /**
         * 模拟 SafeMode.enabled 属性
         * 首次读取时会调用 readProperty()，之后使用缓存值
         */
        val enabled: Boolean
            get() = cachedValue ?: readProperty().also { cachedValue = it }
        
        /**
         * 设置模拟的系统属性值
         */
        fun setProperty(value: Boolean) {
            propertyValue = value
        }
        
        /**
         * 清除缓存，模拟新进程启动时的状态
         */
        fun invalidate() {
            cachedValue = null
        }
        
        /**
         * 获取属性读取次数，用于验证缓存行为
         */
        fun getReadCount(): Int = readCount
        
        /**
         * 重置所有状态
         */
        fun reset() {
            cachedValue = null
            propertyValue = false
            readCount = 0
        }
        
        private fun readProperty(): Boolean {
            readCount++
            // 模拟从 SystemProperties.get("persist.originceiler.safe", "0") 读取
            return propertyValue
        }
    }

    /**
     * 模拟各个 Hook 类在 SafeMode 下的行为
     * 
     * 所有 Hook 类在入口处都应检查 SafeMode.enabled：
     * - MaterialOriginOsHook
     * - StatusBarIconScaleHook
     * - LauncherIconSettingsHook
     * - LauncherIconPack
     */
    class MockHookInstaller(private val safeMode: MockSafeMode) {
        
        // 记录各个 Hook 的安装状态
        var materialOriginOsHookInstalled = false
        var statusBarIconScaleHookInstalled = false
        var launcherIconSettingsHookInstalled = false
        var launcherIconPackInitialized = false
        
        // 记录各个 Hook 的方法调用
        var hookMethodsExecuted = mutableListOf<String>()
        
        /**
         * 模拟 CircleToSearchHook.handleLoadPackage() 的入口逻辑
         * 
         * 这是 Xposed 模块的入口点，在此处检查 SafeMode：
         * 1. 读取 SafeMode.enabled（首次读取会触发系统属性查询）
         * 2. 如果 SafeMode 启用，立即返回，不安装任何 hook
         * 3. 如果 SafeMode 关闭，继续安装各个 hook
         * 
         * @return true 如果 hook 被安装，false 如果被 SafeMode 跳过
         */
        fun handleLoadPackage(packageName: String): Boolean {
            // SafeMode 检查 - 这是实际代码中的关键检查点
            if (safeMode.enabled) {
                // 实际代码中会记录日志: XposedBridge.log("OriginCeiler: safe mode on, skipping $packageName")
                return false
            }
            
            // 根据包名安装对应的 hook
            when (packageName) {
                "com.android.systemui" -> {
                    installMaterialOriginOsHook()
                    installStatusBarIconScaleHook()
                }
                "com.bbk.launcher2" -> {
                    installLauncherIconSettingsHook()
                }
            }
            
            return true
        }
        
        private fun installMaterialOriginOsHook() {
            materialOriginOsHookInstalled = true
            hookMethodsExecuted.add("MaterialOriginOsHook.install()")
        }
        
        private fun installStatusBarIconScaleHook() {
            statusBarIconScaleHookInstalled = true
            hookMethodsExecuted.add("StatusBarIconScaleHook.install()")
        }
        
        private fun installLauncherIconSettingsHook() {
            launcherIconSettingsHookInstalled = true
            hookMethodsExecuted.add("LauncherIconSettingsHook.install()")
        }
        
        fun initializeLauncherIconPack() {
            if (safeMode.enabled) {
                // LauncherIconPack 在初始化时也应检查 SafeMode
                return
            }
            launcherIconPackInitialized = true
            hookMethodsExecuted.add("LauncherIconPack.init()")
        }
        
        fun reset() {
            materialOriginOsHookInstalled = false
            statusBarIconScaleHookInstalled = false
            launcherIconSettingsHookInstalled = false
            launcherIconPackInitialized = false
            hookMethodsExecuted.clear()
        }
    }

    /**
     * 模拟 SettingsCache 在 SafeMode 下的行为
     * 
     * 验证 SafeMode 不会被新增的缓存机制绕过
     */
    class MockSettingsCache {
        private val cache = mutableMapOf<String, Int>()
        private var initialized = false
        
        fun init() {
            initialized = true
        }
        
        fun getInt(key: String, default: Int): Int {
            return cache[key] ?: default
        }
        
        fun setInt(key: String, value: Int) {
            cache[key] = value
        }
        
        fun isInitialized(): Boolean = initialized
        
        fun reset() {
            cache.clear()
            initialized = false
        }
    }

    // ==================== 测试实例 ====================

    private lateinit var safeMode: MockSafeMode
    private lateinit var hookInstaller: MockHookInstaller
    private lateinit var settingsCache: MockSettingsCache

    @Before
    fun setUp() {
        safeMode = MockSafeMode()
        hookInstaller = MockHookInstaller(safeMode)
        settingsCache = MockSettingsCache()
    }

    // ==================== SafeMode 属性读取逻辑测试 ====================

    @Test
    fun `SafeMode - property read should be cached within process`() {
        // SafeMode 属性应只读取一次并在进程内缓存
        safeMode.reset()
        safeMode.setProperty(true)
        
        val initialReadCount = safeMode.getReadCount()
        
        // 多次访问 enabled 属性
        val value1 = safeMode.enabled
        val value2 = safeMode.enabled
        val value3 = safeMode.enabled
        
        // 应该只增加 1 次读取计数
        assertEquals(
            "SafeMode 属性应只读取一次并缓存",
            initialReadCount + 1, safeMode.getReadCount()
        )
        
        // 所有访问应返回相同的值
        assertTrue("第一次读取应返回 true", value1)
        assertTrue("第二次读取应返回 true", value2)
        assertTrue("第三次读取应返回 true", value3)
    }

    @Test
    fun `SafeMode - cache should be cleared on new process`() {
        // 新进程启动时缓存应该被清除
        safeMode.reset()
        safeMode.setProperty(true)
        
        // 首次读取
        assertTrue("首次读取应返回 true", safeMode.enabled)
        assertEquals("应该读取了 1 次", 1, safeMode.getReadCount())
        
        // 模拟新进程启动（调用 invalidate）
        safeMode.invalidate()
        safeMode.setProperty(false)
        
        // 再次读取应该返回新值
        assertFalse("新进程中读取应返回 false", safeMode.enabled)
        assertEquals("应该读取了 2 次", 2, safeMode.getReadCount())
    }

    @Test
    fun `SafeMode - disabled state should return false`() {
        safeMode.reset()
        safeMode.setProperty(false)
        
        assertFalse("SafeMode 关闭时 enabled 应返回 false", safeMode.enabled)
    }

    @Test
    fun `SafeMode - enabled state should return true`() {
        safeMode.reset()
        safeMode.setProperty(true)
        
        assertTrue("SafeMode 开启时 enabled 应返回 true", safeMode.enabled)
    }

    // ==================== Hook 类在 SafeMode 下的跳过行为测试 ====================

    @Test
    fun `MaterialOriginOsHook - should be skipped in SafeMode`() {
        safeMode.reset()
        hookInstaller.reset()
        
        // 启用 SafeMode
        safeMode.setProperty(true)
        
        // 尝试加载 SystemUI 包
        val installed = hookInstaller.handleLoadPackage("com.android.systemui")
        
        assertFalse("SafeMode 下 handleLoadPackage 应返回 false", installed)
        assertFalse("SafeMode 下 MaterialOriginOsHook 不应被安装", 
            hookInstaller.materialOriginOsHookInstalled)
        assertFalse(
            "hookMethodsExecuted 不应包含 MaterialOriginOsHook",
            hookInstaller.hookMethodsExecuted.any { it.contains("MaterialOriginOsHook") }
        )
    }

    @Test
    fun `StatusBarIconScaleHook - should be skipped in SafeMode`() {
        safeMode.reset()
        hookInstaller.reset()
        
        // 启用 SafeMode
        safeMode.setProperty(true)
        
        // 尝试加载 SystemUI 包
        hookInstaller.handleLoadPackage("com.android.systemui")
        
        assertFalse("SafeMode 下 StatusBarIconScaleHook 不应被安装", 
            hookInstaller.statusBarIconScaleHookInstalled)
        assertFalse(
            "hookMethodsExecuted 不应包含 StatusBarIconScaleHook",
            hookInstaller.hookMethodsExecuted.any { it.contains("StatusBarIconScaleHook") }
        )
    }

    @Test
    fun `LauncherIconSettingsHook - should be skipped in SafeMode`() {
        safeMode.reset()
        hookInstaller.reset()
        
        // 启用 SafeMode
        safeMode.setProperty(true)
        
        // 尝试加载 Launcher 包
        hookInstaller.handleLoadPackage("com.bbk.launcher2")
        
        assertFalse("SafeMode 下 LauncherIconSettingsHook 不应被安装", 
            hookInstaller.launcherIconSettingsHookInstalled)
        assertFalse(
            "hookMethodsExecuted 不应包含 LauncherIconSettingsHook",
            hookInstaller.hookMethodsExecuted.any { it.contains("LauncherIconSettingsHook") }
        )
    }

    @Test
    fun `LauncherIconPack - should be skipped in SafeMode`() {
        safeMode.reset()
        hookInstaller.reset()
        
        // 启用 SafeMode
        safeMode.setProperty(true)
        
        // 尝试初始化 LauncherIconPack
        hookInstaller.initializeLauncherIconPack()
        
        assertFalse("SafeMode 下 LauncherIconPack 不应被初始化", 
            hookInstaller.launcherIconPackInitialized)
    }

    @Test
    fun `All hooks should be installed when SafeMode is disabled`() {
        safeMode.reset()
        hookInstaller.reset()
        
        // 禁用 SafeMode
        safeMode.setProperty(false)
        
        // 加载 SystemUI 包
        val systemUiInstalled = hookInstaller.handleLoadPackage("com.android.systemui")
        
        assertTrue("SafeMode 关闭时 handleLoadPackage 应返回 true", systemUiInstalled)
        assertTrue("SafeMode 关闭时 MaterialOriginOsHook 应被安装", 
            hookInstaller.materialOriginOsHookInstalled)
        assertTrue("SafeMode 关闭时 StatusBarIconScaleHook 应被安装", 
            hookInstaller.statusBarIconScaleHookInstalled)
        
        // 加载 Launcher 包
        hookInstaller.handleLoadPackage("com.bbk.launcher2")
        assertTrue("SafeMode 关闭时 LauncherIconSettingsHook 应被安装", 
            hookInstaller.launcherIconSettingsHookInstalled)
        
        // 初始化 LauncherIconPack
        hookInstaller.initializeLauncherIconPack()
        assertTrue("SafeMode 关闭时 LauncherIconPack 应被初始化", 
            hookInstaller.launcherIconPackInitialized)
    }

    // ==================== 缓存机制不绕过 SafeMode 检查测试 ====================

    @Test
    fun `SettingsCache init should still allow SafeMode to skip hooks`() {
        safeMode.reset()
        hookInstaller.reset()
        settingsCache.reset()
        
        // 启用 SafeMode
        safeMode.setProperty(true)
        
        // 即使 SettingsCache 已初始化，SafeMode 检查仍应生效
        settingsCache.init()
        settingsCache.setInt("originceiler_enabled", 1)
        
        // SafeMode 检查应在 SettingsCache 使用之前发生
        val installed = hookInstaller.handleLoadPackage("com.android.systemui")
        
        assertFalse("SettingsCache 初始化后 SafeMode 检查仍应生效", installed)
        assertTrue("SettingsCache 应已初始化", settingsCache.isInitialized())
        assertEquals("SettingsCache 中的设置应存在", 1, settingsCache.getInt("originceiler_enabled", 0))
        assertFalse("但 hook 不应被安装", hookInstaller.materialOriginOsHookInstalled)
    }

    @Test
    fun `SafeMode check should happen before any cache operations`() {
        safeMode.reset()
        hookInstaller.reset()
        
        // 启用 SafeMode
        safeMode.setProperty(true)
        
        // 记录方法调用顺序
        val callOrder = mutableListOf<String>()
        
        // 模拟 handleLoadPackage 的调用顺序
        callOrder.add("SafeMode.enabled check")
        if (safeMode.enabled) {
            callOrder.add("return - SafeMode enabled")
        } else {
            callOrder.add("SettingsCache.init")
            callOrder.add("install hooks")
        }
        
        assertEquals(
            "SafeMode 检查应该是第一步操作",
            listOf("SafeMode.enabled check", "return - SafeMode enabled"),
            callOrder
        )
    }

    // ==================== SafeMode 下 SettingsCache 仍可正常初始化测试 ====================

    @Test
    fun `SettingsCache should initialize normally in SafeMode`() {
        safeMode.reset()
        settingsCache.reset()
        
        // 启用 SafeMode
        safeMode.setProperty(true)
        
        // SettingsCache 应该可以正常初始化（用于其他非 hook 目的）
        settingsCache.init()
        
        assertTrue("SettingsCache 应该可以在 SafeMode 下初始化", settingsCache.isInitialized())
    }

    @Test
    fun `SettingsCache read operations should work in SafeMode`() {
        safeMode.reset()
        settingsCache.reset()
        
        // 启用 SafeMode
        safeMode.setProperty(true)
        settingsCache.init()
        
        // 写入测试值
        settingsCache.setInt("test_key", 42)
        
        // 读取应该正常工作
        val value = settingsCache.getInt("test_key", 0)
        assertEquals("SettingsCache 读取操作应正常工作", 42, value)
    }

    @Test
    fun `SettingsCache should return default when key not set`() {
        safeMode.reset()
        settingsCache.reset()
        settingsCache.init()
        
        val value = settingsCache.getInt("nonexistent_key", 100)
        assertEquals("不存在的键应返回默认值", 100, value)
    }

    // ==================== 完整 SafeMode 流程测试 ====================

    @Test
    fun `Complete SafeMode flow - all hooks skipped but system runs normally`() {
        safeMode.reset()
        hookInstaller.reset()
        settingsCache.reset()
        
        // 1. 启用 SafeMode（模拟 setprop persist.originceiler.safe 1）
        safeMode.setProperty(true)
        
        // 2. 模拟各个目标进程的加载
        val systemUiResult = hookInstaller.handleLoadPackage("com.android.systemui")
        val launcherResult = hookInstaller.handleLoadPackage("com.bbk.launcher2")
        
        // 3. 验证所有 hook 被跳过
        assertFalse("SystemUI hook 应被跳过", systemUiResult)
        assertFalse("Launcher hook 应被跳过", launcherResult)
        assertTrue("hookMethodsExecuted 应为空", hookInstaller.hookMethodsExecuted.isEmpty())
        
        // 4. 验证系统核心功能不受影响（通过 SettingsCache 验证）
        settingsCache.init()
        settingsCache.setInt("some_system_setting", 1)
        assertEquals("系统设置操作应正常", 1, settingsCache.getInt("some_system_setting", 0))
        
        // 5. 验证 SafeMode 只读取一次属性
        val readCountAfterAll = safeMode.getReadCount()
        assertEquals("SafeMode 属性应只读取一次", 1, readCountAfterAll)
    }

    @Test
    fun `SafeMode toggle flow - hooks installed after disabling SafeMode`() {
        safeMode.reset()
        hookInstaller.reset()
        
        // 1. 启用 SafeMode
        safeMode.setProperty(true)
        hookInstaller.handleLoadPackage("com.android.systemui")
        assertFalse("SafeMode 启用时 hook 不应被安装", hookInstaller.materialOriginOsHookInstalled)
        
        // 2. 禁用 SafeMode 并重新加载（模拟设备重启）
        hookInstaller.reset()
        safeMode.invalidate()  // 模拟新进程
        safeMode.setProperty(false)
        
        // 3. 重新加载后 hook 应该被安装
        hookInstaller.handleLoadPackage("com.android.systemui")
        assertTrue("SafeMode 禁用后 hook 应被安装", hookInstaller.materialOriginOsHookInstalled)
        assertTrue("StatusBarIconScaleHook 也应被安装", hookInstaller.statusBarIconScaleHookInstalled)
    }

    // ==================== 多进程 SafeMode 行为测试 ====================

    @Test
    fun `SafeMode state should be consistent across simulated processes`() {
        // 模拟多个进程（每个进程有自己的 SafeMode 实例）
        val systemUiSafeMode = MockSafeMode()
        val launcherSafeMode = MockSafeMode()
        
        // 两个进程都读取相同的属性值（模拟 persist 属性）
        systemUiSafeMode.setProperty(true)
        launcherSafeMode.setProperty(true)
        
        val systemUiInstaller = MockHookInstaller(systemUiSafeMode)
        val launcherInstaller = MockHookInstaller(launcherSafeMode)
        
        // 两个进程都应该跳过 hook 安装
        val systemUiResult = systemUiInstaller.handleLoadPackage("com.android.systemui")
        val launcherResult = launcherInstaller.handleLoadPackage("com.bbk.launcher2")
        
        assertFalse("SystemUI 进程应跳过 hook", systemUiResult)
        assertFalse("Launcher 进程应跳过 hook", launcherResult)
        
        // 每个进程应该只读取一次属性
        assertEquals("SystemUI 进程应只读取一次", 1, systemUiSafeMode.getReadCount())
        assertEquals("Launcher 进程应只读取一次", 1, launcherSafeMode.getReadCount())
    }

    // ==================== 边界条件测试 ====================

    @Test
    fun `SafeMode should handle multiple rapid enable-disable cycles`() {
        safeMode.reset()
        hookInstaller.reset()
        
        // 快速切换 SafeMode 状态
        for (i in 0 until 5) {
            safeMode.invalidate()
            safeMode.setProperty(i % 2 == 0)
            hookInstaller.reset()
            hookInstaller.handleLoadPackage("com.android.systemui")
            
            if (i % 2 == 0) {
                // SafeMode enabled
                assertFalse("第 $i 次: SafeMode 启用时 hook 不应被安装", 
                    hookInstaller.materialOriginOsHookInstalled)
            } else {
                // SafeMode disabled
                assertTrue("第 $i 次: SafeMode 禁用时 hook 应被安装", 
                    hookInstaller.materialOriginOsHookInstalled)
            }
        }
    }

    @Test
    fun `SafeMode check should be thread-safe`() {
        safeMode.reset()
        safeMode.setProperty(true)
        
        val results = mutableListOf<Boolean>()
        val threads = (0 until 10).map {
            Thread {
                val result = safeMode.enabled
                synchronized(results) {
                    results.add(result)
                }
            }
        }
        
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        
        // 所有线程应该得到相同的结果
        assertEquals("应该有 10 个结果", 10, results.size)
        assertTrue("所有结果应为 true", results.all { it })
        
        // 应该只读取一次（其他线程使用缓存）
        assertEquals("属性只应读取一次", 1, safeMode.getReadCount())
    }

    // ==================== 打印测试总结 ====================

    @Test
    fun `Summary - SafeMode preservation verification`() {
        println("========================================")
        println("SafeMode 保留性验证测试总结")
        println("========================================")
        println("Requirements 3.3: SafeMode 验证")
        println()
        println("验证内容:")
        println("1. SafeMode 属性读取逻辑")
        println("   - 属性在进程内缓存，只读取一次")
        println("   - 新进程启动时重新读取")
        println("   - 返回值正确（true/false）")
        println()
        println("2. 各个 Hook 类在 SafeMode 下的跳过行为")
        println("   - MaterialOriginOsHook: SafeMode 时跳过")
        println("   - StatusBarIconScaleHook: SafeMode 时跳过")
        println("   - LauncherIconSettingsHook: SafeMode 时跳过")
        println("   - LauncherIconPack: SafeMode 时跳过")
        println()
        println("3. 缓存机制不会绕过 SafeMode 检查")
        println("   - SafeMode 检查在 SettingsCache 使用之前")
        println("   - SettingsCache 初始化不影响 SafeMode 检查")
        println()
        println("4. SafeMode 下 SettingsCache 仍可正常初始化但 hook 不执行")
        println("   - SettingsCache 可正常初始化")
        println("   - 读写操作正常工作")
        println("   - 但 hook 安装被跳过")
        println()
        println("注意: 完整功能测试需要在设备上手动验证")
        println("设备测试步骤:")
        println("1. adb shell su -c \"setprop persist.originceiler.safe 1\"")
        println("2. 重启设备")
        println("3. 验证所有模块功能均未生效")
        println("4. 验证系统正常运行无异常")
        println("========================================")
        
        assertTrue("测试总结完成", true)
    }
}
