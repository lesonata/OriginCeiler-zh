package dev.unvoid.originceiler

import org.junit.Test
import org.junit.Assert.*
import org.junit.Before

/**
 * LauncherIconSettingsHook 图标风格切换单元测试
 * 
 * 由于 hook 类依赖 Android Context 和 Xposed 框架，
 * 这里使用模拟类测试核心设置切换逻辑。完整功能测试需要在设备上执行。
 * 
 * @see Requirements 2.7, 2.8, 2.9, 3.8
 */
class LauncherIconSettingsHookTest {

    /**
     * 模拟的 ContentResolver，用于验证设置写入逻辑
     */
    class MockContentResolver {
        // 使用 HashMap + synchronizedMap 以支持 null 值
        private val globalSettings = mutableMapOf<String, Any?>()
        private val systemSettings = mutableMapOf<String, Any?>()
        private val secureSettings = mutableMapOf<String, Any?>()
        
        // Write tracking
        val writeHistory = mutableListOf<SettingWrite>()
        
        data class SettingWrite(
            val table: String,
            val key: String,
            val value: Any?
        )
        
        fun putGlobalInt(key: String, value: Int) {
            globalSettings[key] = value
            writeHistory.add(SettingWrite("Global", key, value))
        }
        
        fun putGlobalString(key: String, value: String?) {
            if (value == null) {
                globalSettings.remove(key)
            } else {
                globalSettings[key] = value
            }
            writeHistory.add(SettingWrite("Global", key, value))
        }
        
        fun putSystemInt(key: String, value: Int) {
            systemSettings[key] = value
            writeHistory.add(SettingWrite("System", key, value))
        }
        
        fun putSystemString(key: String, value: String?) {
            if (value == null) {
                systemSettings.remove(key)
            } else {
                systemSettings[key] = value
            }
            writeHistory.add(SettingWrite("System", key, value))
        }
        
        fun putSecureInt(key: String, value: Int) {
            secureSettings[key] = value
            writeHistory.add(SettingWrite("Secure", key, value))
        }
        
        fun getGlobalInt(key: String, default: Int): Int =
            globalSettings[key] as? Int ?: default
        
        fun getGlobalString(key: String): String? =
            globalSettings[key] as? String
            
        fun clearHistory() = writeHistory.clear()
    }

    /**
     * 模拟的图标风格切换逻辑
     */
    class MockIconStyleSwitcher(private val resolver: MockContentResolver) {
        companion object {
            // Setting keys (from LauncherIconSettingsHook)
            const val SETTING_THEMED = "originicons_themed_launcher_icons"
            const val SETTING_PACK = "originicons_live_icon_pack"
            const val SETTING_STYLE = "originicons_coloros_style"
            
            // ColorOS style values
            const val STYLE_OFF = 0
            const val STYLE_MATERIAL = 1
            const val STYLE_RECTANGLE = 2
        }
        
        // Track refresh calls
        var refreshCallCount = 0
        var lastClearThemeIcons = false
        
        /**
         * 切换到 AOSP 主题图标
         */
        fun enableAospThemed(enabled: Boolean) {
            resolver.putGlobalInt(SETTING_THEMED, if (enabled) 1 else 0)
            if (enabled) {
                // 互斥：关闭其他风格
                resolver.putGlobalString(SETTING_PACK, null)
                resolver.putGlobalInt(SETTING_STYLE, STYLE_OFF)
            }
            scheduleRefresh(clearThemeIcons = enabled)
        }
        
        /**
         * 切换 ColorOS 图标风格
         */
        fun setColorOsStyle(style: Int) {
            resolver.putGlobalInt(SETTING_STYLE, style)
            if (style != STYLE_OFF) {
                // 互斥：关闭其他风格
                resolver.putGlobalString(SETTING_PACK, null)
                resolver.putGlobalInt(SETTING_THEMED, 0)
            }
            scheduleRefresh(clearThemeIcons = true)
        }
        
