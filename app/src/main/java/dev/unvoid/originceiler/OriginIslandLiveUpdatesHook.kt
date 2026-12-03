package dev.unvoid.originceiler

import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

class OriginIslandLiveUpdatesHook {
    /** Switch values with the uptime they were read at; see [settingInt]. */
    private val settingCache = HashMap<String, Pair<Long, Int>>()

    /** Reflected getters, keyed by "class#method". */
    private val methodCache = java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Method>()

    fun install(classLoader: ClassLoader) {
        if (overseasHooked.compareAndSet(false, true)) runCatching(::hookOverseasGate).onFailure(XposedBridge::log)
        hookLockIslandVisibility()
        installForLoader(classLoader)
        hookClassLoaderDiscovery()
        hookAlwaysExpanded(classLoader)
    }

    private fun installForLoader(classLoader: ClassLoader) {
        synchronized(hookedLoaders) {
            if (hookedLoaders.containsKey(classLoader)) return
            hookedLoaders[classLoader] = true
        }
        hookAppReminders(classLoader)
        deoptimizeKnownCallers(classLoader)
        runCatching { hookExpandedContentRefresh(classLoader) }.onFailure(XposedBridge::log)
        runCatching { hookIslandUpdateOperation(classLoader) }.onFailure(XposedBridge::log)
        runCatching { hookLiveUpdateDispatch(classLoader) }.onFailure(XposedBridge::log)
        runCatching { hookFlashlightContent(classLoader) }.onFailure(XposedBridge::log)
        registerFlashlightIsland(classLoader)
        attachCards(0)
    }

    /** Call / OTP cards are mirrored between SystemUI and the island process (see IslandNotificationCards). */
    private fun attachCards(attempt: Int) {
        val application = currentApplication()
        if (application != null) {
            IslandNotificationCards.attach(application)
            return
        }
        if (attempt < 30) mainHandler.postDelayed({ attachCards(attempt + 1) }, 500L)
    }

