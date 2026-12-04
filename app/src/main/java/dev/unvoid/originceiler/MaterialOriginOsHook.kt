package dev.unvoid.originceiler

import android.app.Application
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import android.widget.ImageView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

class MaterialOriginOsHook {
    fun install(classLoader: ClassLoader) {
        if (!installed.compareAndSet(false, true)) return
        hookDimension("getDimension") { value -> value }
        hookDimension("getDimensionPixelSize") { value ->
            value.roundToInt().let { rounded ->
                when {
                    rounded != 0 -> rounded
                    value > 0f -> 1
                    value < 0f -> -1
                    else -> 0
                }
            }
        }
        hookDimension("getDimensionPixelOffset") { value -> value.toInt() }
        hookDrawable("getDrawable")
        hookDrawable("getDrawableForDensity")
        hookColor("getColor", false)
        hookColor("getColorStateList", true)
        hookMobileTypeLayout()
        hookDynamicBattery(classLoader)
        MaterialOriginOsVolumeHook().install(classLoader)
    }

    private fun hookDynamicBattery(classLoader: ClassLoader) {
        val batteryClass = runCatching {
            Class.forName("com.vivo.systemui.battery.VivoHorBatteryIconView", false, classLoader)
        }.getOrNull() ?: return
        val customField = generateSequence(batteryClass as Class<*>?) { it.superclass }
            .mapNotNull { type -> runCatching { type.getDeclaredField("mHasCusBatteryIcon") }.getOrNull() }
            .firstOrNull()
            ?.apply { isAccessible = true }
            ?: return
        XposedBridge.hookAllMethods(batteryClass, "hasCustomizedBatteryIcon", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!statusBarEnabled()) return
                customField.setBoolean(param.thisObject, false)
            }
        })
    }

    private fun hookMobileTypeLayout() {
        XposedBridge.hookAllMethods(ImageView::class.java, "setImageDrawable", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!statusBarEnabled()) return
                val view = param.thisObject as? ImageView ?: return
                val name = systemUiEntryName(view.resources, view.id) ?: return
                if (name in hiddenStatusViews) view.visibility = View.GONE
            }
        })
        XposedBridge.hookAllMethods(View::class.java, "setVisibility", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!statusBarEnabled()) return
                val view = param.thisObject as? View ?: return
                val name = systemUiEntryName(view.resources, view.id) ?: return
                if (name in hiddenStatusViews) param.args[0] = View.GONE
            }
        })
    }

    private fun hookColor(methodName: String, stateList: Boolean) {
        XposedBridge.hookAllMethods(Resources::class.java, methodName, object : XC_MethodHook(Int.MAX_VALUE) {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!statusBarEnabled() && !volumeEnabled()) return
                val resources = param.thisObject as? Resources ?: return
                val id = param.args.firstOrNull() as? Int ?: return
                val color = materialColor(resources, id) ?: return
                param.result = if (stateList) ColorStateList.valueOf(color) else color
            }
        })
    }

    private fun materialColor(resources: Resources, id: Int): Int? {
        val name = systemUiEntryName(resources, id) ?: return null
        if (volumeEnabled() && name in setOf("volume_dialog_background_color", "volume_dialog_background_color_above_blur")) {
            val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            return if (night) 0xff111217.toInt() else 0xfffcf9ff.toInt()
        }
        if (!name.contains("battery") && !name.contains("batterymeter")) return null
        return when {
            name.contains("level_low") || name.contains("lev_color_low") || name.contains("low_battery") -> 0xffff0e01.toInt()
            name.contains("save_mode") || name.contains("saver") -> 0xffffc917.toInt()
            name.contains("engine_charge") || name.contains("flash") || name.contains("level_charge") -> 0xff18cc47.toInt()
            else -> null
        }
    }

    private fun hookDrawable(methodName: String) {
        XposedBridge.hookAllMethods(Resources::class.java, methodName, object : XC_MethodHook(Int.MAX_VALUE) {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!statusBarEnabled() && !volumeEnabled()) return
                val resources = param.thisObject as? Resources ?: return
                val id = param.args.firstOrNull() as? Int ?: return
                val entryName = systemUiEntryName(resources, id) ?: return
                if (entryName.startsWith("vivo_wifi_activity_")) {
                    param.result = transparentDrawable(resources)
                    return
                }
                val battery = batteryDrawable(resources, entryName)
                if (battery != null) {
                    param.result = battery
                    return
                }
                val sourceName = statusBarDrawable(entryName) ?: return
                val replacement = moduleDrawable(sourceName) ?: return
                param.result = fitToSlot(param.result as? Drawable, replacement)
            }
        })
    }

    /**
     * 状态栏图标的槽位是按 vivo 原图的尺寸算的。替换图比原图大时，vivo 的线性布局会把它们
     * 顶到一起（看起来就是「图标挤在一起」）；按原图尺寸把多出来的部分收进去，图标就还在
     * 自己那一格里，功能不变。
     */
    private fun fitToSlot(original: Drawable?, replacement: Drawable): Drawable {
        original ?: return replacement
        val ow = original.intrinsicWidth
        val oh = original.intrinsicHeight
        val rw = replacement.intrinsicWidth
        val rh = replacement.intrinsicHeight
        if (ow <= 0 || oh <= 0 || rw <= 0 || rh <= 0) return replacement
        if (rw <= ow && rh <= oh) return replacement
        val dx = ((rw - ow) / 2f).roundToInt().coerceAtLeast(0)
        val dy = ((rh - oh) / 2f).roundToInt().coerceAtLeast(0)
        return InsetDrawable(replacement, dx, dy, dx, dy)
    }

    private fun transparentDrawable(resources: Resources): Drawable {
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        bitmap.density = resources.displayMetrics.densityDpi
        return BitmapDrawable(resources, bitmap)
    }

    private fun batteryDrawable(resources: Resources, entryName: String): Drawable? {
        val baseLevel = when (entryName) {
            "vivo_battery" -> 0f
            "vivo_battery_full_icon" -> 1f
            else -> null
        }
        if (baseLevel != null) {
            return renderBattery(resources, baseLevel, 0, false)
        }
        if (!batteryPrefixes.any(entryName::startsWith)) return null
        val indexedLevel = batteryLevel.find(entryName)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val staticLevel = batteryStatic.containsMatchIn(entryName)
        if (indexedLevel == null && !staticLevel) return null
        val index = indexedLevel ?: 19
        val chargeStyle = when {
            entryName.contains("percent_in") -> 0
            entryName.contains("flash") || entryName.contains("engine") || entryName.contains("direct") -> 2
            entryName.contains("charge") -> 1
            else -> 0
        }
        return renderBattery(
            resources,
            ((index + 1) / 20f).coerceIn(0f, 1f),
            chargeStyle,
            entryName.endsWith("_white")
        )
    }

    private fun renderBattery(resources: Resources, level: Float, chargeStyle: Int, white: Boolean): Drawable {
        val source = MaterialStatusBatteryDrawable(resources.displayMetrics.density, level, chargeStyle, white)
        val width = source.intrinsicWidth.coerceAtLeast(1)
        val height = source.intrinsicHeight.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        source.setBounds(0, 0, width, height)
        source.draw(Canvas(bitmap))
        return BitmapDrawable(resources, bitmap)
    }

    private fun moduleDrawable(sourceName: String): Drawable? {
        val application = currentApplication() ?: return null
        val context = moduleContext ?: runCatching {
            application.createPackageContext(MODULE_PACKAGE, Context.CONTEXT_IGNORE_SECURITY)
        }.getOrNull()?.also { moduleContext = it } ?: return null
        val name = "material_originos_$sourceName"
        val id = drawableIds.getOrPut(name) {
            context.resources.getIdentifier(name, "drawable", MODULE_PACKAGE)
        }
        if (id == 0) return null
        val source = runCatching { context.resources.getDrawable(id, null).mutate() }.getOrNull() ?: return null
        if (source is BitmapDrawable) return source
        val width = source.intrinsicWidth.coerceAtLeast(1)
        val height = source.intrinsicHeight.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        source.setBounds(0, 0, width, height)
        source.draw(Canvas(bitmap))
        val cropDp = mobileTypeCropDp[sourceName]
        val result = if (cropDp != null) {
            val cropWidth = (cropDp * context.resources.displayMetrics.density).roundToInt().coerceIn(1, width)
            Bitmap.createBitmap(bitmap, 0, 0, cropWidth, height)
        } else {
            bitmap
        }
        return BitmapDrawable(context.resources, result)
    }

    private fun statusBarDrawable(entryName: String): String? {
        if (entryName in originalDrawables) return entryName
        wifiLevel.matchEntire(entryName)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            return "stat_signal_wifi_signal_${(it + 1).coerceIn(1, 4)}"
        }
        mobileLevel.matchEntire(entryName)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            return "stat_signal_signal_lte_single_${it.coerceIn(0, 4)}"
        }
        unavailableWifiLevel.matchEntire(entryName)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            return "stat_signal_wifi_signal_0"
        }
        bluetoothBattery.matchEntire(entryName)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { percent ->
            val level = ((percent + 9) / 10).coerceIn(1, 9)
            return when (level) {
                1 -> "stat_bt_battery_low_1"
                2 -> "stat_bt_battery_low_2"
                else -> "stat_bt_battery_black_$level"
            }
        }
        return when {
            entryName in setOf("vivo_stat_sys_airplane_mode", "vivo_airplane_mode_white", "vivo_airplane_mode_color") -> "stat_sys_airplane_mode"
            entryName.startsWith("vivo_signal_flightmode") -> "stat_sys_airplane_mode"
            entryName.startsWith("vivo_signal_no_sim") || entryName.startsWith("vivo_signal_sim") -> "stat_signal_signal_null_lte"
            entryName.startsWith("vivo_alarm_") -> "stat_sys_alarm"
            entryName.contains("bluetooth_connected") || entryName == "stat_sys_data_bluetooth_connected" -> "stat_sys_data_bluetooth_connected_stop"
            entryName.startsWith("vivo_bluetooth") -> "stat_sys_data_bluetooth"
            entryName.startsWith("vivo_headset_") || entryName == "stat_sys_headset_mic" -> "stat_sys_headset"
            entryName.contains("ringer_vibrate") -> "stat_sys_ringer_vibrate"
            entryName.contains("ringer_silent") -> "stat_sys_ringer_silent"
            entryName.contains("stat_sys_location") -> "stat_sys_location"
            entryName.contains("stat_sys_nfc") -> "stat_sys_nfc"
            entryName == "stat_sys_roaming" || entryName == "stat_sys_roaming_large" -> "stat_signal_roma_lte"
            entryName == "vivo_wifi_signal_empty" || entryName == "vivo_wifi_unavailable" -> "stat_signal_wifi_signal_0"
            entryName.startsWith("vivo_data_activity_in") -> "stat_signal_activity_in_public"
            entryName.startsWith("vivo_data_activity_out") -> "stat_signal_activity_out_public"
            entryName.startsWith("vivo_double_wifi_signal_") -> "stat_signal_wifi_double"
            entryName.startsWith("vivo_ic_3g_mobiledata") && !entryName.contains("_combine") -> "stat_signal_connected_3g_lte_big"
            entryName.startsWith("vivo_ic_4g_plus_mobiledata") && !entryName.contains("_combine") -> "stat_signal_connected_4gp_lte_big"
            entryName.startsWith("vivo_ic_4g_mobiledata") && !entryName.contains("_combine") -> "stat_signal_connected_4g_lte_big"
            entryName.startsWith("vivo_ic_5g_a_mobiledata") && !entryName.contains("_combine") -> "stat_sys_data_fully_connected_5g_a"
            entryName.startsWith("vivo_ic_5g_plus_mobiledata") && !entryName.contains("_combine") -> "stat_sys_data_fully_connected_5g_plus"
            entryName.startsWith("vivo_ic_5g_mobiledata") && !entryName.contains("_combine") -> "stat_signal_connected_5g"
            entryName == "vivo_volte_1_2" || entryName == "vivo_volte" -> "stat_signal_volte_sim_both"
            entryName == "vivo_volte1" -> "stat_signal_volte_sim1"
            entryName == "vivo_volte2" -> "stat_signal_volte_sim2"
            entryName.startsWith("vivo_sys_roaming") -> "stat_signal_roma_lte"
            entryName == "vivo_performance_mode_white" -> "stat_sys_high_performance"
            entryName in setOf("vivo_stat_sys_vpn_ic", "vivo_vpn_white", "vivo_vpn_color") -> "stat_sys_vpn_ic"
            else -> null
        }
    }

    private fun hookDimension(methodName: String, result: (Float) -> Any) {
        XposedBridge.hookAllMethods(Resources::class.java, methodName, object : XC_MethodHook(Int.MAX_VALUE) {
            override fun afterHookedMethod(param: MethodHookParam) {
                val resources = param.thisObject as? Resources ?: return
                val id = param.args.firstOrNull() as? Int ?: return
                
                // 使用隔离机制获取目标 dp，返回 null 时不修改资源
                val targetDp = targetDpIsolated(resources, id) ?: return
                param.result = result(targetDp * resources.displayMetrics.density)
            }
        })
    }

    private fun targetDp(resources: Resources, id: Int): Float? {
        val entryName = systemUiEntryName(resources, id) ?: return null
        if (enabled()) {
            when (entryName) {
                "notification_side_paddings" -> return 32f
                "notification_corner_radius" -> return 18f
            }
        }
        if (volumeEnabled()) {
            val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            when (entryName) {
                "volume_dialog_slider_height" -> return if (landscape) 240f else 260f
                "volume_row_slider_height" -> return if (landscape) 240f else 260f
                "volume_dialog_slider_width" -> return 48f
                "volume_dialog_slider_width_legacy" -> return 38f
                "volume_dialog_track_width" -> return 38f
                "volume_dialog_width" -> return 48f
                "volume_dialog_panel_width" -> return 48f
                "volume_dialog_panel_width_half" -> return 24f
                "volume_dialog_background_corner_radius" -> return 24f
                "volume_dialog_components_spacing" -> return 4f
                "volume_dialog_button_size" -> return 42f
                "volume_dialog_tap_target_size" -> return 42f
                "volume_dialog_ringer_size" -> return 42f
                "volume_dialog_ringer_rows_padding" -> return 0f
                "volume_dialog_row_margin_bottom" -> return 4f
                "volume_dialog_spacer" -> return 4f
                "volume_dialog_slider_corner_radius" -> return 10f
            }
        }
        if (!statusBarEnabled()) return null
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

    /**
     * 带资源隔离的尺寸查询方法。
     * 不同功能的资源修改相互独立，防止开关状态变化时产生干扰。
     */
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

    /**
     * 返回通知相关资源的目标 dp 值。
     */
    private fun notificationDp(entryName: String): Float? {
        return when (entryName) {
            "notification_side_paddings" -> 32f
            "notification_corner_radius" -> 18f
            else -> null
        }
    }

    /**
     * 返回音量面板相关资源的目标 dp 值。
     */
    private fun volumeDp(resources: Resources, entryName: String): Float? {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return when (entryName) {
            "volume_dialog_slider_height" -> if (landscape) 240f else 260f
            "volume_row_slider_height" -> if (landscape) 240f else 260f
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
     * 返回状态栏相关资源的目标 dp 值。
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

    /** 三个开关合成一个位掩码，使用 SettingsCache 缓存并监听变化。 */
    private fun flags(): Int {
        val application = application() ?: return cachedFlags.coerceAtLeast(0)
        val context = application.applicationContext
        
        // 首次调用时初始化缓存并注册监听
        if (flagsObserverInstalled.compareAndSet(false, true)) {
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

    private fun enabled(): Boolean = flags() and FLAG_ENABLED != 0

    private fun statusBarEnabled(): Boolean = flags() and FLAG_STATUS_BAR != 0

    private fun volumeEnabled(): Boolean = flags() and FLAG_VOLUME != 0

    private fun application(): Application? {
        app?.let { return it }
        val resolved = runCatching {
            Class.forName("android.app.ActivityThread")
                .getDeclaredMethod("currentApplication")
                .invoke(null) as? Application
        }.getOrNull()
        if (resolved != null) app = resolved
        return resolved
    }

    /**
     * 资源 id → entry 名，只认 com.android.systemui，其余缓存成空串。
     *
     * 原来每个热路径都各做一遍 `getResourcePackageName` + `getResourceEntryName`，而且对
     * 非资源 id 会各抛一次 `NotFoundException`；按「Resources 实例 + id」缓存后，同一个 id
     * 一辈子只查一次。
     */
    private fun systemUiEntryName(resources: Resources, id: Int): String? {
        if (id <= 0) return null
        val key = (System.identityHashCode(resources).toLong() shl 32) or (id.toLong() and 0xffffffffL)
        nameCache[key]?.let { return it.ifEmpty { null } }
        val name = runCatching { resources.getResourceEntryName(id) }.getOrNull()
        val pkg = runCatching { resources.getResourcePackageName(id) }.getOrNull()
        val value = if (pkg == "com.android.systemui" && name != null) name else ""
        nameCache[key] = value
        return value.ifEmpty { null }
    }

    private fun currentApplication(): Application? = application()

    companion object {
        const val SETTING_ENABLED = "originroottoolbox_material_originos_notifications"
        const val SETTING_STATUS_BAR = "originroottoolbox_material_originos_statusbar"
        const val SETTING_VOLUME = "originroottoolbox_material_originos_volume"
        private const val FLAG_ENABLED = 1
        private const val FLAG_STATUS_BAR = 2
        private const val FLAG_VOLUME = 4
        private val MODULE_PACKAGE = BuildConfig.APPLICATION_ID

        /*
         * 下面这几个缓存是给热路径用的：`Resources.getDimension*`、`getDrawable`、`View.setVisibility`
         * 在 SystemUI 里一帧要走上百次，原来每次都要做一次 Class.forName、一次跨进程读设置、
         * 两次资源名查找（id 不是资源时还会各抛一次 NotFoundException）。开关改完本来就要重启
         * SystemUI，缓存一秒完全看不出来，但省掉的是每次布局、每次状态栏刷新上的固定开销。
         */
        private val flagsObserverInstalled = AtomicBoolean(false)
        @Volatile private var cachedFlags = -1
        @Volatile private var app: Application? = null
        @Volatile private var moduleContext: Context? = null
        private val nameCache = java.util.concurrent.ConcurrentHashMap<Long, String>()
        private val drawableIds = java.util.concurrent.ConcurrentHashMap<String, Int>()

        private val batteryLevel = Regex("_20_(\\d{2})(?:_|$)")
        private val batteryStatic = Regex("_20(?:_static)?_(?:color|white)$")
        private val batteryPrefixes = listOf(
            "vivo_battery_",
            "vivo_save_mode_battery_"
        )
        private val wifiLevel = Regex("vivo_wifi_signal_(\\d)")
        private val unavailableWifiLevel = Regex("vivo_unavailable_wifi_signal_(\\d)")
        private val mobileLevel = Regex("vivo_signal_strength_(\\d)(?:_combine)?")
        private val bluetoothBattery = Regex("vivo_bt_headset_pw_(?:dark_)?(\\d{2,3})")
        private val mobileTypeCropDp = mapOf(
            "stat_signal_connected_3g_lte_big" to 18f,
            "stat_signal_connected_4g_lte_big" to 18f,
            "stat_signal_connected_4gp_lte_big" to 23f,
            "stat_signal_connected_5g" to 18f,
            "stat_sys_data_fully_connected_5g_a" to 24f,
            "stat_sys_data_fully_connected_5g_plus" to 24f,
            "stat_sys_data_fully_connected_5g_plus_plus" to 25f
        )
        private val hiddenStatusViews = setOf("mobile_type", "mobile_type_container", "wifi_in", "wifi_out")
        
        /** 通知相关资源集合，仅在 enabled() 为 true 时修改 */
        private val notificationResources = setOf(
            "notification_side_paddings",
            "notification_corner_radius"
        )
        
        /** 状态栏相关资源集合，仅在 statusBarEnabled() 为 true 时修改 */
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
        private val originalDrawables = setOf(
            "stat_sys_airplane_mode",
            "stat_sys_alarm",
            "stat_sys_data_bluetooth",
            "stat_sys_data_bluetooth_connected_ing",
            "stat_sys_data_bluetooth_connected_stop",
            "stat_sys_data_fully_connected_5g_a",
            "stat_sys_data_fully_connected_5g_plus",
            "stat_sys_data_fully_connected_5g_plus_plus",
            "stat_sys_data_saver",
            "stat_sys_dnd",
            "stat_sys_headset",
            "stat_sys_high_performance",
            "stat_sys_location",
            "stat_sys_nfc",
            "stat_sys_ringer_silent",
            "stat_sys_ringer_vibrate",
            "stat_sys_sos",
            "stat_sys_tool_block_banner_on",
            "stat_sys_vpn_ic",
            "stat_signal_connected_3g_lte_big",
            "stat_signal_connected_4g_lte_big",
            "stat_signal_connected_4gp_lte_big",
            "stat_signal_connected_5g",
            "stat_signal_noservice_lte",
            "stat_signal_signal_null_lte",
            "stat_signal_activity_default_public",
            "stat_signal_activity_in_public",
            "stat_signal_activity_inout_public",
            "stat_signal_activity_out_public",
            "stat_signal_activity_wifi_in",
            "stat_signal_activity_wifi_inout",
            "stat_signal_activity_wifi_none",
            "stat_signal_activity_wifi_out",
            "stat_signal_roma_lte",
            "stat_signal_signal_novoice_1",
            "stat_signal_signal_novoice_2",
            "stat_signal_signal_novoice_3",
            "stat_signal_signal_novoice_4",
            "stat_signal_volte_sim_both",
            "stat_signal_volte_sim1",
            "stat_signal_volte_sim2",
            "stat_signal_wifi_double",
            "stat_bt_battery_black_0",
            "stat_bt_battery_black_3",
            "stat_bt_battery_black_4",
            "stat_bt_battery_black_5",
            "stat_bt_battery_black_6",
            "stat_bt_battery_black_7",
            "stat_bt_battery_black_8",
            "stat_bt_battery_black_9",
            "stat_bt_battery_low_1",
            "stat_bt_battery_low_2",
            "stat_charge_normal",
            "stat_charge_super_vooc"
        )
        private val installed = AtomicBoolean(false)
    }
}