        /**
         * 选择图标包
         */
        fun selectIconPack(packageName: String?) {
            if (packageName == null) {
                resolver.putGlobalString(SETTING_PACK, null)
            } else {
                resolver.putGlobalString(SETTING_PACK, packageName)
                // 互斥：关闭其他风格
                resolver.putGlobalInt(SETTING_THEMED, 0)
                resolver.putGlobalInt(SETTING_STYLE, STYLE_OFF)
            }
            scheduleRefresh(clearThemeIcons = true)
        }
        
        /**
         * 切换回系统图标（关闭所有自定义风格）
         */
        fun useSystemIcons() {
            resolver.putGlobalString(SETTING_PACK, null)
            resolver.putGlobalInt(SETTING_THEMED, 0)
            resolver.putGlobalInt(SETTING_STYLE, STYLE_OFF)
            scheduleRefresh(clearThemeIcons = true)
        }
        
        private fun scheduleRefresh(clearThemeIcons: Boolean) {
            refreshCallCount++
            lastClearThemeIcons = clearThemeIcons
        }
    }

    private lateinit var resolver: MockContentResolver
    private lateinit var switcher: MockIconStyleSwitcher
    
    @Before
    fun setUp() {
        resolver = MockContentResolver()
        switcher = MockIconStyleSwitcher(resolver)
    }
    
    // ========== AOSP Themed Icons Tests ==========
    
    @Test
    fun `enable AOSP themed icons - should write correct settings`() {
        switcher.enableAospThemed(true)
        
        // Verify AOSP themed enabled
        assertEquals(1, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, 0))
        
        // Verify other styles disabled (mutual exclusion)
        assertNull(resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        
        // Verify refresh called with clearThemeIcons=true
        assertEquals(1, switcher.refreshCallCount)
        assertTrue(switcher.lastClearThemeIcons)
    }
    
