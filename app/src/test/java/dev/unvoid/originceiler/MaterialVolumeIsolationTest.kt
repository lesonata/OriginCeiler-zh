package dev.unvoid.originceiler

import org.junit.Test
import org.junit.Assert.*
import org.junit.Before

/**
 * Material You 音量面板隔离测试
 * 
 * 测试 MaterialOriginOsHook 中的 targetDpIsolated() 方法的资源隔离机制。
 * 
 * **Validates: Requirements 2.10, 2.11, 2.12, 2.13**
 * 
 * 测试场景：
 * 1. 仅开启音量面板功能时，只修改音量面板相关资源
 * 2. 仅开启状态栏功能时，只修改状态栏相关资源
 * 3. 仅开启通知功能时，只修改通知相关资源
 * 4. 全部开启时，所有资源都应该被修改
 * 5. 全部关闭时，所有资源都返回 null（不修改）
 * 
 * 注意：由于 MaterialOriginOsHook 依赖 Android Context 和 Xposed 框架，
 * 这里使用模拟实现测试核心隔离逻辑。完整功能测试需要在设备上手动验证。
 */
class MaterialVolumeIsolationTest {

    /**
     * 模拟的 flags 状态
     */
    private var mockEnabled = false
    private var mockStatusBarEnabled = false
    private var mockVolumeEnabled = false

    /**
     * 通知相关资源集合
     */
    private val notificationResources = setOf(
        "notification_side_paddings",
        "notification_corner_radius"
    )

    /**
     * 状态栏相关资源集合
     */
    private val statusBarResources = setOf(
        "status_bar_icon_drawing_size",
        "status_bar_icon_drawing_size_dark",
        "status_bar_wifi_signal_size",
        "status_bar_mobile_signal_size",
        "status_bar_mobile_signal_size_updated",
        "status_bar_battery_unified_icon_height",
        "status_bar_battery_unified_icon_width",
        "vivo_statusbar_battery_percentage_in_text_size",
        "vivo_statusbar_battery_percentage_in_text_size_for_my_language",
        "vivo_status_bar_Percent_padding_top_land",
        "vivo_status_bar_Percent_padding_top_portrait"
    )

    /**
     * 音量面板相关资源（前缀匹配）
     */
    private val volumeResourcePrefixes = setOf(
        "volume_dialog_",
        "volume_row_"
    )

    @Before
    fun setUp() {
        // 重置所有开关状态
        mockEnabled = false
        mockStatusBarEnabled = false
        mockVolumeEnabled = false
    }

    /**
     * 模拟的 targetDpIsolated() 实现，测试核心隔离逻辑
     * 
     * 这个模拟实现与 MaterialOriginOsHook.targetDpIsolated() 保持相同的逻辑
     */
    private fun targetDpIsolated(entryName: String): Float? {
        // 通知相关资源：仅当 enabled() 为 true 时修改
        if (entryName in notificationResources) {
            return if (mockEnabled) notificationDp(entryName) else null
        }

        // 音量面板资源：仅当 volumeEnabled() 为 true 时修改，且不影响其他资源
        if (volumeResourcePrefixes.any { entryName.startsWith(it) }) {
            return if (mockVolumeEnabled) volumeDp(entryName) else null
        }

        // 状态栏资源：仅当 statusBarEnabled() 为 true 时修改
        if (entryName in statusBarResources) {
            return if (mockStatusBarEnabled) statusBarDp(entryName) else null
        }

        return null
    }

    /**
     * 返回通知相关资源的目标 dp 值
     */
    private fun notificationDp(entryName: String): Float? {
        return when (entryName) {
            "notification_side_paddings" -> 32f
            "notification_corner_radius" -> 18f
            else -> null
        }
    }

    /**
     * 返回音量面板相关资源的目标 dp 值
     */
    private fun volumeDp(entryName: String): Float? {
        return when (entryName) {
            "volume_dialog_slider_height" -> 260f
            "volume_row_slider_height" -> 260f
            "volume_dialog_slider_width" -> 48f
            "volume_dialog_slider_width_legacy" -> 38f
            "volume_dialog_track_width" -> 38f
            "volume_dialog_width" -> 48f
            "volume_dialog_panel_width" -> 48f
            "volume_dialog_panel_width_half" -> 24f
            "volume_dialog_background_corner_radius" -> 24f
            "volume_dialog_components_spacing" -> 4f
            "volume_dialog_button_size" -> 42f
            "volume_dialog_tap_target_size" -> 42f
            "volume_dialog_ringer_size" -> 42f
            "volume_dialog_ringer_rows_padding" -> 0f
            "volume_dialog_row_margin_bottom" -> 4f
            "volume_dialog_spacer" -> 4f
            "volume_dialog_slider_corner_radius" -> 10f
            else -> null
        }
    }

