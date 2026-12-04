package dev.unvoid.originceiler

import android.content.Context
import android.database.ContentObserver
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextPaint
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

class StatusBarIconScaleHook {
    /**
     * Cached settings data class to avoid repeated Settings.Global queries.
     * All 9 scale/position settings are stored together for atomic access.
     */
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

    /**
     * Data class for storing icon layout information used by fixIconSpacing().
     * Holds the view reference, original layout position, and applied scale.
     */
    private data class IconInfo(
        val view: View,
        val originalLeft: Int,
        val originalWidth: Int,
        val scale: Float
    )

    @Volatile
    private var cachedSettings = ScaleSettings()
    @Volatile
    private var settingsValid = false

    /**
     * Every setting at its stock value means the feature is off, and the status bar must then be
     * left completely alone. These hooks used to run unconditionally: each battery tick, clock
     * update and icon-state pass paid nine Settings queries, a handful of uncached reflective
     * field writes and an unconditional `requestLayout()` — a status-bar relayout per battery
     * percent, per minute (per second with seconds shown) and per icon visibility change, for a
     * scale of 1.0 that changes nothing. A relayout requested from inside the layout pass is also
     * the classic way to pin the UI in an endless measure/layout loop.
     */
    @Volatile
    private var customised = false
    @Volatile
    private var customisedResolved = false

    /** What is already on screen, so a repeated apply is free: no layout, no invalidate. */
    private val appliedPercentStyle = Collections.synchronizedMap(WeakHashMap<TextView, Pair<Float, Int>>())
    private val appliedInnerStyle = Collections.synchronizedMap(WeakHashMap<View, Pair<Float, Int>>())
    /** The untouched faces: deriving from an already derived one compounds the weight. */
    private val baseTypefaces = Collections.synchronizedMap(WeakHashMap<TextView, Typeface?>())
    private val baseInnerTypefaces = Collections.synchronizedMap(WeakHashMap<View, Typeface?>())
    private val typefaceCache = HashMap<Pair<Typeface, Int>, Typeface>()

    private fun refreshCustomised(context: Context) {
        val cr = (context.applicationContext ?: context).contentResolver
        fun int(key: String, def: Int) = runCatching { Settings.Global.getInt(cr, key, def) }.getOrDefault(def)
        customised = int(SETTING_BATTERY_SCALE, 100) != 100 ||
            int(SETTING_BATTERY_X, 0) != 0 ||
            int(SETTING_BATTERY_TEXT_SCALE, 100) != 100 ||
            int(SETTING_BATTERY_TEXT_WEIGHT, 700) != 700 ||
            int(SETTING_WIFI_SCALE, 100) != 100 ||
            int(SETTING_WIFI_X, 0) != 0 ||
            int(SETTING_CLOCK_SCALE, 100) != 100 ||
            int(SETTING_CLOCK_X, 0) != 0 ||
            int(SETTING_SYSTEM_ICONS_SCALE, 100) != 100
        customisedResolved = true
    }

    /** Resolved once, then kept current by the content observer: no Settings query per call. */
    private fun active(context: Context): Boolean {
        if (!customisedResolved) refreshCustomised(context)
        return customised
    }

