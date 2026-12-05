package dev.unvoid.originceiler

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import java.util.concurrent.TimeUnit

class OriginIconsApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        
        // 初始化内存优化器
        MemoryOptimizer.initMemoryMonitor(this)
        MemoryOptimizer.initBatteryMonitor(this)
        
        Thread { LsposedScopeSync.sync(applicationInfo.sourceDir) }.start()
        // 应用启动时不再为「BlueLM 俄语化」拉一次 su 去读设置、也不再预解压 Whisper 模型：
        // 该功能已下线，这两步每次冷启动都要起一个 root shell，纯属浪费电。

        // 从旧测试包搬应用内偏好。必须同步、且在界面读偏好之前完成，否则这一轮读到的还是空目录。
        // 只在版本变化后的第一次启动跑，超时兜底避免 su 授权弹窗把冷启动拖成 ANR。
        val preferences = getSharedPreferences("module_runtime", 0)
        if (preferences.getInt("version_code", -1) == BuildConfig.VERSION_CODE) return
        preferences.edit().putInt("version_code", BuildConfig.VERSION_CODE).apply()
        // 脚本自己判断旧目录在不在，App 进程没权限直接看别的包目录。
        shell(FirstRun.prefsScript(packageName), 2000)
        Thread {
            // 首次安装把所有开关落成"关闭"，升级则把旧默认值补写回去，两者都只补空缺。
            FirstRun.script(this)?.let { shell(it, 0) }
            if (!isFolderTestBuild) {
                // 上游的升级清理：把已废弃的键删掉、把锁屏通知设置还原、重启 Copilot 进程。
                shell(
                    "settings put global originroottoolbox_originos7_control_center_editor 0; " +
                        "settings delete global originroottoolbox_material_originos_control_center; " +
                        "LOCKSCREEN_BACKUP=\$(settings get global originicons_lockscreen_unseen_backup); " +
                        "case \"\$LOCKSCREEN_BACKUP\" in 0|1) settings put secure lock_screen_show_only_unseen_notifications \"\$LOCKSCREEN_BACKUP\";; esac; " +
                        "settings delete global originicons_lockscreen_unseen_backup; " +
                        "settings delete global originicons_notification_always_lockscreen; " +
                        "am force-stop com.vivo.ai.copilot; killall com.vivo.ai.copilot 2>/dev/null || true; " +
                        "am force-stop com.vivo.launchercopilot; killall com.vivo.launchercopilot 2>/dev/null || true",
                    0
                )
            }
        }.start()
    }

    private fun shell(command: String, timeoutMs: Long) {
        runCatching {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            if (timeoutMs > 0) {
                if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) process.destroyForcibly()
            } else {
                process.inputStream.bufferedReader().readText()
                process.waitFor()
            }
        }
    }
}