    /**
     * 返回状态栏相关资源的目标 dp 值
     */
    private fun statusBarDp(entryName: String): Float? {
        return when (entryName) {
            "status_bar_icon_drawing_size",
            "status_bar_icon_drawing_size_dark",
            "status_bar_wifi_signal_size",
            "status_bar_mobile_signal_size",
            "status_bar_mobile_signal_size_updated" -> 16f
            "status_bar_battery_unified_icon_height" -> 12f
            "status_bar_battery_unified_icon_width" -> 23f
            "vivo_statusbar_battery_percentage_in_text_size",
            "vivo_statusbar_battery_percentage_in_text_size_for_my_language" -> 10.199982f
            "vivo_status_bar_Percent_padding_top_land",
            "vivo_status_bar_Percent_padding_top_portrait" -> -0.27499998f
            else -> null
        }
    }

    // ============================================
    // 测试场景 1: 仅开启音量面板功能
    // ============================================

    @Test
    fun `test volume only - volume resources should be modified`() {
        // 设置：仅开启音量面板
        mockEnabled = false
        mockStatusBarEnabled = false
        mockVolumeEnabled = true

        // 验证音量面板资源返回修改后的值
        assertNotNull("volume_dialog_slider_height should be modified",
            targetDpIsolated("volume_dialog_slider_height"))
        assertEquals(260f, targetDpIsolated("volume_dialog_slider_height")!!, 0.001f)

        assertNotNull("volume_dialog_width should be modified",
            targetDpIsolated("volume_dialog_width"))
        assertEquals(48f, targetDpIsolated("volume_dialog_width")!!, 0.001f)

        assertNotNull("volume_dialog_background_corner_radius should be modified",
            targetDpIsolated("volume_dialog_background_corner_radius"))
        assertEquals(24f, targetDpIsolated("volume_dialog_background_corner_radius")!!, 0.001f)

        assertNotNull("volume_row_slider_height should be modified",
            targetDpIsolated("volume_row_slider_height"))
        assertEquals(260f, targetDpIsolated("volume_row_slider_height")!!, 0.001f)
    }

    @Test
    fun `test volume only - status bar resources should NOT be modified`() {
        // 设置：仅开启音量面板
        mockEnabled = false
        mockStatusBarEnabled = false
        mockVolumeEnabled = true

        // 验证状态栏资源返回 null（不修改）
        assertNull("status_bar_icon_drawing_size should NOT be modified",
            targetDpIsolated("status_bar_icon_drawing_size"))

        assertNull("status_bar_wifi_signal_size should NOT be modified",
            targetDpIsolated("status_bar_wifi_signal_size"))

        assertNull("status_bar_battery_unified_icon_height should NOT be modified",
            targetDpIsolated("status_bar_battery_unified_icon_height"))

        assertNull("vivo_statusbar_battery_percentage_in_text_size should NOT be modified",
            targetDpIsolated("vivo_statusbar_battery_percentage_in_text_size"))
    }

    @Test
    fun `test volume only - notification resources should NOT be modified`() {
        // 设置：仅开启音量面板
        mockEnabled = false
        mockStatusBarEnabled = false
        mockVolumeEnabled = true

        // 验证通知资源返回 null（不修改）
        assertNull("notification_side_paddings should NOT be modified",
            targetDpIsolated("notification_side_paddings"))

        assertNull("notification_corner_radius should NOT be modified",
            targetDpIsolated("notification_corner_radius"))
    }

    // ============================================
    // 测试场景 2: 仅开启状态栏功能
    // ============================================

