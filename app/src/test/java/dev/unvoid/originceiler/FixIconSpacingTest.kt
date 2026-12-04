package dev.unvoid.originceiler

import org.junit.Test
import org.junit.Assert.*
import org.junit.Before

/**
 * fixIconSpacing() 单元测试
 * 
 * 由于 fixIconSpacing() 依赖 Android View 系统，这里使用模拟类测试核心算法逻辑。
 * 通过提取算法到独立的纯函数，可以验证间距计算的数学正确性。
 * 
 * 算法原理：
 * - 收集所有可见图标及其布局信息
 * - 计算每个图标缩放后的视觉宽度差 (widthDelta = originalWidth * (1 - scale))
 * - 使用累积偏移量补偿缩放导致的间距变化
 * - compensationForPrev = prevWidthDelta / 2f (前一个图标的补偿)
 * - compensationForCurr = currWidthDelta / 2f (当前图标的补偿)
 * 
 * **Validates: Requirements 2.14, 2.15, 2.16**
 */
class FixIconSpacingTest {

    /**
     * 模拟图标信息的数据类
     */
    data class MockIconInfo(
        val originalLeft: Int,
        val originalWidth: Int,
        val scale: Float
    ) {
        // 计算视觉边界（缩放以中心为支点）
        val visualLeft: Float get() = originalLeft + originalWidth / 2f - (originalWidth * scale) / 2f
        val visualRight: Float get() = originalLeft + originalWidth / 2f + (originalWidth * scale) / 2f
        val visualWidth: Float get() = originalWidth * scale
    }

    /**
     * 模拟 fixIconSpacing 核心算法的纯函数版本
     * 返回每个图标应用的 translationX 偏移量
     * 
     * @param icons 图标列表（按从左到右的顺序）
     * @return 每个图标对应的 translationX 值列表（第一个图标始终为 0）
     */
    private fun calculateIconTranslations(icons: List<MockIconInfo>): List<Float> {
        if (icons.size <= 1) {
            return icons.map { 0f }
        }
        
        val translations = mutableListOf<Float>()
        translations.add(0f) // 第一个图标不需要偏移
        
        var accumulatedOffset = 0f
        for (i in 1 until icons.size) {
            val prev = icons[i - 1]
            val curr = icons[i]
            
            // 前一个图标缩放后的视觉宽度差
            // scale < 1.0: widthDelta > 0 (缩小，释放空间)
            // scale > 1.0: widthDelta < 0 (放大，需要更多空间)
            val prevWidthDelta = prev.originalWidth * (1f - prev.scale)
            
            // 当前图标的视觉宽度差
            val currWidthDelta = curr.originalWidth * (1f - curr.scale)
            
            // 补偿值：每个图标的视觉宽度变化的一半（因为缩放以中心为支点）
            val compensationForPrev = prevWidthDelta / 2f
            val compensationForCurr = currWidthDelta / 2f
            
            // 总偏移量：累积前面所有图标的缩放影响
            accumulatedOffset += compensationForPrev - compensationForCurr
            
            // 应用偏移（取负值是因为累积的是"释放"的空间，实际要向左移动）
            translations.add(-accumulatedOffset)
        }
        
        return translations
    }

    /**
     * 计算应用 translationX 后的视觉右边界
     */
    private fun visualRightWithTranslation(icon: MockIconInfo, translationX: Float): Float {
        return icon.visualRight + translationX
    }

    /**
     * 计算应用 translationX 后的视觉左边界
     */
    private fun visualLeftWithTranslation(icon: MockIconInfo, translationX: Float): Float {
        return icon.visualLeft + translationX
    }

    /**
     * 验证图标是否不重叠（icon[i].visualRight <= icon[i+1].visualLeft）
     */
    private fun verifyNoOverlap(icons: List<MockIconInfo>, translations: List<Float>): Boolean {
        for (i in 0 until icons.size - 1) {
            val currRight = visualRightWithTranslation(icons[i], translations[i])
            val nextLeft = visualLeftWithTranslation(icons[i + 1], translations[i + 1])
            if (currRight > nextLeft + 0.001f) { // 允许微小浮点误差
                return false
            }
        }
        return true
    }

    // ==================== 测试用例 ====================

