package dev.unvoid.originceiler

import android.content.ContentResolver
import android.content.Context
import android.provider.Settings

/**
 * 首次安装与升级的一次性设置落盘。
 *
 * 两个诉求都由这一次写入解决，之后所有读取路径都不必再区分新老用户：
 *
 * 1. **全新安装一切默认关闭**。模块只要有一个开关是开的，就会去改系统外观；新用户装完应该先
 *    看到"什么都没变"，再自己一项项打开。所以首次启动时把每个功能开关显式写成 0。
 * 2. **升级用户的配置和手感不变**。新版把几个默认值调成了更省电的值（背景截图间隔、光照重绘
 *    阈值）。老用户从没设置过这些项，读取时会直接吃到新默认值，等于被偷偷改了行为。首次启动
 *    时把旧默认值写进去，就等于"升级前后完全一致"。
 *
 * 判定新装的办法：本模块的设置全部存在 Settings.Global，卸载也不会清掉，所以"一个键都没被写
 * 过"只可能发生在全新安装。反过来，只要探针里有一个键存在，就是升级用户，绝不能覆盖他已有的
 * 值——因此所有写入都走 put_if_absent，只补空缺。
 */
object FirstRun {
    /** 迁移版本。以后若再改默认值，递增这个数，老用户会在下次启动被补写一次。 */
    private const val SCHEMA = 2
    private const val KEY_SCHEMA = "originceiler_schema"

    /**
     * 判定"配置过没有"的探针，每个功能域取一个键。只列功能开关，不列备份/迁移用的临时键：
     * 后者可能由升级脚本写入，出现它并不代表用户真的配置过。
     */
    private val PROBE_KEYS = listOf(
        "originceiler_ios_icon_enabled",
        "originroottoolbox_centered_clock_glass",
        "originicons_circle_to_search",
        "originicons_themed_launcher_icons",
        "originicons_statusbar_wifi_pack",
        "originroottoolbox_statusbar_battery_scale",
        "originceiler_lv_enable",
        "originceiler_kg_notifications",
        "originroottoolbox_settings_adaptive_theme",
        "originicons_power_button_gemini",
    )

    /**
     * 全新安装时显式关掉的开关。默认值本来就是 0 的也列进来：这样"默认关闭"是写在系统里的
     * 事实，而不是依赖每个读取点各自记得写对默认值。
     */
    private val ALL_SWITCHES = listOf(
        "originceiler_ios_icon_enabled",
        "originroottoolbox_centered_clock_glass",
        "originicons_circle_to_search",
        "originicons_pixel_home_layout",
        "originicons_pixel_google_identity",
        "originicons_power_button_gemini",
        "originicons_hide_vivo_service_error",
        "originicons_aosp_volume_bar",
        "originicons_aosp_statusbar",
        "originicons_themed_launcher_icons",
        "originicons_allow_all_media_players",
        "originicons_disable_private_dns_vpn",
        "originicons_control_center_icon_pack",
        "originroottoolbox_restore_google_assistant",
        "originroottoolbox_bypass_gemini_region",
        "originroottoolbox_remove_package_installer_boot",
        "originroottoolbox_settings_adaptive_theme",
        "originceiler_lv_enable",
        "originceiler_lv_liquid_glass",
        "originceiler_lv_island",
        "originceiler_kg_notifications",
        "originceiler_kg_tiles",
        "originceiler_kg_folders",
        "originceiler_kg_dock",
        "originceiler_kg_pin_keys",
        "originceiler_kg_headsup_pop",
        "originceiler_kg_clock",
        "originceiler_kg_app_menu",
        "originceiler_kg_sidebar",
        "originceiler_kg_window_manager",
        "originceiler_kg_notification_buttons",
        "originceiler_kg_dialogs",
        "originceiler_kg_recents_clear",
        "originceiler_kg_controls",
    )

    /** 旧版本默认是开、升级时必须替用户保持开启的开关。 */
    private val LEGACY_ON = listOf(
        "originceiler_ios_icon_enabled",
        "originroottoolbox_centered_clock_glass",
    )

    /** 新版改过默认值的数值项：升级时写回旧值，行为与升级前一致。 */
    private val LEGACY_NUMBERS = listOf(
        "originceiler_kg_refresh_ms" to 1500,
        "originceiler_kg_home_refresh_ms" to 600,
        "originceiler_kg_light_step" to 25,
        "originceiler_kg_light_gap_ms" to 50,
    )

    /** 旧并行测试包的私有数据目录，仅用于把应用内偏好搬过来。 */
    private const val OLD_PACKAGE = "dev.unvoid.originceiler.foldertest"

    fun isFreshInstall(cr: ContentResolver): Boolean =
        PROBE_KEYS.none { runCatching { Settings.Global.getString(cr, it) }.getOrNull() != null }

    /**
     * 把旧测试包 `shared_prefs` 里的应用内偏好（图标着色等）搬过来。必须在界面读取偏好之前
     * 同步跑完，否则新进程已经读到空目录，搬过来的文件这一轮不生效。
     *
     * 目录属主是 root 时要改回应用自己，否则下次写入会失败。
     */
    fun prefsScript(packageName: String): String =
        "O=/data/data/$OLD_PACKAGE/shared_prefs; N=/data/data/$packageName/shared_prefs; " +
            "if [ -d \"\$O\" ]; then mkdir -p \"\$N\"; " +
            "for f in \"\$O\"/*.xml; do [ -f \"\$f\" ] && [ ! -f \"\$N/\$(basename \"\$f\")\" ] && cp \"\$f\" \"\$N/\"; done; " +
            "OWNER=\$(stat -c %u:%g /data/data/$packageName); chown -R \"\$OWNER\" \"\$N\"; fi"

    /**
     * 返回要交给 su 执行的脚本；已经迁移过则返回 null，调用方直接跳过，不再起 shell。
     */
    fun script(context: Context): String? {
        val cr = context.contentResolver
        val done = runCatching { Settings.Global.getInt(cr, KEY_SCHEMA, 0) }.getOrDefault(0)
        if (done >= SCHEMA) return null
        val fresh = isFreshInstall(cr)
        return buildString {
            // 只补空缺：用户显式设过的值一律不覆盖。
            append("p(){ v=\$(settings get global \"\$1\"); if [ \"\$v\" = null ] || [ -z \"\$v\" ]; then settings put global \"\$1\" \"\$2\"; fi; }; ")
            if (fresh) {
                ALL_SWITCHES.forEach { append("p $it 0; ") }
            } else {
                LEGACY_ON.forEach { append("p $it 1; ") }
                LEGACY_NUMBERS.forEach { (key, value) -> append("p $key $value; ") }
            }
            append("settings put global $KEY_SCHEMA $SCHEMA")
        }
    }
}