    private fun hookLockIslandVisibility() {
        if (!lockVisibilityHooked.compareAndSet(false, true)) return
        XposedBridge.hookAllMethods(View::class.java, "setVisibility", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as? View ?: return
                if (!lockIslandActive.get() || !isLockIslandContainer(view)) return
                if (param.args.firstOrNull() is Int) param.args[0] = View.VISIBLE
            }
        })
        XposedBridge.hookAllMethods(View::class.java, "setAlpha", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val view = param.thisObject as? View ?: return
                if (!lockIslandActive.get() || !isLockIslandContainer(view)) return
                if (param.args.firstOrNull() is Float) param.args[0] = 1f
            }
        })
    }

    private fun isLockIslandContainer(view: View): Boolean {
        return view.javaClass.name in setOf(
            DYNAMIC_CAPSULE_CLASS,
            "com.vivo.systemuiplugin.superx.statusbar.CapsuleFrameLayout"
        )
    }

    private fun hookClassLoaderDiscovery() {
        if (!classLoaderHooked.compareAndSet(false, true)) return
        XposedBridge.hookAllMethods(ClassLoader::class.java, "loadClass", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val loaded = param.getResult() as? Class<*> ?: return
                val name = loaded.name
                if (name == PLUGIN_LISTENER_CLASS || name == LIVE_POLICY_CLASS || name == DYNAMIC_CAPSULE_CLASS) {
                    loaded.classLoader?.let { loader -> runCatching { installForLoader(loader) }.onFailure(XposedBridge::log) }
                }
            }
        })
    }

    private fun hookOverseasGate() {
        val type = Class.forName("android.os.FtBuild", false, null)
        val method = type.getDeclaredMethod("isOverSeas").apply { isAccessible = true }
        deoptimize(method)
        XposedBridge.hookAllMethods(type, "isOverSeas", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (islandFeaturesEnabled() && relevantCaller()) param.setResult(true)
            }
        })
    }

    private fun hookAppReminders(classLoader: ClassLoader) {
        runCatching {
            val type = Class.forName(
                "com.vivo.systemui.statusbar.notification.settings.island.controllers.AppReminderPreferenceController",
                false,
                classLoader
            )
            type.getDeclaredMethod("isAvailable").apply {
                isAccessible = true
                deoptimize(this)
            }
            XposedBridge.hookAllMethods(type, "isAvailable", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (islandFeaturesEnabled()) param.setResult(true)
                }
            })
        }.onFailure(XposedBridge::log)
        runCatching {
            val settingsType = Class.forName(
                "com.vivo.systemui.statusbar.notification.settings.AtomIslandSettings",
                false,
                classLoader
            )
            val resourcesType = Class.forName(
                "com.vivo.systemuiplugin.systemuisettings.R\$xml",
                false,
                classLoader
            )
            val resourceId = resourcesType.getDeclaredField("vivo_overseas_island_settings").apply { isAccessible = true }.getInt(null)
            settingsType.getDeclaredMethod("getPreferenceScreenResId").apply {
                isAccessible = true
                deoptimize(this)
            }
            XposedBridge.hookAllMethods(settingsType, "getPreferenceScreenResId", object : XC_MethodHook(Int.MAX_VALUE) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (islandFeaturesEnabled()) param.setResult(resourceId)
                }
            })
        }.onFailure(XposedBridge::log)
    }

    private fun hookExpandedContentRefresh(classLoader: ClassLoader) {
        // 尝试多个可能的 DynamicCapsuleContainer 类名（不同 OriginOS 版本可能不同）
        val type = runCatching { Class.forName(DYNAMIC_CAPSULE_CLASS, false, classLoader) }.getOrNull()
            ?: runCatching { Class.forName("com.vivo.island.view.DynamicCapsuleContainer", false, classLoader) }.getOrNull()
            ?: runCatching { Class.forName("com.vivo.systemuiplugin.superx.statusbar.DynamicCapsuleContainer", false, classLoader) }.getOrNull()
            ?: run {
                XposedBridge.log("OriginRootToolbox: DynamicCapsuleContainer class not found on ${android.os.Build.MODEL}")
                return
            }
        // updateDataDisplay 方法名可能也因版本不同而变化，尝试多个候选
        val updateMethod = runCatching {
            type.getDeclaredMethod("updateDataDisplay", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
        }.getOrNull() ?: runCatching {
            type.getDeclaredMethod("updateDataDisplay", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        }.getOrNull() ?: run {
            // 动态查找：找到接收 (int, boolean) 参数的方法
            type.declaredMethods.firstOrNull {
                it.parameterTypes.size == 2 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[1] == Boolean::class.javaPrimitiveType
            }?.apply { isAccessible = true }
        }
        if (updateMethod == null) {
            XposedBridge.log("OriginRootToolbox: updateDataDisplay method not found on DynamicCapsuleContainer for ${android.os.Build.MODEL}")
            return
        }
        deoptimize(updateMethod)
        XposedBridge.hookAllMethods(type, updateMethod.name, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (!islandFeaturesEnabled() || param.args.firstOrNull() != 4) return
                val target = param.thisObject
                if (target !is View) return
                target.postDelayed({
                    runCatching {
                        type.getDeclaredMethod("requestContentUpdate").apply { isAccessible = true }.invoke(target)
                    }
                }, 150L)
            }
        })
    }

    /**
     * 消息上岛时收掉系统的 heads-up 横幅。
     *
     * 岛上的卡片和横幅是同一份内容：微信那种「7 个联系人发来 12 条消息」会同时出现在
     * 胶囊和横幅里，看着就是重复。这里在 SystemUI 决定「这条要不要弹横幅」的那一步直接
     * 否掉；判定和上岛共用 [IslandNotificationCards.isMessage]，开关也共用「消息上岛」，
     * 所以关掉上岛就自动恢复原生横幅。
     *
     * 只拦横幅：通知栏条目、提示音、震动都不动，岛上的卡片本身可点，入口没丢。
     */
    fun hookMessageHeadsUp(classLoader: ClassLoader) {
        if (!headsUpHooked.compareAndSet(false, true)) return
        var hooked = false
        for (name in HEADS_UP_PROVIDERS) {
            val type = runCatching { Class.forName(name, false, classLoader) }.getOrNull() ?: continue
            runCatching {
                val methods = XposedBridge.hookAllMethods(type, "shouldHeadsUp", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!suppressBanner()) return
                        if (isIslandMessage(param.args.firstOrNull())) param.result = false
                    }
                })
                if (methods.isNotEmpty()) {
                    hooked = true
                    XposedBridge.log("OriginRootToolbox: heads-up decision hooked on $name (${methods.size})")
                }
            }.onFailure(XposedBridge::log)
        }
        // 横幅最终都要进 HeadsUpManager。Android 14 起这个类搬到了 ...notification.headsup，
        // 老版本在 ...phone；基类声明 addNotification，个别版本叫 showNotification，都试一遍。
        for (name in HEADS_UP_MANAGERS) {
            val type = runCatching { Class.forName(name, false, classLoader) }.getOrNull() ?: continue
            for (method in HEADS_UP_METHODS) {
                runCatching {
                    val methods = XposedBridge.hookAllMethods(type, method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!suppressBanner()) return
                            if (!isIslandMessage(param.args.firstOrNull())) return
                            val boolean = (param.method as? java.lang.reflect.Method)?.returnType == Boolean::class.javaPrimitiveType
                            param.result = if (boolean) false else null
                        }
                    })
                    if (methods.isNotEmpty()) {
                        hooked = true
                        XposedBridge.log("OriginRootToolbox: heads-up $method hooked on $name (${methods.size})")
                    }
                }.onFailure(XposedBridge::log)
            }
        }
        if (!hooked) XposedBridge.log("OriginRootToolbox: heads-up suppression target not found")
    }

    /** 上岛开着，且用户没有把「隐藏横幅」关掉。 */
    private fun suppressBanner(): Boolean = messagesEnabled() && hideBannerEnabled()

    private fun hideBannerEnabled(): Boolean = settingInt(SETTING_HIDE_BANNER, 1) == 1

    /** [entry] 是 NotificationEntry（或 vivo 的同类包装），取它背后的 SBN 再按上岛规则判一次。 */
    private fun isIslandMessage(entry: Any?): Boolean {
        entry ?: return false
        val sbn = runCatching {
            methodOf(entry.javaClass, "getSbn")?.invoke(entry) as? StatusBarNotification
        }.getOrNull() ?: return false
        return runCatching { IslandNotificationCards.isMessage(sbn.notification) }.getOrDefault(false)
    }

    private fun hookLiveUpdateDispatch(classLoader: ClassLoader) {
        val listenerType = Class.forName(PLUGIN_LISTENER_CLASS, false, classLoader)
        synchronized(hookedDispatchClasses) {
            if (hookedDispatchClasses.containsKey(listenerType)) return
            hookedDispatchClasses[listenerType] = true
        }
        XposedBridge.hookAllMethods(listenerType, "onNotificationPosted", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun afterHookedMethod(param: MethodHookParam) {
                val sbn = param.args.filterIsInstance<StatusBarNotification>().firstOrNull() ?: return
                if (handleNotificationCard(classLoader, sbn)) return
                val notification = sbn.notification
                if (convertedProgressKeys.contains(sbn.key) &&
                    (!isProgressNotification(notification) || isFinishedProgress(notification))
                ) {
                    runCatching { removeFromNativeIsland(classLoader, sbn.key) }.onFailure(XposedBridge::log)
                    convertedProgressKeys.remove(sbn.key)
                    return
                }
                when {
                    enabled() && isLiveUpdate(notification) -> runCatching { sendToNativeIsland(classLoader, sbn, false) }.onFailure(XposedBridge::log)
                    allProgressEnabled() && isProgressNotification(notification) && !isFinishedProgress(notification) -> runCatching {
                        sendToNativeIsland(classLoader, sbn, true)
                    }.onFailure(XposedBridge::log)
                }
            }
        })
        XposedBridge.hookAllMethods(listenerType, "onNotificationRemoved", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val sbn = param.args.filterIsInstance<StatusBarNotification>().firstOrNull() ?: return
                runCatching { removeSourceCard(classLoader, sbn.key) }.onFailure(XposedBridge::log)
                if (!convertedProgressKeys.remove(sbn.key)) return
                runCatching { removeFromNativeIsland(classLoader, sbn.key) }.onFailure(XposedBridge::log)
            }
        })
    }

    private fun hookFlashlightContent(classLoader: ClassLoader) {
        // 尝试多个可能的 CapsuleContentView 类名
        val contentType = runCatching { Class.forName(CAPSULE_CONTENT_CLASS, false, classLoader) }.getOrNull()
            ?: runCatching { Class.forName("com.vivo.island.view.CapsuleContentView", false, classLoader) }.getOrNull()
            ?: runCatching { Class.forName("com.vivo.systemuiplugin.superx.statusbar.CapsuleContentView", false, classLoader) }.getOrNull()
            ?: run {
                XposedBridge.log("OriginRootToolbox: CapsuleContentView class not found on ${android.os.Build.MODEL}")
                return
            }
        synchronized(hookedFlashlightContentClasses) {
            if (hookedFlashlightContentClasses.containsKey(contentType)) return
            hookedFlashlightContentClasses[contentType] = true
        }
        XposedBridge.hookAllMethods(contentType, "setContentView", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val host = param.thisObject as? View ?: return
                IslandNotificationCards.attach(host.context)
                val entryName = runCatching { host.resources.getResourceEntryName(host.id) }.getOrNull() ?: return
                if (entryName != "cap_expanded") return
                val incoming = param.args.firstOrNull() as? View
                val flashlight = flashlightEnabled() && incoming != null &&
                    (incoming is FlashlightIslandControlView || containsFlashlightMarker(incoming))
                // The flashlight card is a narrow iOS-style tile; everything else keeps the stock full-width card.
                host.layoutParams?.let { params ->
                    val width = if (flashlight) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
                    if (params.width != width) {
                        params.width = width
                        host.layoutParams = params
                    }
                }
                if (flashlight && incoming !is FlashlightIslandControlView) param.args[0] = FlashlightIslandControlView(host.context)
                if (!flashlight && incoming != null && incoming !is CallIslandView && incoming !is OtpIslandView &&
                    incoming !is MessageIslandView &&
                    (callsEnabled() || otpEnabled() || messagesEnabled())
                ) {
                    when (val card = IslandNotificationCards.findIn(incoming)) {
                        is IslandNotificationCards.CallCard -> param.args[0] = CallIslandView(host.context, card.islandTitle)
                        is IslandNotificationCards.OtpCard -> param.args[0] = OtpIslandView(host.context, card.islandTitle)
                        is IslandNotificationCards.MessageCard -> param.args[0] = MessageIslandView(host.context, card.islandTitle)
                        null -> Unit
                    }
                }
            }
        })
    }

    private fun containsFlashlightMarker(view: View): Boolean {
        if (view.contentDescription?.toString()?.contains(FLASHLIGHT_TITLE, true) == true) return true
        if (view is TextView && view.text?.toString()?.contains(FLASHLIGHT_TITLE, true) == true) return true
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                if (containsFlashlightMarker(view.getChildAt(index))) return true
            }
        }
        return false
    }

    private fun registerFlashlightIsland(classLoader: ClassLoader) {
        if (!flashlightEnabled()) return
        runCatching { Class.forName(LIVE_POLICY_CLASS, false, classLoader) }.getOrNull() ?: return
        synchronized(flashlightCallbacks) {
            if (flashlightCallbacks.containsKey(classLoader)) return
        }
        val application = currentApplication() ?: return
        val manager = application.getSystemService(Application.CAMERA_SERVICE) as CameraManager
        val cameraId = FlashlightIslandControlView.flashCameraId(application) ?: return
        if (flashlightOffReceiverRegistered.compareAndSet(false, true)) {
            application.registerReceiver(
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        if (intent.action == ACTION_FLASHLIGHT_OFF) runCatching { manager.setTorchMode(cameraId, false) }
                    }
                },
                IntentFilter(ACTION_FLASHLIGHT_OFF),
                Context.RECEIVER_NOT_EXPORTED
            )
        }
        val handler = Handler(Looper.getMainLooper())
        val callback = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(id: String, enabled: Boolean) {
                if (id != cameraId) return
                handler.post {
                    runCatching {
                        val notification = flashlightNotification()
                        if (enabled) {
                            sendToNativeIsland(classLoader, notification, true)
                        } else {
                            removeFromNativeIsland(classLoader, notification.key)
                            convertedProgressKeys.remove(notification.key)
                        }
                    }.onFailure(XposedBridge::log)
                }
            }
        }
        synchronized(flashlightCallbacks) { flashlightCallbacks[classLoader] = callback }
        runCatching { manager.registerTorchCallback(callback, handler) }.onFailure(XposedBridge::log)
    }

    private fun registerLockScreenIsland(classLoader: ClassLoader) {
        if (!lockScreenStateEnabled()) return
        runCatching { Class.forName(LIVE_POLICY_CLASS, false, classLoader) }.getOrNull() ?: return
        synchronized(lockIslandPollers) {
            if (lockIslandPollers.containsKey(classLoader)) return
        }
        val application = currentApplication() ?: return
        val keyguard = application.getSystemService(KeyguardManager::class.java)
        val power = application.getSystemService(PowerManager::class.java)
        val handler = Handler(Looper.getMainLooper())
        var wasShowing = false
        var lastLocked: Boolean? = null
        var hideScheduled = false
        val hide = Runnable {
            hideScheduled = false
            if (keyguard.isKeyguardLocked) return@Runnable
            runCatching { removeFromNativeIsland(classLoader, lockScreenNotification(false).key) }
            convertedProgressKeys.remove(lockScreenNotification(false).key)
            lockIslandActive.set(false)
            wasShowing = false
            lastLocked = null
        }
        lateinit var poller: Runnable
        poller = Runnable {
            if (!lockScreenStateEnabled()) {
                handler.removeCallbacks(hide)
                runCatching { removeFromNativeIsland(classLoader, lockScreenNotification(false).key) }
                convertedProgressKeys.remove(lockScreenNotification(false).key)
                lockIslandActive.set(false)
                return@Runnable
            }
            if (!power.isInteractive) {
                handler.removeCallbacks(hide)
                hideScheduled = false
                if (lockIslandActive.get()) runCatching { removeFromNativeIsland(classLoader, lockScreenNotification(true).key) }
                convertedProgressKeys.remove(lockScreenNotification(true).key)
                lockIslandActive.set(false)
                wasShowing = false
                lastLocked = null
                // Screen off: stop polling, ACTION_SCREEN_ON starts it again.
                return@Runnable
            }
            val showing = keyguard.isKeyguardLocked
            val locked = keyguard.isDeviceLocked
            if (showing) {
                handler.removeCallbacks(hide)
                hideScheduled = false
                wasShowing = true
                if (!lockIslandActive.get() || lastLocked != locked) {
                    lockIslandActive.set(true)
                    runCatching { sendToNativeIsland(classLoader, lockScreenNotification(locked), true) }.onFailure(XposedBridge::log)
                    lastLocked = locked
                }
            } else if (wasShowing || lockIslandActive.get()) {
                if (!lockIslandActive.get() || lastLocked != false) {
                    lockIslandActive.set(true)
                    runCatching { sendToNativeIsland(classLoader, lockScreenNotification(false), true) }.onFailure(XposedBridge::log)
                    lastLocked = false
                }
                if (!hideScheduled) {
                    hideScheduled = true
                    handler.postDelayed(hide, LOCK_HOME_DELAY)
                }
            }
            // Unlocked and the island is gone: nothing changes until the screen goes off and on again.
            if (showing || wasShowing || lockIslandActive.get()) handler.postDelayed(poller, LOCK_POLL_INTERVAL)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_ON || intent.action == Intent.ACTION_USER_PRESENT) {
                    handler.removeCallbacks(poller)
                    handler.post(poller)
                }
            }
        }
        application.registerReceiver(
            receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            Context.RECEIVER_NOT_EXPORTED
        )
        synchronized(lockIslandPollers) { lockIslandPollers[classLoader] = poller }
        handler.post(poller)
    }

    private fun hookLockScreenIslandBean(classLoader: ClassLoader) {
        val beanType = Class.forName("com.vivo.island.data.AtomIslandsBean", false, classLoader)
        synchronized(hookedLockBeanClasses) {
            if (hookedLockBeanClasses.containsKey(beanType)) return
            hookedLockBeanClasses[beanType] = true
        }
        XposedBridge.hookAllMethods(beanType, "forceShowIsland", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (isLockScreenBean(param.thisObject)) param.setResult(true)
            }
        })
        XposedBridge.hookAllMethods(beanType, "forceShowCardInKeyguard", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (isLockScreenBean(param.thisObject)) param.setResult(true)
            }
        })
    }

    private fun isLockScreenBean(bean: Any): Boolean {
        if (!lockScreenStateEnabled() || !lockIslandActive.get()) return false
        val sbn = runCatching { methodOf(bean.javaClass, "getSbn")?.invoke(bean) as? StatusBarNotification }.getOrNull()
        if (sbn != null) return sbn.id == LOCK_NOTIFICATION_ID && sbn.tag == "originceiler_lock_state"
        val notificationId = runCatching { methodOf(bean.javaClass, "getNotificationId")?.invoke(bean)?.toString() }.getOrNull()
        return notificationId?.contains("originceiler_lock_state") == true
    }

    private fun lockScreenNotification(locked: Boolean): StatusBarNotification {
        val application = currentApplication() ?: error("Application is unavailable")
        val packageName = "com.android.systemui"
        val packageInfo = application.packageManager.getApplicationInfo(packageName, 0)
        val icon = Icon.createWithResource(BuildConfig.APPLICATION_ID, if (locked) R.drawable.island_lock else R.drawable.island_unlock)
        val style = Notification.ProgressStyle()
            .addProgressSegment(Notification.ProgressStyle.Segment(1))
            .setProgress(if (locked) 0 else 1)
            .setStyledByProgress(true)
        val notification = Notification.Builder(application, "originceiler_lock_state")
            .setSmallIcon(icon)
            .setContentTitle("")
            .setContentText("")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setStyle(style)
            .build()
        notification.extras.putString(Notification.EXTRA_TEMPLATE, "android.app.Notification\$ProgressStyle")
        notification.extras.putInt("progress_style_business_type", 1)
        notification.extras.putBoolean("notification.superx.showNotify", false)
        notification.extras.putString("island.superx.landingInfo", packageName)
        notification.extras.putParcelable("island.superx.leftInfo.icon", icon)
        notification.extras.putCharSequence("island.superx.leftInfo.content", "")
        return StatusBarNotification(
            packageName,
            packageName,
            LOCK_NOTIFICATION_ID,
            "originceiler_lock_state",
            packageInfo.uid,
            0,
            0,
            notification,
            android.os.UserHandle.getUserHandleForUid(packageInfo.uid),
            System.currentTimeMillis()
        )
    }

    private fun flashlightNotification(): StatusBarNotification {
        val application = currentApplication() ?: error("Application is unavailable")
        val packageName = "com.android.systemui"
        val packageInfo = application.packageManager.getApplicationInfo(packageName, 0)
        val maximum = FlashlightIslandControlView.maximumStrength(application).coerceAtLeast(1)
        val progress = Settings.Global.getInt(application.contentResolver, FlashlightIslandControlView.SETTING_STRENGTH, maximum)
            .coerceIn(1, maximum)
        val icon = Icon.createWithResource(BuildConfig.APPLICATION_ID, R.drawable.ic_flashlight_island_on)
        val style = Notification.ProgressStyle()
            .addProgressSegment(Notification.ProgressStyle.Segment(maximum))
            .setProgress(progress)
            .setStyledByProgress(true)
        val notification = Notification.Builder(application, "originceiler_flashlight")
            .setSmallIcon(icon)
            .setContentTitle(FLASHLIGHT_TITLE)
            .setContentText(FLASHLIGHT_TITLE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setStyle(style)
            .build()
        notification.extras.putString(Notification.EXTRA_TEMPLATE, "android.app.Notification\$ProgressStyle")
        notification.extras.putInt("progress_style_business_type", 1)
        notification.extras.putString("island.superx.landingInfo", packageName)
        notification.extras.putParcelable("island.superx.leftInfo.icon", icon)
        notification.extras.putCharSequence("island.superx.leftInfo.content", "")
        return StatusBarNotification(
            packageName,
            packageName,
            FLASHLIGHT_NOTIFICATION_ID,
            "originceiler_flashlight",
            packageInfo.uid,
            0,
            0,
            notification,
            android.os.UserHandle.getUserHandleForUid(packageInfo.uid),
            System.currentTimeMillis()
        )
    }

    /** Calls and one-time codes: returns true when the notification was turned into an island card. */
    private fun handleNotificationCard(classLoader: ClassLoader, sbn: StatusBarNotification): Boolean {
        if (sbn.tag?.startsWith("originceiler_") == true) return false
        val notification = sbn.notification
        if (callsEnabled() && IslandNotificationCards.isCall(notification)) {
            runCatching { showCallCard(classLoader, sbn) }.onFailure(XposedBridge::log)
            return true
        }
        // A call notification that turned into something else (missed call, call ended) leaves the island.
        if (cardSources[sbn.key]?.tag == CALL_TAG) runCatching { removeSourceCard(classLoader, sbn.key) }
        if (messagesEnabled() && IslandNotificationCards.isMessage(notification)) {
            runCatching { showMessageCard(classLoader, sbn) }.onFailure(XposedBridge::log)
            return true
        }
        if (otpEnabled()) {
            val code = IslandNotificationCards.extractOtp(notification) ?: return false
            runCatching { showOtpCard(classLoader, sbn, code) }.onFailure(XposedBridge::log)
            return true
        }
        return false
    }

    private fun showCallCard(classLoader: ClassLoader, sbn: StatusBarNotification) {
        currentApplication()?.let(IslandNotificationCards::attach)
        val existing = cardSources[sbn.key]
        // Vivo already shows its own capsule for this call: don't duplicate it.
        if (existing == null && nativeTracks(classLoader, sbn.key)) return
        val notification = sbn.notification
        val name = IslandNotificationCards.callName(notification) ?: appLabel(sbn.packageName)
        val actions = IslandNotificationCards.callActions(notification)
        val chronometerBase = IslandNotificationCards.callChronometerBase(notification)
        val subtitle = notification.extras.getCharSequence(Notification.EXTRA_TEXT)
        val title = existing?.title ?: (IslandNotificationCards.MARKER + name)
        val signature = listOf(name, subtitle, chronometerBase != null, actions.joinToString { "${it.kind}:${it.label}" }).joinToString("|")
        IslandNotificationCards.put(
            IslandNotificationCards.CallCard(
                title,
                onDismiss = { mainHandler.post { runCatching { removeSourceCard(classLoader, sbn.key) } } },
                packageName = sbn.packageName,
                name = name,
                subtitle = subtitle,
                chronometerBase = chronometerBase,
                avatar = IslandNotificationCards.callAvatar(notification),
                contentIntent = notification.contentIntent,
                actions = actions
            )
        )
        if (existing != null && existing.signature == signature) return
        val synthetic = cardNotification(sbn, CALL_TAG, title, R.drawable.ic_island_call, "")
        cardSources[sbn.key] = SourceCard(CALL_TAG, title, synthetic.key, signature)
        sendToNativeIsland(classLoader, synthetic, true)
    }

    private fun showMessageCard(classLoader: ClassLoader, sbn: StatusBarNotification) {
        currentApplication()?.let(IslandNotificationCards::attach)
        val notification = sbn.notification
        val text = IslandNotificationCards.messageText(notification) ?: return
        val sender = IslandNotificationCards.messageSender(notification) ?: appLabel(sbn.packageName)
        val signature = "$sender|$text"
        val existing = cardSources[sbn.key]
        if (existing != null && existing.signature == signature) return
        if (existing != null) removeSourceCard(classLoader, sbn.key)
        val title = IslandNotificationCards.MARKER + sender
        IslandNotificationCards.put(
            IslandNotificationCards.MessageCard(
                title,
                onDismiss = { mainHandler.post { runCatching { removeSourceCard(classLoader, sbn.key) } } },
                packageName = sbn.packageName,
                appLabel = appLabel(sbn.packageName),
                sender = sender,
                text = text,
                contentIntent = notification.contentIntent
            )
        )
        // 岛上的胶囊只放得下一行：长文本截到 48 个字，展开后看全文。
        val capsule = if (text.length > 48) text.subSequence(0, 48).toString() + "…" else text
        val synthetic = cardNotification(sbn, MSG_TAG, title, R.drawable.ic_island_message, capsule)
        cardSources[sbn.key] = SourceCard(MSG_TAG, title, synthetic.key, signature)
        sendToNativeIsland(classLoader, synthetic, true)
        mainHandler.postDelayed({
            if (cardSources[sbn.key]?.title == title) runCatching { removeSourceCard(classLoader, sbn.key) }
        }, MSG_TIMEOUT)
    }

    private fun showOtpCard(classLoader: ClassLoader, sbn: StatusBarNotification, code: String) {
        currentApplication()?.let(IslandNotificationCards::attach)
        val existing = cardSources[sbn.key]
        if (existing != null && existing.signature == code) return
        if (existing != null) removeSourceCard(classLoader, sbn.key)
        val title = IslandNotificationCards.MARKER + IslandNotificationCards.MARKER + code
        IslandNotificationCards.put(
            IslandNotificationCards.OtpCard(
                title,
                onDismiss = { mainHandler.post { runCatching { removeSourceCard(classLoader, sbn.key) } } },
                packageName = sbn.packageName,
                appLabel = appLabel(sbn.packageName),
                code = code,
                contentIntent = sbn.notification.contentIntent
            )
        )
        val synthetic = cardNotification(sbn, OTP_TAG, title, R.drawable.ic_island_otp, code)
        cardSources[sbn.key] = SourceCard(OTP_TAG, title, synthetic.key, code)
        sendToNativeIsland(classLoader, synthetic, true)
        mainHandler.postDelayed({
            if (cardSources[sbn.key]?.title == title) runCatching { removeSourceCard(classLoader, sbn.key) }
        }, OTP_TIMEOUT)
    }

    private fun removeSourceCard(classLoader: ClassLoader, sourceKey: String) {
        val entry = cardSources.remove(sourceKey) ?: return
        IslandNotificationCards.remove(entry.title)
        convertedProgressKeys.remove(entry.syntheticKey)
        removeFromNativeIsland(classLoader, entry.syntheticKey)
    }

    private fun nativeTracks(classLoader: ClassLoader, key: String): Boolean = runCatching {
        val policyType = Class.forName(LIVE_POLICY_CLASS, false, classLoader)
        val policy = policyType.getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null)
        (policyType.getDeclaredField("mCurrentShowChipsNotisInfo").apply { isAccessible = true }.get(policy) as? Map<*, *>)
            ?.containsKey(key) == true
    }.getOrDefault(false)

    private fun appLabel(packageName: String): CharSequence {
        val application = currentApplication() ?: return packageName
        return runCatching {
            application.packageManager.getApplicationLabel(application.packageManager.getApplicationInfo(packageName, 0))
        }.getOrDefault(packageName)
    }

    private fun cardNotification(
        source: StatusBarNotification,
        tag: String,
        title: String,
        iconRes: Int,
        leftContent: CharSequence
    ): StatusBarNotification {
        val application = currentApplication() ?: error("Application is unavailable")
        val packageName = "com.android.systemui"
        val packageInfo = application.packageManager.getApplicationInfo(packageName, 0)
        val icon = Icon.createWithResource(BuildConfig.APPLICATION_ID, iconRes)
        val style = Notification.ProgressStyle()
            .addProgressSegment(Notification.ProgressStyle.Segment(1))
            .setProgress(1)
            .setStyledByProgress(true)
        val notification = Notification.Builder(application, tag)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setStyle(style)
            .build()
        notification.extras.putString(Notification.EXTRA_TEMPLATE, "android.app.Notification\$ProgressStyle")
        notification.extras.putInt("progress_style_business_type", 1)
        notification.extras.putBoolean("notification.superx.showNotify", false)
        notification.extras.putString("island.superx.landingInfo", packageName)
        notification.extras.putParcelable("island.superx.leftInfo.icon", icon)
        notification.extras.putCharSequence("island.superx.leftInfo.content", leftContent)
        return StatusBarNotification(
            packageName,
            packageName,
            source.key.hashCode(),
            tag,
            packageInfo.uid,
            0,
            0,
            notification,
            android.os.UserHandle.getUserHandleForUid(packageInfo.uid),
            System.currentTimeMillis()
        )
    }

    private fun removeFromNativeIsland(classLoader: ClassLoader, notificationKey: String) {
        val policyType = Class.forName(LIVE_POLICY_CLASS, false, classLoader)
        val policy = policyType.getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null)
        policyType.getDeclaredMethod("deleteNotification", String::class.java)
            .apply { isAccessible = true }
            .invoke(policy, notificationKey)
    }

    private fun hookIslandUpdateOperation(classLoader: ClassLoader) {
        val proxyType = Class.forName(ISLAND_SERVICE_PROXY_CLASS, false, classLoader)
        synchronized(hookedIslandProxyClasses) {
            if (hookedIslandProxyClasses.containsKey(proxyType)) return
            hookedIslandProxyClasses[proxyType] = true
        }
        XposedBridge.hookAllMethods(proxyType, "postIslandDataBean", object : XC_MethodHook(Int.MAX_VALUE) {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val bean = param.args.firstOrNull() ?: return
                if (isLockScreenBean(bean)) {
                    bean.javaClass.getMethod("setForceShowIsland", Boolean::class.javaPrimitiveType).invoke(bean, true)
                    bean.javaClass.getMethod("setForceShowCardInKeyguard", Boolean::class.javaPrimitiveType).invoke(bean, true)
                }
                val operation = convertedProgressOperation.get() ?: return
                bean.javaClass.methods.firstOrNull {
                    it.name == "setOperation" && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType))
                }?.invoke(bean, operation)
            }
        })
    }

    private fun sendToNativeIsland(classLoader: ClassLoader, source: StatusBarNotification, convertProgress: Boolean) {
        val policyType = Class.forName(LIVE_POLICY_CLASS, false, classLoader)
        val policy = policyType.getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null)
        val tracked = policyType.getDeclaredField("mCurrentShowChipsNotisInfo").apply { isAccessible = true }
            .get(policy) as? Map<*, *>
        if (!convertProgress && tracked?.containsKey(source.key) == true) {
            if (allProgressEnabled() && isProgressNotification(source.notification)) convertedProgressKeys.add(source.key)
            return
        }
        val isConvertedUpdate = convertProgress && convertedProgressKeys.contains(source.key)
        val sbn = if (convertProgress) convertedProgressNotification(source, isConvertedUpdate) else source
        val template = sbn.notification.extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        if (convertProgress) convertedProgressOperation.set(if (isConvertedUpdate) 1 else 0)
        try {
            if (template.endsWith("\$ProgressStyle")) {
                policyType.getDeclaredMethod("handleProgressStyleNotification", StatusBarNotification::class.java, Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }
                    .invoke(policy, sbn, false)
            } else {
                policyType.getDeclaredMethod("handleOnGoingNotification", StatusBarNotification::class.java)
                    .apply { isAccessible = true }
                    .invoke(policy, sbn)
            }
        } finally {
            if (convertProgress) convertedProgressOperation.remove()
        }
        if (convertProgress || allProgressEnabled() && isProgressNotification(source.notification)) convertedProgressKeys.add(source.key)
    }

    private fun convertedProgressNotification(source: StatusBarNotification, update: Boolean): StatusBarNotification {
        val application = currentApplication() ?: error("Application is unavailable")
        val original = source.notification
        val extras = original.extras
        val maximum = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 100).coerceAtLeast(1)
        val progress = extras.getInt(Notification.EXTRA_PROGRESS, 0).coerceIn(0, maximum)
        val indeterminate = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
        val style = Notification.ProgressStyle()
            .addProgressSegment(Notification.ProgressStyle.Segment(maximum))
            .setProgress(progress)
            .setProgressIndeterminate(indeterminate)
            .setStyledByProgress(true)
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)
            ?: runCatching {
                val info = application.packageManager.getApplicationInfo(source.packageName, 0)
                application.packageManager.getApplicationLabel(info)
            }.getOrNull()
            ?: source.packageName
        val content = extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)
            ?: if (indeterminate) "In progress" else "$progress / $maximum"
        val icon = original.smallIcon ?: runCatching {
            val info = application.packageManager.getApplicationInfo(source.packageName, 0)
            Icon.createWithResource(source.packageName, info.icon)
        }.getOrNull()
        val builder = Notification.Builder(application, original.channelId.orEmpty())
            .setContentTitle(title)
            .setContentText(content)
            .setContentIntent(original.contentIntent)
            .setDeleteIntent(original.deleteIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setWhen(original.`when`)
            .setShowWhen(original.`when` > 0L)
            .setColor(original.color)
            .setStyle(style)
        if (icon != null) builder.setSmallIcon(icon)
        val converted = builder.build()
        converted.extras.putAll(original.extras)
        converted.extras.putString(Notification.EXTRA_TEMPLATE, "android.app.Notification\$ProgressStyle")
        converted.extras.putInt("notification.superx.operation", if (update) 1 else 0)
        converted.extras.putBoolean("notification.superx.showNotify", false)
        converted.extras.putInt("notification.superx.template", 1)
        converted.extras.putParcelable("notification.superx.clickResp", original.contentIntent)
        converted.extras.putString("notification.superx.scene", "PROGRESS")
        converted.extras.putBundle("notification.superx.baseInfos", Bundle().apply {
            putParcelable("notification.superx.baseInfos.icon", icon)
            putCharSequence("notification.superx.baseInfos.title", title)
            putCharSequence("notification.superx.baseInfos.content", content)
        })
        return StatusBarNotification(
            source.packageName,
            source.opPkg,
            source.id,
            source.tag,
            source.uid,
            0,
            0,
            converted,
            source.user,
            source.postTime
        )
    }

    private fun hookAlwaysExpanded(classLoader: ClassLoader) {
        val rowType = runCatching {
            Class.forName("com.android.systemui.statusbar.notification.row.ExpandableNotificationRow", false, classLoader)
        }.getOrNull() ?: return
        synchronized(hookedRowClasses) {
            if (hookedRowClasses.containsKey(rowType)) return
            hookedRowClasses[rowType] = true
        }
        listOf("setUserExpanded", "setSystemExpanded", "setExpandable").forEach { methodName ->
            XposedBridge.hookAllMethods(rowType, methodName, object : XC_MethodHook(Int.MAX_VALUE) {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!enabled() || !isLiveUpdateRow(param.thisObject)) return
                    if (param.args.isNotEmpty() && param.args[0] is Boolean) param.args[0] = true
                }
            })
        }
        listOf("onNotificationUpdated", "updateNotification", "resetUserExpansion").forEach { methodName ->
            XposedBridge.hookAllMethods(rowType, methodName, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (enabled() && isLiveUpdateRow(param.thisObject)) forceExpanded(param.thisObject)
                }
            })
        }
    }

    private fun isLiveUpdateRow(row: Any): Boolean {
        val sbn = runCatching {
            row.javaClass.getMethod("getStatusBarNotification").invoke(row) as? StatusBarNotification
        }.getOrNull() ?: return false
        return isLiveUpdate(sbn.notification)
    }

    private fun forceExpanded(row: Any) {
        row.javaClass.methods.firstOrNull {
            it.name == "setSystemExpanded" && it.parameterTypes.size == 1 && it.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }?.invoke(row, true)
        row.javaClass.methods.firstOrNull {
            it.name == "setUserExpanded" && it.parameterTypes.size == 1 && it.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }?.invoke(row, true)
        (row as? View)?.requestLayout()
    }

    private fun isLiveUpdate(notification: Notification): Boolean {
        if (Build.VERSION.SDK_INT < 36) return false
        if (notification.flags and Notification.FLAG_PROMOTED_ONGOING != 0) return true
        return notification.extras.getBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, false) &&
            notification.flags and Notification.FLAG_ONGOING_EVENT != 0
    }

    private fun deoptimizeKnownCallers(classLoader: ClassLoader) {
        val classes = listOf(
            "com.vivo.systemuiplugin.superx.notification.ongoing.SuperXOnGoingNotificationPolicy\$1",
            "com.vivo.systemuiplugin.superx.notification.ongoing.SuperXOnGoingNotificationPolicy",
            "com.vivo.systemuiplugin.superx.statusbar.CapsuleFrameLayout",
            "com.vivo.island.SuperXNotificationDataController",
            "com.vivo.island.template.AtomMainIslandLeftTemplate",
            "com.vivo.island.template.AtomSideIslandTemplate",
            "com.android.systemui.statusbar.notification.headsup.HeadsUpManagerImpl",
            "com.android.systemui.statusbar.notification.collection.coordinator.HeadsUpCoordinator"
        )
        classes.forEach { name ->
            runCatching {
                Class.forName(name, false, classLoader).declaredMethods
                    .filter { relevantMethod(name, it) }
                    .forEach {
                        it.isAccessible = true
                        deoptimize(it)
                    }
            }.onFailure(XposedBridge::log)
        }
    }

    private fun relevantMethod(className: String, method: Method): Boolean {
        val name = method.name
        return when {
            className.endsWith("SuperXOnGoingNotificationPolicy\$1") -> name == "onSuperXNotificationArrived" || name == "onSuperXNotificationRemoved"
            className.endsWith("SuperXOnGoingNotificationPolicy") -> name == "handlePackageDied" || name == "onHeadsUpNotificationArrived" || name == "isOverseasTravel"
            className.endsWith("CapsuleFrameLayout") -> name.contains("lambda\$new")
            className.endsWith("SuperXNotificationDataController") -> name == "notifyArrived"
            className.endsWith("AtomMainIslandLeftTemplate") || className.endsWith("AtomSideIslandTemplate") -> name.contains("update") || name.contains("lambda\$")
            className.endsWith("HeadsUpManagerImpl") -> name == "showNotification"
            className.endsWith("HeadsUpCoordinator") -> true
            else -> false
        }
    }

    private fun deoptimize(method: Method) {
        runCatching {
            XposedBridge::class.java.getDeclaredMethod("deoptimizeMethod", java.lang.reflect.Member::class.java)
                .invoke(null, method)
        }.onFailure(XposedBridge::log)
    }

    private fun relevantCaller(): Boolean {
        return Thread.currentThread().stackTrace.any { element ->
            val name = element.className
            name.startsWith("com.vivo.island.") ||
                name.startsWith("com.vivo.systemui.statusbar.notification.settings.island.") ||
                name == LIVE_POLICY_CLASS && element.methodName == "isOverseasTravel"
        }
    }

    private fun enabled(): Boolean {
        val application = currentApplication() ?: return false
        return Settings.Global.getInt(application.contentResolver, SETTING_ENABLED, 0) == 1
    }

    private fun allProgressEnabled(): Boolean {
        val application = currentApplication() ?: return false
        return Settings.Global.getInt(application.contentResolver, SETTING_ALL_PROGRESS, 0) == 1
    }

    private fun flashlightEnabled(): Boolean {
        val application = currentApplication() ?: return false
        return Settings.Global.getInt(application.contentResolver, SETTING_FLASHLIGHT, 0) == 1
    }

    private fun lockScreenStateEnabled(): Boolean {
        val application = currentApplication() ?: return false
        return Settings.Global.getInt(application.contentResolver, SETTING_LOCK_SCREEN_STATE, 0) == 1
    }

    private fun callsEnabled(): Boolean {
        val application = currentApplication() ?: return false
        return Settings.Global.getInt(application.contentResolver, SETTING_CALLS, 0) == 1
    }

    private fun otpEnabled(): Boolean {
        val application = currentApplication() ?: return false
        return Settings.Global.getInt(application.contentResolver, SETTING_OTP, 0) == 1
    }

    private fun messagesEnabled(): Boolean = settingInt(SETTING_MESSAGES, 0) == 1

    /**
     * Switches read on the notification path. Notifications arrive a few times a minute, but each
     * read is a binder round trip to system_server, and a burst of group updates would repeat it
     * for every child. One second of staleness is invisible: the switches are applied on the next
     * notification anyway.
     */
    private fun settingInt(key: String, fallback: Int): Int {
        val now = SystemClock.elapsedRealtime()
        synchronized(settingCache) {
            settingCache[key]?.let { (at, value) -> if (now - at < 1000L) return value }
        }
        val application = currentApplication() ?: return fallback
        val value = runCatching {
            Settings.Global.getInt(application.contentResolver, key, fallback)
        }.getOrDefault(fallback)
        synchronized(settingCache) { settingCache[key] = now to value }
        return value
    }

    /** Reflection lookups are per class, not per notification. */
    private fun methodOf(type: Class<*>, name: String): java.lang.reflect.Method? {
        val key = type.name + "#" + name
        methodCache[key]?.let { return it }
        val method = runCatching { type.getMethod(name) }.getOrNull() ?: return null
        methodCache[key] = method
        return method
    }

    private fun islandFeaturesEnabled(): Boolean =
        enabled() || allProgressEnabled() || flashlightEnabled() || callsEnabled() || otpEnabled() || messagesEnabled()

    private fun currentApplication(): Application? {
        return runCatching {
            Class.forName("android.app.ActivityThread").getDeclaredMethod("currentApplication").invoke(null) as? Application
        }.getOrNull()
    }

    companion object {
        const val SETTING_ENABLED = "originroottoolbox_live_updates_origin_island"
        const val SETTING_ALL_PROGRESS = "originroottoolbox_all_progress_origin_island"
        const val SETTING_FLASHLIGHT = "originroottoolbox_flashlight_origin_island"
        const val SETTING_LOCK_SCREEN_STATE = "originroottoolbox_lock_screen_state_origin_island"
        const val SETTING_CALLS = "originroottoolbox_calls_origin_island"
        const val SETTING_OTP = "originroottoolbox_otp_origin_island"
        const val SETTING_MESSAGES = "originroottoolbox_messages_origin_island"
        /** 消息已经上岛时，是否还弹系统的 heads-up 横幅；默认不弹（1）。 */
        const val SETTING_HIDE_BANNER = "originroottoolbox_messages_hide_banner"
        private const val CALL_TAG = "originceiler_call"
        private const val OTP_TAG = "originceiler_otp"
        private const val MSG_TAG = "originceiler_msg"
        private const val MSG_TIMEOUT = 9_000L
        private const val OTP_TIMEOUT = 60_000L
        private const val PLUGIN_LISTENER_CLASS = "com.vivo.systemuiplugin.systemui.statusbar.notification.PluginNotificationListenerImpl"
        private const val LIVE_POLICY_CLASS = "com.vivo.systemuiplugin.superx.notification.ongoing.SuperXOnGoingNotificationPolicy"
        private const val DYNAMIC_CAPSULE_CLASS = "com.vivo.island.view.DynamicCapsuleContainer"
        private const val ISLAND_SERVICE_PROXY_CLASS = "com.vivo.systemuiplugin.systemui.islands.IslandServiceProxy"
        private const val CAPSULE_CONTENT_CLASS = "com.vivo.island.view.CapsuleContentView"
        private const val FLASHLIGHT_TITLE = "手电筒"
        private const val FLASHLIGHT_NOTIFICATION_ID = 0x4f49
        private const val ACTION_FLASHLIGHT_OFF = "com.android.systemui.action.ORIGINCEILER_FLASHLIGHT_OFF"
        private const val LOCK_NOTIFICATION_ID = 0x4f4c
        private const val LOCK_POLL_INTERVAL = 150L
        private const val LOCK_HOME_DELAY = 1000L
        private val overseasHooked = AtomicBoolean(false)
        private val classLoaderHooked = AtomicBoolean(false)
        private val hookedLoaders = Collections.synchronizedMap(WeakHashMap<ClassLoader, Boolean>())
        private val hookedDispatchClasses = Collections.synchronizedMap(WeakHashMap<Class<*>, Boolean>())
        private val hookedRowClasses = Collections.synchronizedMap(WeakHashMap<Class<*>, Boolean>())
        private val hookedIslandProxyClasses = Collections.synchronizedMap(WeakHashMap<Class<*>, Boolean>())
        private val hookedFlashlightContentClasses = Collections.synchronizedMap(WeakHashMap<Class<*>, Boolean>())
        private val hookedLockBeanClasses = Collections.synchronizedMap(WeakHashMap<Class<*>, Boolean>())
        private val flashlightCallbacks = Collections.synchronizedMap(WeakHashMap<ClassLoader, CameraManager.TorchCallback>())
        private val flashlightOffReceiverRegistered = AtomicBoolean(false)
        private val lockVisibilityHooked = AtomicBoolean(false)
        private val headsUpHooked = AtomicBoolean(false)
        private val HEADS_UP_PROVIDERS = arrayOf(
            "com.android.systemui.statusbar.phone.NotificationInterruptStateProviderImpl",
            "com.android.systemui.statusbar.notification.interruption.NotificationInterruptStateProviderImpl"
        )
        private val HEADS_UP_MANAGERS = arrayOf(
            "com.android.systemui.statusbar.notification.headsup.HeadsUpManager",
            "com.android.systemui.statusbar.notification.headsup.HeadsUpManagerImpl",
            "com.android.systemui.statusbar.phone.HeadsUpManager",
            "com.android.systemui.statusbar.phone.HeadsUpManagerPhone"
        )
        private val HEADS_UP_METHODS = arrayOf("addNotification", "showNotification")
        private val lockIslandActive = AtomicBoolean(false)
        private val lockIslandPollers = Collections.synchronizedMap(WeakHashMap<ClassLoader, Runnable>())
        private val convertedProgressKeys = Collections.synchronizedSet(mutableSetOf<String>())
        private val convertedProgressOperation = ThreadLocal<Int>()
        private val mainHandler = Handler(Looper.getMainLooper())
        private val cardSources = java.util.concurrent.ConcurrentHashMap<String, SourceCard>()

        private class SourceCard(val tag: String, val title: String, val syntheticKey: String, val signature: String)

        private fun isProgressNotification(notification: Notification): Boolean {
            if (notification.category == Notification.CATEGORY_TRANSPORT || notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) return false
            if (notification.category == Notification.CATEGORY_MESSAGE ||
                notification.extras.containsKey(Notification.EXTRA_MESSAGES) ||
                notification.extras.containsKey(Notification.EXTRA_HISTORIC_MESSAGES)
            ) return false
            if (notification.actions.orEmpty().any { action ->
                    !action.remoteInputs.isNullOrEmpty() ||
                        action.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY ||
                        action.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ
                }
            ) return false
            val template = notification.extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
            if (template.endsWith("\$ProgressStyle")) return true
            val hasProgress = notification.extras.containsKey(Notification.EXTRA_PROGRESS)
            val maximum = notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
            val indeterminate = notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)
            return hasProgress && (maximum > 0 || indeterminate)
        }

        private fun isFinishedProgress(notification: Notification): Boolean {
            if (notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)) return false
            val maximum = notification.extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
            val progress = notification.extras.getInt(Notification.EXTRA_PROGRESS, 0)
            return maximum > 0 && progress >= maximum
        }
    }
}