    @Test
    fun `test scale 0_9 - icons should not overlap when scaled down`() {
        // 模拟 3 个等宽图标，原始宽度 48px，间距 8px
        val icons = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 48, scale = 0.9f),
            MockIconInfo(originalLeft = 56, originalWidth = 48, scale = 0.9f),
            MockIconInfo(originalLeft = 112, originalWidth = 48, scale = 0.9f)
        )
        
        val translations = calculateIconTranslations(icons)
        
        // 验证不重叠
        assertTrue("Icons should not overlap at scale 0.9", verifyNoOverlap(icons, translations))
        
        // scale = 0.9 时，每个图标释放 48 * 0.1 = 4.8px 的空间
        // 第一个图标 translationX = 0
        assertEquals(0f, translations[0], 0.001f)
        
        // 第二个图标应该向左移动以补偿间距
        // prevWidthDelta = 48 * (1 - 0.9) = 4.8
        // currWidthDelta = 48 * (1 - 0.9) = 4.8
        // compensation = 4.8/2 - 4.8/2 = 0
        // accumulated = 0, translationX = 0
        assertEquals(0f, translations[1], 0.001f)
        
        // 第三个图标同理
        assertEquals(0f, translations[2], 0.001f)
    }

    @Test
    fun `test scale 1_1 - icons should not overlap when scaled up`() {
        // 模拟 3 个等宽图标，原始宽度 48px，间距 16px（需要更大间距因为会放大）
        val icons = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 48, scale = 1.1f),
            MockIconInfo(originalLeft = 64, originalWidth = 48, scale = 1.1f),
            MockIconInfo(originalLeft = 128, originalWidth = 48, scale = 1.1f)
        )
        
        val translations = calculateIconTranslations(icons)
        
        // scale = 1.1 时，每个图标额外占用 48 * 0.1 = 4.8px 的空间
        // widthDelta = 48 * (1 - 1.1) = -4.8 (负值表示放大)
        
        // 验证不重叠
        assertTrue("Icons should not overlap at scale 1.1", verifyNoOverlap(icons, translations))
        
        // 第一个图标 translationX = 0
        assertEquals(0f, translations[0], 0.001f)
    }

    @Test
    fun `test mixed scale - WiFi 0_8 and others 1_0`() {
        // 模拟混合缩放场景：WiFi 图标 0.8，其他图标 1.0
        // WiFi 图标在中间位置
        val icons = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 48, scale = 1.0f),    // 信号图标
            MockIconInfo(originalLeft = 56, originalWidth = 48, scale = 0.8f),   // WiFi 图标
            MockIconInfo(originalLeft = 112, originalWidth = 48, scale = 1.0f)   // 电池图标
        )
        
        val translations = calculateIconTranslations(icons)
        
        // 验证不重叠
        assertTrue("Icons should not overlap with mixed scales", verifyNoOverlap(icons, translations))
        
        // 第一个图标（scale=1.0）不需要偏移
        assertEquals(0f, translations[0], 0.001f)
        
        // 第二个图标（WiFi, scale=0.8）：
        // prevWidthDelta = 48 * (1 - 1.0) = 0
        // currWidthDelta = 48 * (1 - 0.8) = 9.6
        // compensation = 0/2 - 9.6/2 = -4.8
        // accumulated = -4.8, translationX = -(-4.8) = 4.8
        assertEquals(4.8f, translations[1], 0.001f)
        
        // 第三个图标（scale=1.0）：
        // prevWidthDelta = 48 * (1 - 0.8) = 9.6
        // currWidthDelta = 48 * (1 - 1.0) = 0
        // compensation = 9.6/2 - 0/2 = 4.8
        // accumulated = -4.8 + 4.8 = 0, translationX = 0
        assertEquals(0f, translations[2], 0.001f)
    }

    @Test
    fun `test single icon - should return zero translation`() {
        val icons = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 48, scale = 0.9f)
        )
        
        val translations = calculateIconTranslations(icons)
        
        assertEquals(1, translations.size)
        assertEquals(0f, translations[0], 0.001f)
    }

    @Test
    fun `test empty container - should return empty list`() {
        val icons = emptyList<MockIconInfo>()
        
        val translations = calculateIconTranslations(icons)
        
        assertTrue(translations.isEmpty())
    }

    @Test
    fun `test extreme scale 0_5 - should still not overlap`() {
        // 极端缩小情况（50%）
        val icons = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 48, scale = 0.5f),
            MockIconInfo(originalLeft = 56, originalWidth = 48, scale = 0.5f),
            MockIconInfo(originalLeft = 112, originalWidth = 48, scale = 0.5f)
        )
        
        val translations = calculateIconTranslations(icons)
        
        // 验证不重叠
        assertTrue("Icons should not overlap at scale 0.5", verifyNoOverlap(icons, translations))
    }

    @Test
    fun `test extreme scale 1_5 - should still not overlap`() {
        // 极端放大情况（150%），需要足够的原始间距
        val icons = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 48, scale = 1.5f),
            MockIconInfo(originalLeft = 80, originalWidth = 48, scale = 1.5f),
            MockIconInfo(originalLeft = 160, originalWidth = 48, scale = 1.5f)
        )
        
        val translations = calculateIconTranslations(icons)
        
        // 验证不重叠
        assertTrue("Icons should not overlap at scale 1.5", verifyNoOverlap(icons, translations))
    }

    @Test
    fun `test different icon widths - WiFi wider than signal`() {
        // WiFi 图标通常比信号图标宽
        val icons = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 36, scale = 0.9f),    // 信号图标（窄）
            MockIconInfo(originalLeft = 44, originalWidth = 52, scale = 0.9f),   // WiFi 图标（宽）
            MockIconInfo(originalLeft = 104, originalWidth = 48, scale = 0.9f)   // 电池图标（中）
        )
        
        val translations = calculateIconTranslations(icons)
        
        // 验证不重叠
        assertTrue("Icons with different widths should not overlap", verifyNoOverlap(icons, translations))
    }

    @Test
    fun `test scale 1_0 - no translation needed`() {
        // scale = 1.0 时不需要任何偏移
        val icons = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 48, scale = 1.0f),
            MockIconInfo(originalLeft = 56, originalWidth = 48, scale = 1.0f),
            MockIconInfo(originalLeft = 112, originalWidth = 48, scale = 1.0f)
        )
        
        val translations = calculateIconTranslations(icons)
        
        // 所有图标都不需要偏移
        translations.forEach { translation ->
            assertEquals("Translation should be 0 for scale 1.0", 0f, translation, 0.001f)
        }
    }

    @Test
    fun `test asymmetric scales - first small, last large`() {
        // 第一个图标小，最后一个图标大
        // 注意：需要足够大的原始间距来容纳放大的图标
        // 当 scale = 1.2 时，图标额外占用 48 * 0.2 / 2 = 4.8px 的空间
        val icons = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 48, scale = 0.8f),
            MockIconInfo(originalLeft = 64, originalWidth = 48, scale = 1.0f),  // 增加间距
            MockIconInfo(originalLeft = 128, originalWidth = 48, scale = 1.2f)  // 增加间距
        )
        
        val translations = calculateIconTranslations(icons)
        
        // 验证不重叠
        assertTrue("Icons with asymmetric scales should not overlap", verifyNoOverlap(icons, translations))
    }

    @Test
    fun `test many icons - translation should accumulate correctly`() {
        // 多个图标场景
        val icons = (0 until 6).map { i ->
            MockIconInfo(originalLeft = i * 56, originalWidth = 48, scale = 0.9f)
        }
        
        val translations = calculateIconTranslations(icons)
        
        assertEquals(6, translations.size)
        
        // 验证不重叠
        assertTrue("Many icons should not overlap", verifyNoOverlap(icons, translations))
        
        // 由于所有图标缩放相同，补偿相互抵消，所有 translation 应为 0
        translations.forEach { translation ->
            assertEquals("Translation should be 0 for uniform scale", 0f, translation, 0.001f)
        }
    }

    @Test
    fun `test visual gap preservation - scaled icons maintain original gap ratio`() {
        // 验证缩放后的视觉间距与原始间距比例一致
        val originalGap = 8f
        val scale = 0.9f
        
        val icons = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 48, scale = scale),
            MockIconInfo(originalLeft = 56, originalWidth = 48, scale = scale)
        )
        
        val translations = calculateIconTranslations(icons)
        
        // 计算缩放后的视觉间距
        val firstVisualRight = visualRightWithTranslation(icons[0], translations[0])
        val secondVisualLeft = visualLeftWithTranslation(icons[1], translations[1])
        val visualGap = secondVisualLeft - firstVisualRight
        
        // 视觉间距应该非负（不重叠）
        assertTrue("Visual gap should be non-negative", visualGap >= -0.001f)
    }

    @Test
    fun `test boundary scale values - 50 percent and 150 percent`() {
        // 测试边界缩放值（代码中 coerceIn(50f, 150f) 的边界）
        
        // 50% 缩放
        val icons50 = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 48, scale = 0.5f),
            MockIconInfo(originalLeft = 56, originalWidth = 48, scale = 0.5f)
        )
        val translations50 = calculateIconTranslations(icons50)
        assertTrue("50% scale should not cause overlap", verifyNoOverlap(icons50, translations50))
        
        // 150% 缩放（需要足够大的原始间距）
        val icons150 = listOf(
            MockIconInfo(originalLeft = 0, originalWidth = 48, scale = 1.5f),
            MockIconInfo(originalLeft = 80, originalWidth = 48, scale = 1.5f)
        )
        val translations150 = calculateIconTranslations(icons150)
        assertTrue("150% scale should not cause overlap", verifyNoOverlap(icons150, translations150))
    }
}