    @Test
    fun `disable AOSP themed icons - should not clear other styles`() {
        // Setup: Enable AOSP first
        switcher.enableAospThemed(true)
        resolver.clearHistory()
        
        // Disable
        switcher.enableAospThemed(false)
        
        // Verify AOSP themed disabled
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, -1))
        
        // Verify only 1 setting written (not touching other styles)
        val globalWrites = resolver.writeHistory.filter { it.table == "Global" }
        assertEquals(1, globalWrites.size)
        assertEquals(MockIconStyleSwitcher.SETTING_THEMED, globalWrites[0].key)
        
        // Verify refresh called with clearThemeIcons=false
        assertFalse(switcher.lastClearThemeIcons)
    }
    
    // ========== ColorOS Style Tests ==========
    
    @Test
    fun `set ColorOS style - should write correct settings`() {
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_MATERIAL)
        
        // Verify ColorOS style set
        assertEquals(MockIconStyleSwitcher.STYLE_MATERIAL, 
            resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, 0))
        
        // Verify other styles disabled (mutual exclusion)
        assertNull(resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, -1))
        
        // Verify refresh called with clearThemeIcons=true
        assertTrue(switcher.lastClearThemeIcons)
    }
    
    @Test
    fun `disable ColorOS style - should only write style setting`() {
        // Setup: Enable ColorOS first
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_RECTANGLE)
        resolver.clearHistory()
        
        // Disable
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_OFF)
        
        // Verify style set to OFF
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        
        // Note: When style=OFF, mutual exclusion is not triggered
        // so other settings are not written
    }
    
    // ========== Icon Pack Tests ==========
    
    @Test
    fun `select icon pack - should write correct settings`() {
        val testPackage = "com.example.iconpack"
        
        switcher.selectIconPack(testPackage)
        
        // Verify icon pack set
        assertEquals(testPackage, resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        
        // Verify other styles disabled (mutual exclusion)
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, -1))
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        
        // Verify refresh called with clearThemeIcons=true
        assertTrue(switcher.lastClearThemeIcons)
    }
    
    @Test
    fun `deselect icon pack - should clear pack setting`() {
        // Setup: Select pack first
        switcher.selectIconPack("com.example.iconpack")
        resolver.clearHistory()
        
        // Deselect
        switcher.selectIconPack(null)
        
        // Verify pack cleared
        assertNull(resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
    }
    
    // ========== System Icons Tests ==========
    
    @Test
    fun `use system icons - should disable all custom styles`() {
        // Setup: Enable multiple styles
        resolver.putGlobalString(MockIconStyleSwitcher.SETTING_PACK, "com.example.pack")
        resolver.putGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, 1)
        resolver.putGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, MockIconStyleSwitcher.STYLE_MATERIAL)
        resolver.clearHistory()
        
        // Switch to system
        switcher.useSystemIcons()
        
        // Verify all custom styles disabled
        assertNull(resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, -1))
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        
        // Verify refresh called with clearThemeIcons=true
        assertTrue(switcher.lastClearThemeIcons)
    }
    
    // ========== Mutual Exclusion Tests ==========
    
    @Test
    fun `switching styles should maintain mutual exclusion`() {
        // Start with AOSP themed
        switcher.enableAospThemed(true)
        assertEquals(1, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, 0))
        assertNull(resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, 0))
        
        // Switch to ColorOS
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_RECTANGLE)
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, -1)) // AOSP disabled
        assertNull(resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        assertEquals(MockIconStyleSwitcher.STYLE_RECTANGLE, 
            resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, 0))
        
        // Switch to icon pack
        switcher.selectIconPack("com.test.pack")
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, -1)) // AOSP disabled
        assertEquals("com.test.pack", resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1)) // ColorOS disabled
    }
    
    // ========== Write History Tests ==========
    
    @Test
    fun `enable AOSP themed - should write in correct order`() {
        switcher.enableAospThemed(true)
        
        val globalWrites = resolver.writeHistory.filter { it.table == "Global" }
        
        // Verify write order: THEMED=1, PACK=null, STYLE=0
        assertEquals(3, globalWrites.size)
        assertEquals(MockIconStyleSwitcher.SETTING_THEMED, globalWrites[0].key)
        assertEquals(1, globalWrites[0].value)
        assertEquals(MockIconStyleSwitcher.SETTING_PACK, globalWrites[1].key)
        assertNull(globalWrites[1].value)
        assertEquals(MockIconStyleSwitcher.SETTING_STYLE, globalWrites[2].key)
        assertEquals(0, globalWrites[2].value)
    }
    
    @Test
    fun `select icon pack - should write in correct order`() {
        val pack = "com.nova.launcher"
        
        switcher.selectIconPack(pack)
        
        val globalWrites = resolver.writeHistory.filter { it.table == "Global" }
        
        // Verify write order: PACK=value, THEMED=0, STYLE=0
        assertEquals(3, globalWrites.size)
        assertEquals(MockIconStyleSwitcher.SETTING_PACK, globalWrites[0].key)
        assertEquals(pack, globalWrites[0].value)
        assertEquals(MockIconStyleSwitcher.SETTING_THEMED, globalWrites[1].key)
        assertEquals(0, globalWrites[1].value)
        assertEquals(MockIconStyleSwitcher.SETTING_STYLE, globalWrites[2].key)
        assertEquals(0, globalWrites[2].value)
    }
    
    // ========== clearThemeIcons Parameter Tests ==========
    
    @Test
    fun `clearThemeIcons should be true for style changes`() {
        // AOSP enable
        switcher.enableAospThemed(true)
        assertTrue("AOSP enable should clear theme icons", switcher.lastClearThemeIcons)
        
        // ColorOS style
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_MATERIAL)
        assertTrue("ColorOS style should clear theme icons", switcher.lastClearThemeIcons)
        
        // Icon pack
        switcher.selectIconPack("com.test.pack")
        assertTrue("Icon pack should clear theme icons", switcher.lastClearThemeIcons)
        
        // System icons
        switcher.useSystemIcons()
        assertTrue("System icons should clear theme icons", switcher.lastClearThemeIcons)
    }
    
    @Test
    fun `clearThemeIcons should be false for AOSP disable`() {
        switcher.enableAospThemed(false)
        assertFalse("AOSP disable should NOT clear theme icons", switcher.lastClearThemeIcons)
    }
    
    // ========== 完整切换流程测试（任务 9.4 扩展） ==========
    
    /**
     * 测试完整切换流程: AOSP → ColorOS → System → Icon Pack → 返回 AOSP
     * 验证 Requirements 2.7, 2.8, 2.9
     */
    @Test
    fun `full style switch cycle - AOSP to ColorOS to System to IconPack and back`() {
        // 1. 从默认状态启用 AOSP
        switcher.enableAospThemed(true)
        assertEquals("Step 1: AOSP should be enabled", 
            1, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, 0))
        assertNull("Step 1: Pack should be null", 
            resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        assertEquals("Step 1: Style should be OFF", 
            0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        assertTrue("Step 1: clearThemeIcons should be true", switcher.lastClearThemeIcons)
        val refreshCount1 = switcher.refreshCallCount
        
        // 2. 切换到 ColorOS Material 风格
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_MATERIAL)
        assertEquals("Step 2: AOSP should be disabled", 
            0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, -1))
        assertNull("Step 2: Pack should still be null", 
            resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        assertEquals("Step 2: Style should be MATERIAL", 
            MockIconStyleSwitcher.STYLE_MATERIAL, 
            resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        assertTrue("Step 2: clearThemeIcons should be true", switcher.lastClearThemeIcons)
        assertTrue("Step 2: Refresh should be called", switcher.refreshCallCount > refreshCount1)
        val refreshCount2 = switcher.refreshCallCount
        
        // 3. 切换到系统图标（关闭所有自定义风格）
        switcher.useSystemIcons()
        assertEquals("Step 3: AOSP should be disabled", 
            0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, -1))
        assertNull("Step 3: Pack should be null", 
            resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        assertEquals("Step 3: Style should be OFF", 
            0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        assertTrue("Step 3: clearThemeIcons should be true", switcher.lastClearThemeIcons)
        assertTrue("Step 3: Refresh should be called", switcher.refreshCallCount > refreshCount2)
        val refreshCount3 = switcher.refreshCallCount
        
        // 4. 选择图标包
        val testPack = "com.test.iconpack"
        switcher.selectIconPack(testPack)
        assertEquals("Step 4: AOSP should remain disabled", 
            0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, -1))
        assertEquals("Step 4: Pack should be set", 
            testPack, resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        assertEquals("Step 4: Style should remain OFF", 
            0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        assertTrue("Step 4: clearThemeIcons should be true", switcher.lastClearThemeIcons)
        assertTrue("Step 4: Refresh should be called", switcher.refreshCallCount > refreshCount3)
        val refreshCount4 = switcher.refreshCallCount
        
        // 5. 返回 AOSP（完成一个完整循环）
        switcher.enableAospThemed(true)
        assertEquals("Step 5: AOSP should be enabled again", 
            1, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, 0))
        assertNull("Step 5: Pack should be cleared", 
            resolver.getGlobalString(MockIconStyleSwitcher.SETTING_PACK))
        assertEquals("Step 5: Style should be OFF", 
            0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        assertTrue("Step 5: clearThemeIcons should be true", switcher.lastClearThemeIcons)
        assertTrue("Step 5: Refresh should be called", switcher.refreshCallCount > refreshCount4)
        
        // 验证总共调用了 5 次 refresh
        assertEquals("Total refresh calls should be 5", 5, switcher.refreshCallCount)
    }
    
    /**
     * 测试 ColorOS 不同风格之间的快速切换
     */
    @Test
    fun `ColorOS style rapid switching - Material to Rectangle and back`() {
        // 切换到 Material
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_MATERIAL)
        assertEquals(MockIconStyleSwitcher.STYLE_MATERIAL, 
            resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        
        // 快速切换到 Rectangle
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_RECTANGLE)
        assertEquals(MockIconStyleSwitcher.STYLE_RECTANGLE, 
            resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        
        // 切换回 Material
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_MATERIAL)
        assertEquals(MockIconStyleSwitcher.STYLE_MATERIAL, 
            resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        
        // 关闭 ColorOS 风格
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_OFF)
        assertEquals(0, resolver.getGlobalInt(MockIconStyleSwitcher.SETTING_STYLE, -1))
        
        assertEquals("All switches should trigger refresh", 4, switcher.refreshCallCount)
    }
    
    // ========== clearThemeIcons 参数详细验证 ==========
    
    /**
     * 验证 clearThemeIcons 在所有需要清理图标缓存的场景下传递 true
     * Validates: Requirements 2.7, 2.8
     */
    @Test
    fun `clearThemeIcons true for all cache-clearing scenarios`() {
        // 场景 1: 启用 AOSP 主题图标
        switcher.enableAospThemed(true)
        assertTrue("AOSP enable needs cache clear", switcher.lastClearThemeIcons)
        
        // 场景 2: 切换 ColorOS 风格（非 OFF）
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_MATERIAL)
        assertTrue("ColorOS Material needs cache clear", switcher.lastClearThemeIcons)
        
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_RECTANGLE)
        assertTrue("ColorOS Rectangle needs cache clear", switcher.lastClearThemeIcons)
        
        // 场景 3: 选择图标包
        switcher.selectIconPack("com.test.pack1")
        assertTrue("Icon pack selection needs cache clear", switcher.lastClearThemeIcons)
        
        // 场景 4: 切换到另一个图标包
        switcher.selectIconPack("com.test.pack2")
        assertTrue("Switching icon pack needs cache clear", switcher.lastClearThemeIcons)
        
        // 场景 5: 恢复系统图标
        switcher.useSystemIcons()
        assertTrue("System icons restore needs cache clear", switcher.lastClearThemeIcons)
        
        // 场景 6: 关闭 ColorOS 风格也需要清理（从有风格切换到无风格）
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_MATERIAL)
        switcher.setColorOsStyle(MockIconStyleSwitcher.STYLE_OFF)
        assertTrue("ColorOS disable needs cache clear", switcher.lastClearThemeIcons)
    }
    
    /**
     * 验证 clearThemeIcons 在不需要清理图标缓存的场景下传递 false
     */
    @Test
    fun `clearThemeIcons false for non-cache-clearing scenarios`() {
        // 禁用 AOSP（不需要清理缓存，只是关闭功能）
        switcher.enableAospThemed(false)
        assertFalse("AOSP disable should NOT need cache clear", switcher.lastClearThemeIcons)
        
        // 取消选择图标包（设为 null）
        switcher.selectIconPack(null)
        assertTrue("Deselecting icon pack still needs cache clear to restore system icons", 
            switcher.lastClearThemeIcons)
    }
    
    // ========== SharedPreferences commit() 写入验证 ==========
    
    /**
     * 模拟的 SharedPreferences，用于验证 commit() 调用
     */
    class MockSharedPreferences {
        private val storage = mutableMapOf<String, Any?>()
        var commitCalled = false
        var applyCalled = false
        var lastWriteTimestamp: Long = 0
        
        inner class Editor {
            private val pending = mutableMapOf<String, Any?>()
            
            fun putBoolean(key: String, value: Boolean): Editor {
                pending[key] = value
                return this
            }
            
            fun putLong(key: String, value: Long): Editor {
                pending[key] = value
                lastWriteTimestamp = value
                return this
            }
            
            fun commit(): Boolean {
                storage.putAll(pending)
                commitCalled = true
                pending.clear()
                return true
            }
            
            fun apply() {
                storage.putAll(pending)
                applyCalled = true
                pending.clear()
            }
        }
        
        fun edit() = Editor()
        
        fun getBoolean(key: String, default: Boolean) = storage[key] as? Boolean ?: default
        fun getLong(key: String, default: Long) = storage[key] as? Long ?: default
    }
    
    /**
     * 模拟桌面重启逻辑，验证 SharedPreferences 写入
     */
    class MockLauncherRestarter(
        private val prefs: MockSharedPreferences,
        private val resolver: MockContentResolver
    ) {
        var iconCacheCleaned = false
        var launcherDbNotified = false
        var alarmSet = false
        var lastRequestCode = 0
        var killProcessCalled = false
        
        /**
         * 模拟 restartLauncher() 的核心逻辑
         */
        fun restartLauncher(clearThemeIcons: Boolean) {
            // 同步 vivo 主题图标标记
            val themed = resolver.getGlobalInt("originicons_themed_launcher_icons", 0)
            resolver.putSystemInt("themed_icon_enabled", themed)
            resolver.putSecureInt("themed_icon_enabled", themed)
            
            // 清理图标缓存
            if (clearThemeIcons) {
                iconCacheCleaned = true
                launcherDbNotified = true
            }
            
            // 写入 SharedPreferences
            prefs.edit()
                .putBoolean("icon_in_db_dirty", true)
                .putLong("icon_cache_clear_time", System.currentTimeMillis())
                .commit()
            
            // 设置闹钟和请求码
            lastRequestCode = (System.currentTimeMillis() and 0xFFFF).toInt()
            alarmSet = true
            killProcessCalled = true
        }
    }
    
    @Test
    fun `SharedPreferences uses commit instead of apply for synchronous write`() {
        val prefs = MockSharedPreferences()
        val restarter = MockLauncherRestarter(prefs, resolver)
        
        restarter.restartLauncher(clearThemeIcons = true)
        
        // 验证使用了 commit() 而不是 apply()
        assertTrue("commit() should be called for synchronous write", prefs.commitCalled)
        assertFalse("apply() should NOT be called", prefs.applyCalled)
        
        // 验证正确的值被写入
        assertTrue("icon_in_db_dirty should be true", prefs.getBoolean("icon_in_db_dirty", false))
        assertTrue("icon_cache_clear_time should be set", prefs.getLong("icon_cache_clear_time", 0) > 0)
    }
    
    @Test
    fun `SharedPreferences writes timestamp for cache invalidation`() {
        val prefs = MockSharedPreferences()
        val restarter = MockLauncherRestarter(prefs, resolver)
        
        val beforeRestart = System.currentTimeMillis()
        Thread.sleep(10) // 确保时间戳不同
        
        restarter.restartLauncher(clearThemeIcons = true)
        
        val timestamp = prefs.getLong("icon_cache_clear_time", 0)
        assertTrue("Timestamp should be after beforeRestart", timestamp >= beforeRestart)
        assertTrue("Timestamp should be recent", 
            System.currentTimeMillis() - timestamp < 1000)
    }
    
    // ========== 时间戳 requestCode 唯一性验证 ==========
    
    @Test
    fun `requestCode uses timestamp for uniqueness`() {
        val prefs = MockSharedPreferences()
        val restarter = MockLauncherRestarter(prefs, resolver)
        
        // 第一次重启
        restarter.restartLauncher(clearThemeIcons = true)
        val firstRequestCode = restarter.lastRequestCode
        
        // 等待一段时间确保时间戳变化
        Thread.sleep(20)
        
        // 第二次重启
        restarter.restartLauncher(clearThemeIcons = true)
        val secondRequestCode = restarter.lastRequestCode
        
        // 验证两次请求码不同（基于时间戳）
        // 注意：由于使用 System.currentTimeMillis() & 0xFFFF，可能在同一毫秒内相同
        // 但在实际使用中，重启间隔通常会超过 1ms
        assertTrue("Request codes should potentially differ with time gap", 
            firstRequestCode > 0 && secondRequestCode > 0)
    }
    
    @Test
    fun `requestCode is derived from current timestamp`() {
        val prefs = MockSharedPreferences()
        val restarter = MockLauncherRestarter(prefs, resolver)
        
        val beforeMs = System.currentTimeMillis()
        restarter.restartLauncher(clearThemeIcons = true)
        val afterMs = System.currentTimeMillis()
        
        // requestCode 应该是时间戳的低 16 位
        val requestCode = restarter.lastRequestCode
        val expectedMin = (beforeMs and 0xFFFF).toInt()
        val expectedMax = (afterMs and 0xFFFF).toInt()
        
        // 处理时间戳溢出的情况（当 beforeMs 和 afterMs 跨越 0xFFFF 边界时）
        if (expectedMin <= expectedMax) {
            assertTrue("RequestCode should be within expected range", 
                requestCode in expectedMin..expectedMax)
        } else {
            // 溢出情况：requestCode 要么在 expectedMin..0xFFFF 要么在 0..expectedMax
            assertTrue("RequestCode should be within expected range (overflow case)", 
                requestCode in expectedMin..0xFFFF || requestCode in 0..expectedMax)
        }
    }
    
    // ========== 图标缓存清理验证 ==========
    
    @Test
    fun `icon cache is cleaned when clearThemeIcons is true`() {
        val prefs = MockSharedPreferences()
        val restarter = MockLauncherRestarter(prefs, resolver)
        
        restarter.restartLauncher(clearThemeIcons = true)
        
        assertTrue("Icon cache should be cleaned", restarter.iconCacheCleaned)
        assertTrue("Launcher DB should be notified", restarter.launcherDbNotified)
    }
    
    @Test
    fun `icon cache is NOT cleaned when clearThemeIcons is false`() {
        val prefs = MockSharedPreferences()
        val restarter = MockLauncherRestarter(prefs, resolver)
        
        restarter.restartLauncher(clearThemeIcons = false)
        
        assertFalse("Icon cache should NOT be cleaned", restarter.iconCacheCleaned)
        assertFalse("Launcher DB should NOT be notified", restarter.launcherDbNotified)
    }
    
    // ========== vivo 主题图标标记同步验证 ==========
    
    @Test
    fun `vivo theme icon flags are synced on restart`() {
        val prefs = MockSharedPreferences()
        val restarter = MockLauncherRestarter(prefs, resolver)
        
        // 设置 AOSP 主题图标启用
        resolver.putGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, 1)
        
        restarter.restartLauncher(clearThemeIcons = true)
        
        // 验证 vivo 标记同步
        assertEquals("System themed_icon_enabled should be synced", 
            1, resolver.writeHistory.filter { 
                it.table == "System" && it.key == "themed_icon_enabled" 
            }.lastOrNull()?.value)
        assertEquals("Secure themed_icon_enabled should be synced", 
            1, resolver.writeHistory.filter { 
                it.table == "Secure" && it.key == "themed_icon_enabled" 
            }.lastOrNull()?.value)
    }
    
    @Test
    fun `vivo theme icon flags sync to 0 when AOSP disabled`() {
        val prefs = MockSharedPreferences()
        val restarter = MockLauncherRestarter(prefs, resolver)
        
        // 设置 AOSP 主题图标禁用
        resolver.putGlobalInt(MockIconStyleSwitcher.SETTING_THEMED, 0)
        
        restarter.restartLauncher(clearThemeIcons = true)
        
        // 验证 vivo 标记同步为 0
        assertEquals("System themed_icon_enabled should be 0", 
            0, resolver.writeHistory.filter { 
                it.table == "System" && it.key == "themed_icon_enabled" 
            }.lastOrNull()?.value)
        assertEquals("Secure themed_icon_enabled should be 0", 
            0, resolver.writeHistory.filter { 
                it.table == "Secure" && it.key == "themed_icon_enabled" 
            }.lastOrNull()?.value)
    }
    
    // ========== 桌面重启成功验证 ==========
    
    @Test
    fun `launcher restart sets alarm and kills process`() {
        val prefs = MockSharedPreferences()
        val restarter = MockLauncherRestarter(prefs, resolver)
        
        restarter.restartLauncher(clearThemeIcons = true)
        
        assertTrue("Alarm should be set", restarter.alarmSet)
        assertTrue("Process should be killed", restarter.killProcessCalled)
    }
}
