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

    private fun ensureObserver(context: Context) {
        if (!observerInstalled.compareAndSet(false, true)) return
        val resolver = context.applicationContext.contentResolver
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                // Back to stock: re-apply once (undo), then every hook turns itself off again.
                refreshCustomised(context)
                applyAllTracked(context)
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(SETTING_BATTERY_SCALE), false, observer)
        resolver.registerContentObserver(Settings.Global.getUriFor(SETTING_BATTERY_X), false, observer)
        resolver.registerContentObserver(Settings.Global.getUriFor(SETTING_BATTERY_TEXT_SCALE), false, observer)
        resolver.registerContentObserver(Settings.Global.getUriFor(SETTING_BATTERY_TEXT_WEIGHT), false, observer)
        resolver.registerContentObserver(Settings.Global.getUriFor(SETTING_WIFI_SCALE), false, observer)
        resolver.registerContentObserver(Settings.Global.getUriFor(SETTING_WIFI_X), false, observer)
        resolver.registerContentObserver(Settings.Global.getUriFor(SETTING_CLOCK_SCALE), false, observer)
        resolver.registerContentObserver(Settings.Global.getUriFor(SETTING_CLOCK_X), false, observer)
        resolver.registerContentObserver(Settings.Global.getUriFor(SETTING_SYSTEM_ICONS_SCALE), false, observer)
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
     * 缩放后图标间距修正：当图标被缩小时，原生布局仍按原始宽度排列，
     * 导致图标之间出现重叠或拥挤。这里通过设置每个图标的 translationX
     * 来补偿缩放带来的间距变化，使图标在缩放后仍保持视觉等距。
     * 非原生主题的图标可能尺寸不同，这里统一按缩放比例处理。
     */
    private fun fixIconSpacing(container: ViewGroup, wifiScale: Float, iconsScale: Float) {
        val count = container.childCount
        if (count <= 1) return
        // 计算每个图标的实际可视宽度（缩放后），并设置 translationX 使间距均匀
        var prevRight = 0f
        for (i in 0 until count) {
            val child = container.getChildAt(i) ?: continue
            if (child.visibility == View.GONE) continue
            val isWifi = isWifiView(child)
            val scale = if (isWifi) wifiScale else iconsScale
            if (child.width <= 0) continue
            // 缩放后实际宽度
            val scaledWidth = child.width * scale
            // 原始间距 = child.left - prevRight
            // 目标间距 = 保持与缩放前相同的视觉间距比例
            // 如果图标缩放 < 1，可以适度增加间距避免拥挤
            if (scale < 1f) {
                val extraSpace = child.width * (1f - scale) * 0.3f
                // 只在有前一个图标时调整
                if (i > 0) {
                    val currentTx = child.translationX
                    // 向右微调以补偿缩放导致的拥挤
                    child.translationX = currentTx + extraSpace * 0.5f
                    val state = getViewState(container, child)
                    if (state != null) {
                        val current = (readField(state, "translationX") as? Number)?.toFloat() ?: 0f
                        setFloatField(state, "translationX", current + extraSpace * 0.5f)
                    }
                }
            }
            prevRight = child.left + child.width * scale + child.translationX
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
        return Settings.Global.getInt(context.contentResolver, SETTING_BATTERY_SCALE, 100).toFloat().coerceIn(50f, 150f) / 100f
    }

    private fun getBatteryX(context: Context): Float {
        return Settings.Global.getInt(context.contentResolver, SETTING_BATTERY_X, 0).toFloat().coerceIn(-150f, 150f)
    }

    private fun getBatteryTextScale(context: Context): Float {
        return Settings.Global.getInt(context.contentResolver, SETTING_BATTERY_TEXT_SCALE, 100).toFloat().coerceIn(50f, 150f) / 100f
    }

    private fun getBatteryTextWeight(context: Context): Int {
        return Settings.Global.getInt(context.contentResolver, SETTING_BATTERY_TEXT_WEIGHT, 700).coerceIn(100, 900)
    }

    private fun getWifiScale(context: Context): Float {
        return Settings.Global.getInt(context.contentResolver, SETTING_WIFI_SCALE, 100).toFloat().coerceIn(50f, 150f) / 100f
    }

    private fun getWifiX(context: Context): Float {
        return Settings.Global.getInt(context.contentResolver, SETTING_WIFI_X, 0).toFloat().coerceIn(-150f, 150f)
    }

    private fun getClockScale(context: Context): Float {
        return Settings.Global.getInt(context.contentResolver, SETTING_CLOCK_SCALE, 100).toFloat().coerceIn(50f, 150f) / 100f
    }

    private fun getClockX(context: Context): Float {
        return Settings.Global.getInt(context.contentResolver, SETTING_CLOCK_X, 0).toFloat().coerceIn(-150f, 150f)
    }

    private fun getSystemIconsScale(context: Context): Float {
        return Settings.Global.getInt(context.contentResolver, SETTING_SYSTEM_ICONS_SCALE, 100).toFloat().coerceIn(50f, 150f) / 100f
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