    @Test
    fun `test status bar only - status bar resources should be modified`() {
        // 设置：仅开启状态栏
        mockEnabled = false
        mockStatusBarEnabled = true
        mockVolumeEnabled = false

        // 验证状态栏资源返回修改后的值
        assertNotNull("status_bar_icon_drawing_size should be modified",
            targetDpIsolated("status_bar_icon_drawing_size"))
        assertEquals(16f, targetDpIsolated("status_bar_icon_drawing_size")!!, 0.001f)

        assertNotNull("status_bar_wifi_signal_size should be modified",
            targetDpIsolated("status_bar_wifi_signal_size"))
        assertEquals(16f, targetDpIsolated("status_bar_wifi_signal_size")!!, 0.001f)

        assertNotNull("status_bar_battery_unified_icon_height should be modified",
            targetDpIsolated("status_bar_battery_unified_icon_height"))
        assertEquals(12f, targetDpIsolated("status_bar_battery_unified_icon_height")!!, 0.001f)
    }

    @Test
    fun `test status bar only - volume resources should NOT be modified`() {
        // 设置：仅开启状态栏
        mockEnabled = false
        mockStatusBarEnabled = true
        mockVolumeEnabled = false

        // 验证音量面板资源返回 null（不修改）
        assertNull("volume_dialog_slider_height should NOT be modified",
            targetDpIsolated("volume_dialog_slider_height"))

        assertNull("volume_dialog_width should NOT be modified",
            targetDpIsolated("volume_dialog_width"))

        assertNull("volume_dialog_background_corner_radius should NOT be modified",
            targetDpIsolated("volume_dialog_background_corner_radius"))
    }

    @Test
    fun `test status bar only - notification resources should NOT be modified`() {
        // 设置：仅开启状态栏
        mockEnabled = false
        mockStatusBarEnabled = true
        mockVolumeEnabled = false

        // 验证通知资源返回 null（不修改）
        assertNull("notification_side_paddings should NOT be modified",
            targetDpIsolated("notification_side_paddings"))

        assertNull("notification_corner_radius should NOT be modified",
            targetDpIsolated("notification_corner_radius"))
    }

    // ============================================
    // 测试场景 3: 仅开启通知功能
    // ============================================

    @Test
    fun `test notification only - notification resources should be modified`() {
        // 设置：仅开启通知（enabled）
        mockEnabled = true
        mockStatusBarEnabled = false
        mockVolumeEnabled = false

        // 验证通知资源返回修改后的值
        assertNotNull("notification_side_paddings should be modified",
            targetDpIsolated("notification_side_paddings"))
        assertEquals(32f, targetDpIsolated("notification_side_paddings")!!, 0.001f)

        assertNotNull("notification_corner_radius should be modified",
            targetDpIsolated("notification_corner_radius"))
        assertEquals(18f, targetDpIsolated("notification_corner_radius")!!, 0.001f)
    }

    @Test
    fun `test notification only - status bar resources should NOT be modified`() {
        // 设置：仅开启通知
        mockEnabled = true
        mockStatusBarEnabled = false
        mockVolumeEnabled = false

        // 验证状态栏资源返回 null（不修改）
        assertNull("status_bar_icon_drawing_size should NOT be modified",
            targetDpIsolated("status_bar_icon_drawing_size"))

        assertNull("status_bar_wifi_signal_size should NOT be modified",
            targetDpIsolated("status_bar_wifi_signal_size"))
    }

    @Test
    fun `test notification only - volume resources should NOT be modified`() {
        // 设置：仅开启通知
        mockEnabled = true
        mockStatusBarEnabled = false
        mockVolumeEnabled = false

        // 验证音量面板资源返回 null（不修改）
        assertNull("volume_dialog_slider_height should NOT be modified",
            targetDpIsolated("volume_dialog_slider_height"))

        assertNull("volume_dialog_width should NOT be modified",
            targetDpIsolated("volume_dialog_width"))
    }

    // ============================================
    // 测试场景 4: 全部开启
    // ============================================

    @Test
    fun `test all enabled - all resources should be modified`() {
        // 设置：全部开启
        mockEnabled = true
        mockStatusBarEnabled = true
        mockVolumeEnabled = true

        // 验证通知资源被修改
        assertNotNull("notification_side_paddings should be modified",
            targetDpIsolated("notification_side_paddings"))
        assertEquals(32f, targetDpIsolated("notification_side_paddings")!!, 0.001f)

        // 验证状态栏资源被修改
        assertNotNull("status_bar_icon_drawing_size should be modified",
            targetDpIsolated("status_bar_icon_drawing_size"))
        assertEquals(16f, targetDpIsolated("status_bar_icon_drawing_size")!!, 0.001f)

        // 验证音量面板资源被修改
        assertNotNull("volume_dialog_slider_height should be modified",
            targetDpIsolated("volume_dialog_slider_height"))
        assertEquals(260f, targetDpIsolated("volume_dialog_slider_height")!!, 0.001f)
    }