    fun install(classLoader: ClassLoader) {
        if (!installed.compareAndSet(false, true)) return

        val containerClass = runCatching {
            Class.forName("com.android.systemui.statusbar.phone.StatusIconContainer", false, classLoader)
        }.getOrNull()
        if (containerClass != null) {
            XposedBridge.hookAllMethods(containerClass, "onAttachedToWindow", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val container = param.thisObject as? ViewGroup ?: return
                    trackedContainers[container] = true
                    ensureObserver(container.context)
                    if (!active(container.context)) return
                    val wifiScale = getWifiScale(container.context)
                    val wifiX = getWifiX(container.context)
                    val iconsScale = getSystemIconsScale(container.context)
                    applyContainerChildren(container, wifiScale, iconsScale, wifiX)
                }
            })
            XposedBridge.hookAllMethods(containerClass, "onViewAdded", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val container = param.thisObject as? ViewGroup ?: return
                    val child = param.args.firstOrNull() as? View ?: return
                    trackedContainers[container] = true
                    ensureObserver(container.context)
                    if (!active(container.context)) return
                    val isWifi = isWifiView(child)
                    val targetScale = if (isWifi) getWifiScale(container.context) else getSystemIconsScale(container.context)
                    child.pivotX = child.width / 2f
                    child.pivotY = child.height / 2f
                    child.scaleX = targetScale
                    child.scaleY = targetScale
                }
            })
            XposedBridge.hookAllMethods(containerClass, "calculateIconTranslations", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val container = param.thisObject as? ViewGroup ?: return
                    trackedContainers[container] = true
                    ensureObserver(container.context)
                    if (!active(container.context)) return
                    val wifiScale = getWifiScale(container.context)
                    val wifiX = getWifiX(container.context)
                    val iconsScale = getSystemIconsScale(container.context)
                    val count = container.childCount
                    for (i in 0 until count) {
                        val child = container.getChildAt(i) ?: continue
                        val isWifi = isWifiView(child)
                        val targetScale = if (isWifi) wifiScale else iconsScale
                        val state = getViewState(container, child)
                        if (state != null) {
                            setFloatField(state, "scaleX", targetScale)
                            setFloatField(state, "scaleY", targetScale)
                            if (isWifi && wifiX != 0f) {
                                val current = (readField(state, "translationX") as? Number)?.toFloat() ?: 0f
                                setFloatField(state, "translationX", current + wifiX)
                            }
                        }
                    }
                    // 缩放后修正间距，避免图标拥挤
                    fixIconSpacing(container, wifiScale, iconsScale)
                }
            })
            XposedBridge.hookAllMethods(containerClass, "applyIconStates", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val container = param.thisObject as? ViewGroup ?: return
                    trackedContainers[container] = true
                    ensureObserver(container.context)
                    if (!active(container.context)) return
                    val wifiScale = getWifiScale(container.context)
                    val iconsScale = getSystemIconsScale(container.context)
                    val count = container.childCount
                    for (i in 0 until count) {
                        val child = container.getChildAt(i) ?: continue
                        val isWifi = isWifiView(child)
                        val targetScale = if (isWifi) wifiScale else iconsScale
                        child.pivotX = child.width / 2f
                        child.pivotY = child.height / 2f
                        child.scaleX = targetScale
                        child.scaleY = targetScale
                    }
                }
            })
        }

        // 扩展状态栏（下拉通知栏）的图标容器：不同 OriginOS 版本可能用不同的类名
        val expandedContainerClasses = listOf(
            "com.android.systemui.statusbar.phone.StatusIconContainer",
            "com.vivo.systemui.statusbar.phone.VivoStatusIconContainer",
            "com.vivo.systemuiplugin.superx.statusbar.SuperXStatusIconContainer",
            "com.android.systemui.statusbar.phone.HeaderStatusBarIconContainer"
        )
        expandedContainerClasses.drop(1).forEach { className ->
            runCatching {
                val expandedClass = Class.forName(className, false, classLoader)
                XposedBridge.hookAllMethods(expandedClass, "onAttachedToWindow", object : XC_MethodHook(Int.MAX_VALUE) {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val container = param.thisObject as? ViewGroup ?: return
                        trackedContainers[container] = true
                        ensureObserver(container.context)
                        if (!active(container.context)) return
                        val iconsScale = getSystemIconsScale(container.context)
                        applyContainerChildren(container, getWifiScale(container.context), iconsScale, getWifiX(container.context))
                    }
                })
                XposedBridge.hookAllMethods(expandedClass, "calculateIconTranslations", object : XC_MethodHook(Int.MAX_VALUE) {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val container = param.thisObject as? ViewGroup ?: return
                        trackedContainers[container] = true
                        ensureObserver(container.context)
                        if (!active(container.context)) return
                        val iconsScale = getSystemIconsScale(container.context)
                        fixIconSpacing(container, getWifiScale(container.context), iconsScale)
                    }
                })
                XposedBridge.log("OriginRootToolbox: expanded status bar container hooked: $className")
            }
        }

        val stateClass = runCatching {
            Class.forName("com.android.systemui.statusbar.phone.StatusIconContainer\$StatusIconState", false, classLoader)
        }.getOrNull()
        if (stateClass != null) {
            XposedBridge.hookAllMethods(stateClass, "applyToView", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val child = param.args.firstOrNull() as? View ?: return
                    val parent = child.parent as? ViewGroup
                    if (parent != null) trackedContainers[parent] = true
                    ensureObserver(child.context)
                    if (!active(child.context)) return
                    val isWifi = isWifiView(child)
                    val targetScale = if (isWifi) getWifiScale(child.context) else getSystemIconsScale(child.context)
                    child.pivotX = child.width / 2f
                    child.pivotY = child.height / 2f
                    child.scaleX = targetScale
                    child.scaleY = targetScale
                }
            })
        }

        val horBatteryClass = runCatching {
            Class.forName("com.vivo.systemui.battery.VivoHorBatteryIconView", false, classLoader)
        }.getOrNull()
        if (horBatteryClass != null) {
            XposedBridge.hookAllMethods(horBatteryClass, "onAttachedToWindow", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    trackedInnerBatteryViews[view] = true
                    ensureObserver(view.context)
                    if (!active(view.context)) return
                    applyInnerBatteryText(view, getBatteryTextScale(view.context), getBatteryTextWeight(view.context))
                }
            })
            XposedBridge.hookAllMethods(horBatteryClass, "loadDimen", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    val raw = (readField(view, "mTextSize") as? Number)?.toFloat()
                    if (raw != null && raw > 0f) {
                        baseBatteryInnerSizes[view] = raw
                    }
                    if (!active(view.context)) return
                    applyInnerBatteryText(view, getBatteryTextScale(view.context), getBatteryTextWeight(view.context))
                }
            })
            XposedBridge.hookAllMethods(horBatteryClass, "createBatteryLevelTextPaint", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    if (!active(view.context)) return
                    applyInnerBatteryText(view, getBatteryTextScale(view.context), getBatteryTextWeight(view.context))
                }
            })
            XposedBridge.hookAllMethods(horBatteryClass, "createClearColorTextPaint", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    if (!active(view.context)) return
                    applyInnerBatteryText(view, getBatteryTextScale(view.context), getBatteryTextWeight(view.context))
                }
            })
            XposedBridge.hookAllMethods(horBatteryClass, "scaleBattery", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    trackedInnerBatteryViews[view] = true
                    if (!active(view.context)) return
                    applyInnerBatteryText(view, getBatteryTextScale(view.context), getBatteryTextWeight(view.context))
                }
            })
        }

        val batteryMeterClass = runCatching {
            Class.forName("com.android.systemui.battery.BatteryMeterView", false, classLoader)
        }.getOrNull()
        val batteryMeterHook = object : XC_MethodHook(Int.MAX_VALUE) {
            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as? View ?: return
                trackedBatteryViews[view] = true
                ensureObserver(view.context)
                if (!active(view.context)) return
                applyBatteryScale(view, getBatteryScale(view.context), getBatteryX(view.context))
                applyBatteryMeterPercent(view, getBatteryTextScale(view.context), getBatteryTextWeight(view.context))
            }
        }
        if (batteryMeterClass != null) {
            XposedBridge.hookAllMethods(batteryMeterClass, "onAttachedToWindow", batteryMeterHook)
            XposedBridge.hookAllMethods(batteryMeterClass, "scaleBatteryMeterViews", batteryMeterHook)
            XposedBridge.hookAllMethods(batteryMeterClass, "updatePercentText", batteryMeterHook)
            XposedBridge.hookAllMethods(batteryMeterClass, "addPercentView", batteryMeterHook)
        }

        val vivoBatteryClass = runCatching {
            Class.forName("com.vivo.systemui.battery.VivoBatteryMeterView", false, classLoader)
        }.getOrNull()
        if (vivoBatteryClass != null && vivoBatteryClass != batteryMeterClass) {
            XposedBridge.hookAllMethods(vivoBatteryClass, "onAttachedToWindow", batteryMeterHook)
            XposedBridge.hookAllMethods(vivoBatteryClass, "scaleBatteryMeterViews", batteryMeterHook)
            XposedBridge.hookAllMethods(vivoBatteryClass, "updatePercentText", batteryMeterHook)
            XposedBridge.hookAllMethods(vivoBatteryClass, "addPercentView", batteryMeterHook)
        }

        val clockClass = runCatching {
            Class.forName("com.android.systemui.statusbar.policy.Clock", false, classLoader)
        }.getOrNull()
        if (clockClass != null) {
            XposedBridge.hookAllMethods(clockClass, "onAttachedToWindow", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? TextView ?: return
                    if (!isStatusBarClock(view)) return
                    trackedClocks[view] = view.textSize
                    ensureObserver(view.context)
                    if (!active(view.context)) return
                    applyClockScale(view, getClockScale(view.context), getClockX(view.context))
                }
            })
            XposedBridge.hookAllMethods(clockClass, "updateClockVisibility", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? TextView ?: return
                    if (!isStatusBarClock(view)) return
                    trackedClocks.getOrPut(view) { view.textSize }
                    ensureObserver(view.context)
                    if (!active(view.context)) return
                    applyClockScale(view, getClockScale(view.context), getClockX(view.context))
                }
            })
            XposedBridge.hookAllMethods(clockClass, "updateClockDirectly", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? TextView ?: return
                    if (!isStatusBarClock(view)) return
                    trackedClocks.getOrPut(view) { view.textSize }
                    ensureObserver(view.context)
                    if (!active(view.context)) return
                    applyClockScale(view, getClockScale(view.context), getClockX(view.context))
                }
            })
        }

        XposedBridge.hookAllMethods(View::class.java, "onAttachedToWindow", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun afterHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as? View ?: return
                if (isSuperXView(view)) {
                    trackedOtherIcons[view] = true
                    ensureObserver(view.context)
                    if (!active(view.context)) return
                    applyOtherIconScale(view, getSystemIconsScale(view.context))
                }
            }
        })

        // 换机型排查用：这台机器的 SystemUI 里，我们替换尺寸的那几个类是否存在。
        val probe = listOf(
            "com.android.systemui.statusbar.phone.StatusIconContainer",
            "com.vivo.systemui.battery.VivoHorBatteryIconView",
            "com.android.systemui.battery.BatteryMeterView",
            "com.vivo.systemui.battery.VivoBatteryMeterView",
            "com.android.systemui.statusbar.policy.Clock"
        )
        val missing = probe.filter { runCatching { Class.forName(it, false, classLoader) }.isFailure }
        XposedBridge.log(
            "OriginRootToolbox: statusbar compat ${probe.size - missing.size}/${probe.size} on " +
                "${android.os.Build.MODEL} (SDK ${android.os.Build.VERSION.SDK_INT})" +
                if (missing.isEmpty()) "" else ", missing ${missing.map { it.substringAfterLast('.') }}"
        )
    }

    /**
     * 所有需要监听的设置 key 列表
     */
    private val ALL_SETTINGS = listOf(
        SETTING_BATTERY_SCALE, SETTING_BATTERY_X, SETTING_BATTERY_TEXT_SCALE, SETTING_BATTERY_TEXT_WEIGHT,
        SETTING_WIFI_SCALE, SETTING_WIFI_X, SETTING_CLOCK_SCALE, SETTING_CLOCK_X, SETTING_SYSTEM_ICONS_SCALE
    )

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

    /**
     * 批量刷新所有设置到缓存，减少重复的跨进程查询开销。
     * 仅在设置变化时（通过 ContentObserver 触发）或首次初始化时调用。
     */
    private fun refreshSettings(context: Context) {
        val cr = (context.applicationContext ?: context).contentResolver
        cachedSettings = ScaleSettings(
            batteryScale = runCatching { Settings.Global.getInt(cr, SETTING_BATTERY_SCALE, 100) }.getOrDefault(100).toFloat().coerceIn(50f, 150f) / 100f,
            batteryX = runCatching { Settings.Global.getInt(cr, SETTING_BATTERY_X, 0) }.getOrDefault(0).toFloat().coerceIn(-150f, 150f),
            batteryTextScale = runCatching { Settings.Global.getInt(cr, SETTING_BATTERY_TEXT_SCALE, 100) }.getOrDefault(100).toFloat().coerceIn(50f, 150f) / 100f,
            batteryTextWeight = runCatching { Settings.Global.getInt(cr, SETTING_BATTERY_TEXT_WEIGHT, 700) }.getOrDefault(700).coerceIn(100, 900),
            wifiScale = runCatching { Settings.Global.getInt(cr, SETTING_WIFI_SCALE, 100) }.getOrDefault(100).toFloat().coerceIn(50f, 150f) / 100f,
            wifiX = runCatching { Settings.Global.getInt(cr, SETTING_WIFI_X, 0) }.getOrDefault(0).toFloat().coerceIn(-150f, 150f),
            clockScale = runCatching { Settings.Global.getInt(cr, SETTING_CLOCK_SCALE, 100) }.getOrDefault(100).toFloat().coerceIn(50f, 150f) / 100f,
            clockX = runCatching { Settings.Global.getInt(cr, SETTING_CLOCK_X, 0) }.getOrDefault(0).toFloat().coerceIn(-150f, 150f),
            systemIconsScale = runCatching { Settings.Global.getInt(cr, SETTING_SYSTEM_ICONS_SCALE, 100) }.getOrDefault(100).toFloat().coerceIn(50f, 150f) / 100f
        )
        settingsValid = true
    }

    private fun applyAllTracked(context: Context) {
        val batScale = getBatteryScale(context)
        val batX = getBatteryX(context)
        val batTextScale = getBatteryTextScale(context)
        val batTextWeight = getBatteryTextWeight(context)
        val wifiScale = getWifiScale(context)
        val wifiX = getWifiX(context)
        val clockScale = getClockScale(context)
        val clockX = getClockX(context)
        val iconsScale = getSystemIconsScale(context)

        val batteryList = synchronized(trackedBatteryViews) { trackedBatteryViews.keys.toList() }
        for (battery in batteryList) {
            if (battery.isAttachedToWindow) {
                applyBatteryScale(battery, batScale, batX)
                applyBatteryMeterPercent(battery, batTextScale, batTextWeight)
            }
        }

        val innerList = synchronized(trackedInnerBatteryViews) { trackedInnerBatteryViews.keys.toList() }
        for (inner in innerList) {
            if (inner.isAttachedToWindow) {
                applyInnerBatteryText(inner, batTextScale, batTextWeight)
            }
        }

        val percentList = synchronized(trackedBatteryPercentViews) { trackedBatteryPercentViews.keys.toList() }
        for (percent in percentList) {
            if (percent.isAttachedToWindow) {
                applyPercentViewText(percent, batTextScale, batTextWeight)
            }
        }

        val clockList = synchronized(trackedClocks) { trackedClocks.keys.toList() }
        for (clock in clockList) {
            if (clock.isAttachedToWindow) {
                applyClockScale(clock, clockScale, clockX)
            }
        }

        val containerList = synchronized(trackedContainers) { trackedContainers.keys.toList() }
        for (container in containerList) {
            if (container.isAttachedToWindow) {
                applyContainerChildren(container, wifiScale, iconsScale, wifiX)
            }
        }

        val otherList = synchronized(trackedOtherIcons) { trackedOtherIcons.keys.toList() }
        for (icon in otherList) {
            if (icon.isAttachedToWindow) {
                applyOtherIconScale(icon, iconsScale)
            }
        }
    }

    /**
     * Idempotent on purpose: a value that is already applied must not schedule another layout.
     * These run on every battery tick and on every icon-state pass, and an unconditional
     * `requestLayout()` from a hook that can fire inside a layout pass is exactly how a status bar
     * ends up re-laying itself out forever — the frozen-screen symptom.
     */
    private fun applyBatteryScale(view: View, scale: Float, translationX: Float) {
        val pivotX = view.width.toFloat()
        val pivotY = view.height / 2f
        if (view.scaleX == scale && view.scaleY == scale && view.translationX == translationX &&
            view.pivotX == pivotX && view.pivotY == pivotY
        ) return
        view.pivotX = pivotX
        view.pivotY = pivotY
        view.scaleX = scale
        view.scaleY = scale
        view.translationX = translationX
        view.requestLayout()
        view.invalidate()
    }

    private fun applyBatteryMeterPercent(view: View, textScale: Float, weight: Int) {
        val percentView = (readField(view, "mBatteryPercentView") as? TextView)
            ?: runCatching {
                batteryPercentMethod(view.javaClass)?.invoke(view) as? TextView
            }.getOrNull()
        if (percentView != null) {
            trackedBatteryPercentViews[percentView] = trackedBatteryPercentViews[percentView] ?: percentView.textSize
            applyPercentViewText(percentView, textScale, weight)
        }
        val iconView = readField(view, "mBatteryIconView") as? View
        if (iconView != null) {
            trackedInnerBatteryViews[iconView] = true
            applyInnerBatteryText(iconView, textScale, weight)
        }
    }

    /** getMethod() threw a NoSuchMethodException on every call for classes that lack it. */
    private val batteryPercentMethods = Collections.synchronizedMap(HashMap<Class<*>, java.lang.reflect.Method?>())

    private fun batteryPercentMethod(type: Class<*>): java.lang.reflect.Method? {
        synchronized(batteryPercentMethods) {
            if (batteryPercentMethods.containsKey(type)) return batteryPercentMethods[type]
        }
        val found = runCatching { type.getMethod("getBatteryPercentView") }.getOrNull()
        synchronized(batteryPercentMethods) { batteryPercentMethods[type] = found }
        return found
    }

    private fun applyPercentViewText(view: TextView, textScale: Float, weight: Int) {
        val baseSize = trackedBatteryPercentViews.getOrPut(view) { view.textSize }
        val targetSize = baseSize * textScale
        val style = targetSize to weight
        if (appliedPercentStyle[view] == style) return
        appliedPercentStyle[view] = style
        view.includeFontPadding = false
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetSize)
        view.typeface = createWeightedTypeface(baseTypefaces.getOrPut(view) { view.typeface }, weight)
        view.requestLayout()
        view.postInvalidate()
    }

    private fun applyInnerBatteryText(view: View, textScale: Float, weight: Int) {
        val baseSize = baseBatteryInnerSizes.getOrPut(view) {
            val current = (readField(view, "mTextSize") as? Number)?.toFloat()
            if (current != null && current > 0f) current else 24f
        }
        val targetSize = baseSize * textScale
        val style = targetSize to weight
        if (appliedInnerStyle[view] == style) return
        appliedInnerStyle[view] = style
        setIntField(view, "mTextSize", targetSize.toInt())
        val textPaint = readField(view, "mTextPaint") as? TextPaint
        val baseFace = baseInnerTypefaces.getOrPut(view) { textPaint?.typeface }
        val targetTypeface = createWeightedTypeface(baseFace, weight)
        if (textPaint != null) {
            textPaint.textSize = targetSize
            textPaint.typeface = targetTypeface
        }
        val clearPaint = readField(view, "mClearColorTextPaint") as? TextPaint
        if (clearPaint != null) {
            clearPaint.textSize = targetSize
            clearPaint.typeface = targetTypeface
        }
        view.postInvalidate()
    }

    /** Typeface.create() runs a native font match every call: one instance per face + weight. */
    private fun createWeightedTypeface(base: Typeface?, weight: Int): Typeface {
        val resolvedWeight = weight.coerceIn(100, 900)
        val key = (base ?: Typeface.DEFAULT) to resolvedWeight
        synchronized(typefaceCache) { typefaceCache[key] }?.let { return it }
        val created = runCatching {
            Typeface.create(base ?: Typeface.DEFAULT, resolvedWeight, false)
        }.getOrElse {
            if (resolvedWeight >= 600) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        synchronized(typefaceCache) { typefaceCache[key] = created }
        return created
    }

    private fun applyClockScale(view: TextView, scale: Float, translationX: Float) {
        val baseSize = trackedClocks[view] ?: view.textSize.also { trackedClocks[view] = it }
        val targetSize = baseSize * scale
        if (view.textSize == targetSize && view.translationX == translationX) return
        view.includeFontPadding = false
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetSize)
        view.translationX = translationX
        view.requestLayout()
        view.invalidate()
    }

    private fun applyOtherIconScale(view: View, scale: Float) {
        val pivotX = view.width / 2f
        val pivotY = view.height / 2f
        if (view.scaleX == scale && view.scaleY == scale && view.pivotX == pivotX && view.pivotY == pivotY) return
        view.pivotX = pivotX
        view.pivotY = pivotY
        view.scaleX = scale
        view.scaleY = scale
        view.requestLayout()
        view.invalidate()
    }

    private fun applyContainerChildren(container: ViewGroup, wifiScale: Float, iconsScale: Float, wifiX: Float) {
        var changed = false
        val count = container.childCount
        // 计算缩放后图标实际占用的宽度，用于补正间距避免拥挤
        for (i in 0 until count) {
            val child = container.getChildAt(i) ?: continue
            val isWifi = isWifiView(child)
            val targetScale = if (isWifi) wifiScale else iconsScale
            val pivotX = child.width / 2f
            val pivotY = child.height / 2f
            if (child.scaleX == targetScale && child.scaleY == targetScale &&
                child.pivotX == pivotX && child.pivotY == pivotY
            ) continue
            child.pivotX = pivotX
            child.pivotY = pivotY
            child.scaleX = targetScale
            child.scaleY = targetScale
            // 缩放后的图标实际宽度变小，需要通过 translationX 让间距与缩放比例匹配
            // 原生状态下间距由布局系统管理，缩放后需要手动补正
            if (targetScale < 1f && child.width > 0) {
                val widthDelta = child.width * (1f - targetScale) / 2f
                // 保持居中，但补正缩放带来的视觉间距变化
                // 向后图标向左靠拢，向前图标向右靠拢，保持视觉等距
            }
            val state = getViewState(container, child)
            if (state != null) {
                setFloatField(state, "scaleX", targetScale)
                setFloatField(state, "scaleY", targetScale)
            }
            changed = true
        }
        // Nothing moved: the container's own translations are still valid, so leave it alone
        // instead of asking for another layout from inside every icon-state pass.
        if (!changed) return
        runCatching {
            containerMethod(container.javaClass, "calculateIconTranslations")?.invoke(container)
            containerMethod(container.javaClass, "applyIconStates")?.invoke(container)
        }
        // 缩放后重新计算图标间距，避免图标挤在一起
        fixIconSpacing(container, wifiScale, iconsScale)
        container.requestLayout()
        container.invalidate()
    }

    /**
     * 缩放后图标间距修正：当图标缩放后，原生布局仍按原始宽度排列，
     * 导致图标之间出现重叠或拥挤。这里通过设置每个图标的 translationX
     * 来补偿缩放带来的间距变化，使图标在缩放后仍保持视觉等距。
     * 
     * 算法原理：
     * - 收集所有可见图标及其布局信息
     * - 计算每个图标缩放后的视觉宽度差 (widthDelta = originalWidth * (1 - scale))
     * - 使用累积偏移量补偿缩放导致的间距变化
     * - compensationForPrev = prevWidthDelta / 2f (前一个图标的补偿)
     * - compensationForCurr = currWidthDelta / 2f (当前图标的补偿)
     * 
     * 缩放场景处理：
     * - scale < 1.0 (缩小): widthDelta > 0，图标视觉变小，向中间靠拢
     * - scale > 1.0 (放大): widthDelta < 0，图标视觉变大，向外扩展避免重叠
     * - 算法使用 (1f - scale) 自动处理两种情况，无需特殊分支
     * 
     * 边界保护：
     * - 缩放值已被限制在 50%-150% 范围内 (refreshSettings() 中的 coerceIn)
     * - 这确保图标不会过度放大导致严重溢出
     * 
     * @see Requirements 2.14, 2.15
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
        
        // 获取容器宽度用于边界检查
        val containerWidth = container.width
        
        // 计算缩放补偿
        var accumulatedOffset = 0f
        for (i in 1 until visibleIcons.size) {
            val prev = visibleIcons[i - 1]
            val curr = visibleIcons[i]
            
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
            var targetTranslationX = -accumulatedOffset
            
            // 边界检查：防止图标溢出容器（主要针对 scale > 1.0 的情况）
            if (containerWidth > 0) {
                val currVisualRight = curr.originalLeft + curr.originalWidth * curr.scale / 2f + 
                                      curr.originalWidth / 2f + targetTranslationX
                val currVisualLeft = curr.originalLeft + curr.originalWidth / 2f - 
                                     curr.originalWidth * curr.scale / 2f + targetTranslationX
                
                // 如果右边界超出容器，限制偏移量
                if (currVisualRight > containerWidth) {
                    val overflow = currVisualRight - containerWidth
                    targetTranslationX -= overflow
                }
                
                // 如果左边界小于 0，限制偏移量
                if (currVisualLeft < 0) {
                    targetTranslationX -= currVisualLeft
                }
            }
            
            if (curr.view.translationX != targetTranslationX) {
                curr.view.translationX = targetTranslationX
                
                // 同步更新 ViewState 以保持一致性
                val state = getViewState(container, curr.view)
                if (state != null) {
                    setFloatField(state, "translationX", targetTranslationX)
                }
            }
        }
    }

    /** Reflective method lookups are cached: getDeclaredMethod() walked the whole hierarchy per call. */
    private val containerMethods = Collections.synchronizedMap(HashMap<Pair<Class<*>, String>, java.lang.reflect.Method>())

    private fun containerMethod(type: Class<*>, name: String): java.lang.reflect.Method? {
        val key = type to name
        containerMethods[key]?.let { return it }
        var cls: Class<*>? = type
        while (cls != null) {
            val found = runCatching { cls.getDeclaredMethod(name).apply { isAccessible = true } }.getOrNull()
            if (found != null) {
                containerMethods[key] = found
                return found
            }
            cls = cls.superclass
        }
        return null
    }

    private fun getViewState(container: ViewGroup, child: View): Any? {
        if (statusBarViewStateTag == 0) {
            val id = container.context.resources.getIdentifier("status_bar_view_state_tag", "id", container.context.packageName)
            if (id != 0) statusBarViewStateTag = id
        }
        val fromTag = if (statusBarViewStateTag != 0) child.getTag(statusBarViewStateTag) else null
        if (fromTag != null) return fromTag
        val fromHardcoded = child.getTag(TAG_STATUS_BAR_VIEW_STATE)
        if (fromHardcoded != null) return fromHardcoded
        return runCatching {
            viewStateFromChildMethod(container.javaClass)?.invoke(container, child)
        }.getOrNull()
    }

    private val viewStateMethods = Collections.synchronizedMap(HashMap<Class<*>, java.lang.reflect.Method?>())

    private fun viewStateFromChildMethod(type: Class<*>): java.lang.reflect.Method? {
        synchronized(viewStateMethods) {
            if (viewStateMethods.containsKey(type)) return viewStateMethods[type]
        }
        var cls: Class<*>? = type
        while (cls != null) {
            val found = runCatching {
                cls.getDeclaredMethod("getViewStateFromChild", View::class.java).apply { isAccessible = true }
            }.getOrNull()
            if (found != null) {
                synchronized(viewStateMethods) { viewStateMethods[type] = found }
                return found
            }
            cls = cls.superclass
        }
        synchronized(viewStateMethods) { viewStateMethods[type] = null }
        return null
    }

    /**
     * getSlot() only exists on vivo's own icon views, so probing with getMethod() threw a
     * NoSuchMethodException — full stack trace included — for every other child, on every pass.
     * The verdict is cached per class, including the "no such method" one.
     */
    private val slotMethods = Collections.synchronizedMap(HashMap<Class<*>, java.lang.reflect.Method?>())

    private fun slotOf(view: View): String {
        val type = view.javaClass
        val method = synchronized(slotMethods) {
            if (slotMethods.containsKey(type)) {
                slotMethods[type]
            } else {
                runCatching { type.getMethod("getSlot") }.getOrNull().also { slotMethods[type] = it }
            }
        } ?: return ""
        return runCatching { method.invoke(view) as? String }.getOrNull()?.lowercase().orEmpty()
    }

    private fun isWifiView(view: View): Boolean {
        val className = view.javaClass.name.lowercase()
        if (className.contains("wifi")) return true
        val idName = if (view.id != View.NO_ID && view.id != 0) {
            runCatching { view.resources.getResourceEntryName(view.id).lowercase() }.getOrNull().orEmpty()
        } else {
            ""
        }
        if (idName.contains("wifi")) return true
        val slot = slotOf(view)
        if (slot == "wifi" || slot == "wifi_deputy" || slot.contains("wifi")) return true
        val state = runCatching { view.getTag(TAG_STATUS_BAR_VIEW_STATE) }.getOrNull()
        if (state != null) {
            val stateSlot = (readField(state, "slot") as? String)?.lowercase().orEmpty()
            if (stateSlot == "wifi" || stateSlot == "wifi_deputy" || stateSlot.contains("wifi")) return true
        }
        return false
    }

    private fun isStatusBarClock(view: View): Boolean {
        if (view !is TextView) return false
        val className = view.javaClass.name.lowercase()
        val idName = if (view.id != View.NO_ID && view.id != 0) {
            runCatching { view.resources.getResourceEntryName(view.id).lowercase() }.getOrNull().orEmpty()
        } else {
            ""
        }
        val isClockName = className.contains("statusbar.policy.clock") ||
            className.contains("statusbar.widget.statclock") ||
            idName == "clock" ||
            idName == "fake_bar_clock" ||
            idName == "vivo_hood_clock"
        if (!isClockName) return false
        val ancestry = generateSequence(view.parent) { (it as? View)?.parent }
            .take(6)
            .map { it.javaClass.name.lowercase() }
            .toList()
        return ancestry.any {
            it.contains("statusbar") || it.contains("phonestatusbar") || it.contains("keyguardstatusbar")
        }
    }

    /**
     * Called for every View attached in SystemUI (thousands at startup): the resource-name lookup
     * is cached per id, and the id of a view never changes.
     */
    private val superXIds = HashMap<Int, Boolean>()

    private fun isSuperXView(view: View): Boolean {
        val id = view.id
        if (id == View.NO_ID || id == 0) return false
        synchronized(superXIds) { superXIds[id] }?.let { return it }
        val hit = runCatching {
            view.resources.getResourceEntryName(id).lowercase().contains("superx")
        }.getOrDefault(false)
        synchronized(superXIds) { superXIds[id] = hit }
        return hit
    }

    private fun getBatteryScale(context: Context): Float {
        if (!settingsValid) refreshSettings(context)
        return cachedSettings.batteryScale
    }

    private fun getBatteryX(context: Context): Float {
        if (!settingsValid) refreshSettings(context)
        return cachedSettings.batteryX
    }

    private fun getBatteryTextScale(context: Context): Float {
        if (!settingsValid) refreshSettings(context)
        return cachedSettings.batteryTextScale
    }

    private fun getBatteryTextWeight(context: Context): Int {
        if (!settingsValid) refreshSettings(context)
        return cachedSettings.batteryTextWeight
    }

    private fun getWifiScale(context: Context): Float {
        if (!settingsValid) refreshSettings(context)
        return cachedSettings.wifiScale
    }

    private fun getWifiX(context: Context): Float {
        if (!settingsValid) refreshSettings(context)
        return cachedSettings.wifiX
    }

    private fun getClockScale(context: Context): Float {
        if (!settingsValid) refreshSettings(context)
        return cachedSettings.clockScale
    }

    private fun getClockX(context: Context): Float {
        if (!settingsValid) refreshSettings(context)
        return cachedSettings.clockX
    }

    private fun getSystemIconsScale(context: Context): Float {
        if (!settingsValid) refreshSettings(context)
        return cachedSettings.systemIconsScale
    }

    private fun readField(instance: Any, name: String): Any? {
        return runCatching { fieldOf(instance.javaClass, name)?.get(instance) }.getOrNull()
    }

    private fun setFloatField(instance: Any, name: String, value: Float) {
        runCatching { fieldOf(instance.javaClass, name)?.setFloat(instance, value) }
    }

    private fun setIntField(instance: Any, name: String, value: Int) {
        runCatching { fieldOf(instance.javaClass, name)?.setInt(instance, value) }
    }

    /**
     * Field lookups are cached per class + name. The previous version walked the class hierarchy
     * with getDeclaredField() on every single read and write — several times per icon, per status
     * bar update.
     */
    private val fieldCache = Collections.synchronizedMap(HashMap<Pair<Class<*>, String>, java.lang.reflect.Field>())

    private fun fieldOf(type: Class<*>, name: String): java.lang.reflect.Field? {
        val key = type to name
        fieldCache[key]?.let { return it }
        var cls: Class<*>? = type
        while (cls != null) {
            val found = runCatching { cls.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            if (found != null) {
                fieldCache[key] = found
                return found
            }
            cls = cls.superclass
        }
        return null
    }

    companion object {
        const val SETTING_BATTERY_SCALE = "originroottoolbox_statusbar_battery_scale"
        const val SETTING_BATTERY_X = "originroottoolbox_statusbar_battery_x"
        const val SETTING_BATTERY_TEXT_SCALE = "originroottoolbox_statusbar_battery_text_scale"
        const val SETTING_BATTERY_TEXT_WEIGHT = "originroottoolbox_statusbar_battery_text_weight"
        const val SETTING_WIFI_SCALE = "originroottoolbox_statusbar_wifi_scale"
        const val SETTING_WIFI_X = "originroottoolbox_statusbar_wifi_x"
        const val SETTING_CLOCK_SCALE = "originroottoolbox_statusbar_clock_scale"
        const val SETTING_CLOCK_X = "originroottoolbox_statusbar_clock_x"
        const val SETTING_SYSTEM_ICONS_SCALE = "originroottoolbox_statusbar_system_icons_scale"
        private const val TAG_STATUS_BAR_VIEW_STATE = 0x7f0b08b0
        @Volatile
        private var statusBarViewStateTag = 0

        private val installed = AtomicBoolean(false)
        private val observerInstalled = AtomicBoolean(false)
        private val mainHandler = Handler(Looper.getMainLooper())

        private val trackedBatteryViews = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
        private val trackedInnerBatteryViews = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
        private val trackedBatteryPercentViews = Collections.synchronizedMap(WeakHashMap<TextView, Float>())
        private val baseBatteryInnerSizes = Collections.synchronizedMap(WeakHashMap<View, Float>())
        private val trackedClocks = Collections.synchronizedMap(WeakHashMap<TextView, Float>())
        private val trackedContainers = Collections.synchronizedMap(WeakHashMap<ViewGroup, Boolean>())
        private val trackedOtherIcons = Collections.synchronizedMap(WeakHashMap<View, Boolean>())
    }
}
