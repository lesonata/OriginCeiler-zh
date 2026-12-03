package dev.unvoid.originceiler

/**
 * 安全模式：一条系统属性，决定模块是否完全停摆。
 *
 * 为什么不用 Settings.Global：入口 [CircleToSearchHook.handleLoadPackage] 执行时还没有
 * Context，读不了 Settings。属性不需要 Context，任何进程都能读，而且 persist 前缀会跨重启
 * 保留 —— 这正好是"系统被模块搞坏、只能重启"时最需要的性质。
 *
 * 出问题时的两条退路（都不需要进 LSPosed）：
 *   adb shell su -c "setprop persist.originceiler.safe 1"
 *   或在应用里打开「安全模式」开关
 * 重启后所有进程照常启动，模块一行补丁都不打。
 */
object SafeMode {

    private const val PROPERTY = "persist.originceiler.safe"

    @Volatile
    private var cached: Boolean? = null

    /** 每个被挂钩的进程在入口读一次，结果缓存在进程内。 */
    val enabled: Boolean
        get() = cached ?: read().also { cached = it }

    fun invalidate() {
        cached = null
    }

    private fun read(): Boolean = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val get = cls.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, PROPERTY, "0") as? String)?.trim() == "1"
    }.getOrDefault(false)

    /** 应用进程里通过 su 写属性，返回是否写成功。 */
    fun write(enabled: Boolean): Boolean = runCatching {
        val process = ProcessBuilder(
            "su", "-c", "setprop $PROPERTY ${if (enabled) 1 else 0}"
        ).redirectErrorStream(true).start()
        process.inputStream.bufferedReader().readText()
        process.waitFor()
        cached = null
        // setprop 被属性服务拒绝时只打一行日志、退出码仍是 0，所以以回读结果为准。
        read() == enabled
    }.getOrDefault(false)
}