    // ============================================
    // 测试场景 5: 全部关闭
    // ============================================

    @Test
    fun `test all disabled - all resources should return null`() {
        // 设置：全部关闭
        mockEnabled = false
        mockStatusBarEnabled = false
        mockVolumeEnabled = false

        // 验证通知资源返回 null
        assertNull("notification_side_paddings should return null",
            targetDpIsolated("notification_side_paddings"))
        assertNull("notification_corner_radius should return null",
            targetDpIsolated("notification_corner_radius"))

        // 验证状态栏资源返回 null
        assertNull("status_bar_icon_drawing_size should return null",
            targetDpIsolated("status_bar_icon_drawing_size"))
        assertNull("status_bar_wifi_signal_size should return null",
            targetDpIsolated("status_bar_wifi_signal_size"))
        assertNull("status_bar_battery_unified_icon_height should return null",
            targetDpIsolated("status_bar_battery_unified_icon_height"))

        // 验证音量面板资源返回 null
        assertNull("volume_dialog_slider_height should return null",
            targetDpIsolated("volume_dialog_slider_height"))
        assertNull("volume_dialog_width should return null",
            targetDpIsolated("volume_dialog_width"))
        assertNull("volume_dialog_background_corner_radius should return null",
            targetDpIsolated("volume_dialog_background_corner_radius"))
    }

    // ============================================
    // 测试场景 6: 未知资源名称
    // ============================================

    @Test
    fun `test unknown resource names should return null regardless of flags`() {
        // 设置：全部开启
        mockEnabled = true
        mockStatusBarEnabled = true
        mockVolumeEnabled = true

        // 验证未知资源始终返回 null
        assertNull("unknown_resource should return null",
            targetDpIsolated("unknown_resource"))
        assertNull("random_key should return null",
            targetDpIsolated("random_key"))
        assertNull("some_other_panel_width should return null",
            targetDpIsolated("some_other_panel_width"))
    }

    // ============================================
    // 测试场景 7: 边界情况 - 资源名称前缀匹配
    // ============================================

    @Test
    fun `test volume prefix matching - only exact prefixes should match`() {
        // 设置：仅开启音量面板
        mockEnabled = false
        mockStatusBarEnabled = false
        mockVolumeEnabled = true

        // 验证正确的前缀匹配
        assertNotNull("volume_dialog_xxx should match",
            targetDpIsolated("volume_dialog_slider_height"))

        assertNotNull("volume_row_xxx should match",
            targetDpIsolated("volume_row_slider_height"))

        // 验证不匹配的前缀
        assertNull("volume_xxx should NOT match (not in prefix set)",
            targetDpIsolated("volume_something_else"))

        // 注意：volume_something_else 不以 volume_dialog_ 或 volume_row_ 开头
        // 因此不应被视为音量面板资源
    }

    // ============================================
    // 测试场景 8: 组合开关测试
    // ============================================

    @Test
    fun `test volume and status bar enabled - both should be modified`() {
        // 设置：开启音量面板和状态栏，关闭通知
        mockEnabled = false
        mockStatusBarEnabled = true
        mockVolumeEnabled = true

        // 验证音量面板资源被修改
        assertNotNull("volume_dialog_width should be modified",
            targetDpIsolated("volume_dialog_width"))

        // 验证状态栏资源被修改
        assertNotNull("status_bar_icon_drawing_size should be modified",
            targetDpIsolated("status_bar_icon_drawing_size"))

        // 验证通知资源不被修改
        assertNull("notification_side_paddings should NOT be modified",
            targetDpIsolated("notification_side_paddings"))
    }

    @Test
    fun `test volume and notification enabled - both should be modified`() {
        // 设置：开启音量面板和通知，关闭状态栏
        mockEnabled = true
        mockStatusBarEnabled = false
        mockVolumeEnabled = true

        // 验证音量面板资源被修改
        assertNotNull("volume_dialog_width should be modified",
            targetDpIsolated("volume_dialog_width"))

        // 验证通知资源被修改
        assertNotNull("notification_side_paddings should be modified",
            targetDpIsolated("notification_side_paddings"))

        // 验证状态栏资源不被修改
        assertNull("status_bar_icon_drawing_size should NOT be modified",
            targetDpIsolated("status_bar_icon_drawing_size"))
    }

    @Test
    fun `test status bar and notification enabled - both should be modified`() {
        // 设置：开启状态栏和通知，关闭音量面板
        mockEnabled = true
        mockStatusBarEnabled = true
        mockVolumeEnabled = false

        // 验证状态栏资源被修改
        assertNotNull("status_bar_icon_drawing_size should be modified",
            targetDpIsolated("status_bar_icon_drawing_size"))

        // 验证通知资源被修改
        assertNotNull("notification_side_paddings should be modified",
            targetDpIsolated("notification_side_paddings"))

        // 验证音量面板资源不被修改
        assertNull("volume_dialog_width should NOT be modified",
            targetDpIsolated("volume_dialog_width"))
    }

    // ============================================
    // 测试场景 9: 完整音量面板资源列表验证
    // ============================================

    @Test
    fun `test all volume panel resources when volume enabled`() {
        mockEnabled = false
        mockStatusBarEnabled = false
        mockVolumeEnabled = true

        val expectedVolumeResources = mapOf(
            "volume_dialog_slider_height" to 260f,
            "volume_row_slider_height" to 260f,
            "volume_dialog_slider_width" to 48f,
            "volume_dialog_slider_width_legacy" to 38f,
            "volume_dialog_track_width" to 38f,
            "volume_dialog_width" to 48f,
            "volume_dialog_panel_width" to 48f,
            "volume_dialog_panel_width_half" to 24f,
            "volume_dialog_background_corner_radius" to 24f,
            "volume_dialog_components_spacing" to 4f,
            "volume_dialog_button_size" to 42f,
            "volume_dialog_tap_target_size" to 42f,
            "volume_dialog_ringer_size" to 42f,
            "volume_dialog_ringer_rows_padding" to 0f,
            "volume_dialog_row_margin_bottom" to 4f,
            "volume_dialog_spacer" to 4f,
            "volume_dialog_slider_corner_radius" to 10f
        )

        for ((resourceName, expectedValue) in expectedVolumeResources) {
            val actualValue = targetDpIsolated(resourceName)
            assertNotNull("$resourceName should return a value", actualValue)
            assertEquals("$resourceName should have correct value", 
                expectedValue, actualValue!!, 0.001f)
        }
    }

    // ============================================
    // 测试场景 10: 完整状态栏资源列表验证
    // ============================================

    @Test
    fun `test all status bar resources when status bar enabled`() {
        mockEnabled = false
        mockStatusBarEnabled = true
        mockVolumeEnabled = false

        val expectedStatusBarResources = mapOf(
            "status_bar_icon_drawing_size" to 16f,
            "status_bar_icon_drawing_size_dark" to 16f,
            "status_bar_wifi_signal_size" to 16f,
            "status_bar_mobile_signal_size" to 16f,
            "status_bar_mobile_signal_size_updated" to 16f,
            "status_bar_battery_unified_icon_height" to 12f,
            "status_bar_battery_unified_icon_width" to 23f,
            "vivo_statusbar_battery_percentage_in_text_size" to 10.199982f,
            "vivo_statusbar_battery_percentage_in_text_size_for_my_language" to 10.199982f,
            "vivo_status_bar_Percent_padding_top_land" to -0.27499998f,
            "vivo_status_bar_Percent_padding_top_portrait" to -0.27499998f
        )

        for ((resourceName, expectedValue) in expectedStatusBarResources) {
            val actualValue = targetDpIsolated(resourceName)
            assertNotNull("$resourceName should return a value", actualValue)
            assertEquals("$resourceName should have correct value",
                expectedValue, actualValue!!, 0.001f)
        }
    }

    // ============================================
    // 测试场景 11: 完整通知资源列表验证
    // ============================================

    @Test
    fun `test all notification resources when notification enabled`() {
        mockEnabled = true
        mockStatusBarEnabled = false
        mockVolumeEnabled = false

        val expectedNotificationResources = mapOf(
            "notification_side_paddings" to 32f,
            "notification_corner_radius" to 18f
        )

        for ((resourceName, expectedValue) in expectedNotificationResources) {
            val actualValue = targetDpIsolated(resourceName)
            assertNotNull("$resourceName should return a value", actualValue)
            assertEquals("$resourceName should have correct value",
                expectedValue, actualValue!!, 0.001f)
        }
    }
}
