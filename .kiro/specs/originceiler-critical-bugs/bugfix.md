# Bugfix Requirements Document

## Introduction

本文档定义了 OriginCeiler-zh 项目中六个严重 bug 的修复需求。这些 bug 影响了 Xposed 模块在 vivo/iQOO 设备（OriginOS 6）上的核心功能，包括功能不生效、设置丢失、桌面窗口风格切换无效、Material You 音量面板导致其他模块失效、状态栏图标重叠以及发热问题。

测试设备：
1. iQOO Z10 Turbo Pro (V2453A), OriginOS 6, PD2453B_A_16.1.20.0.W10.V000L1, 12GB+12GB
2. iQOO Neo7 竞速版 (V2232A), OriginOS 6, PD2232C_A_16.3.15.10.W10.V000L1, 16GB

## Bug Analysis

### Current Behavior (Defect)

#### Bug 1: 功能不生效
1.1 WHEN 用户在模块应用内更改设置 AND 设置值通过 `Settings.Global.putInt/putString` 保存成功 THEN 目标应用（如 SystemUI、Launcher）中的 hook 读取设置时获取的是旧值或默认值，导致功能不生效

1.2 WHEN 用户开启某个功能开关 AND 目标应用进程已在运行 THEN hook 内缓存的设置值未更新，功能不生效直到重启目标进程

1.3 WHEN 用户修改设置后 AND 模块提示需要重启 SystemUI/Launcher THEN 重启命令执行失败或目标进程未正确重载模块配置

#### Bug 2: 设置丢失
2.1 WHEN 用户在模块应用内保存设置 AND 应用使用 `SharedPreferences` 存储本地配置 THEN 设置在应用重启后丢失或被重置为默认值

2.2 WHEN 用户修改 `Settings.Global` 设置 AND 设备重启或目标应用重启 THEN 部分 `Settings.Global` 值未正确持久化，恢复为默认值

2.3 WHEN 用户同时修改多个设置项 AND 保存操作并发执行 THEN 部分设置项未被正确保存

#### Bug 3: 桌面窗口风格无法切换
3.1 WHEN 用户在模块设置中切换桌面图标包/风格 AND 设置保存成功 THEN 桌面图标外观完全没有变化

3.2 WHEN 用户切换桌面窗口风格 AND `LauncherIconSettingsHook` 触发重启桌面 THEN 桌面重启后图标缓存未清理，显示的仍是旧图标

3.3 WHEN 用户选择 AOSP 主题图标/ColorOS 图标风格 AND 设置写入 `Settings.Global` THEN `LauncherIconPack` 或相关 hook 读取到的设置值不是用户选择的新值

#### Bug 4: Material You 音量面板问题
4.1 WHEN 用户开启 Material You 音量面板功能 (`materialOriginOsVolume = true`) THEN 音量面板无法正常显示 Material You 风格，或显示异常

4.2 WHEN `MaterialOriginOsVolumeHook.install()` 在 SystemUI 进程中执行 AND hook 安装过程抛出异常 THEN 异常未被完全捕获，导致 SystemUI 进入异常状态

4.3 WHEN Material You 音量面板功能开启 AND `MaterialOriginOsHook` 的 hook 修改了共享资源（如 Resources.getDimension） THEN 其他依赖同一资源的模块功能失效

4.4 WHEN `MaterialOriginOsHook.flags()` 读取设置缓存过期（>1秒） AND 多个 hook 同时调用 `enabled()/statusBarEnabled()/volumeEnabled()` THEN 存在竞态条件导致状态不一致

#### Bug 5: 状态栏图标重叠
5.1 WHEN 状态栏图标数量变化（如信号强度变化、蓝牙连接断开） AND `StatusBarIconScaleHook` 应用了自定义缩放 THEN 图标之间的间距计算错误，导致图标重叠

5.2 WHEN `MaterialOriginOsHook.fitToSlot()` 将替换图标尺寸调整到原图槽位 AND 替换图标比原图大 THEN 负 inset 计算导致图标溢出或重叠

5.3 WHEN `StatusBarIconScaleHook.applyContainerChildren()` 或 `calculateIconTranslations` 被调用 AND 缩放值 ≠ 1.0 THEN `fixIconSpacing()` 未正确补偿缩放导致的视觉宽度变化

5.4 WHEN 下拉通知栏展开时扩展状态栏图标容器渲染图标 AND 使用了与折叠状态栏不同的布局类 THEN 图标缩放和间距逻辑未一致应用

#### Bug 6: 发热严重
6.1 WHEN 模块活跃时（特别是充电时） AND `MaterialOriginOsHook` 的热路径（`getDimension*`, `getDrawable`, `setVisibility` hook）被高频调用 THEN 每次调用都执行 `Settings.Global.getInt()` 跨进程查询，导致 CPU 占用高和发热

6.2 WHEN `StatusBarIconScaleHook` 在每次电量变化、时钟更新、图标状态变化时被调用 THEN 多次读取 9 个 `Settings.Global` 设置值，造成不必要的 IPC 开销

6.3 WHEN `CircleToSearchHook` 中的图标渲染 hook 被高频触发 AND 每次都调用 `currentApplication()` 反射获取 Application THEN 反射调用造成 CPU 和内存压力

6.4 WHEN hook 方法内部调用 `requestLayout()` 或 `invalidate()` AND 该调用发生在布局/绘制过程中 THEN 触发无限布局循环，导致 UI 线程占用高和发热

6.5 WHEN `LauncherIconPack.bitmap()` 被频繁调用 AND 每次调用都读取 `Settings.Global` 获取 scale/mono/invert/tint 设置 THEN 重复的跨进程查询造成不必要的性能开销

### Expected Behavior (Correct)

#### Bug 1: 功能不生效 - 修复
2.1 WHEN 用户在模块应用内更改设置 AND 设置值保存成功 THEN 目标应用的 hook 应在合理时间内（通过 ContentObserver 或进程重启）读取到新值，功能正常生效

2.2 WHEN 用户开启某个功能开关 AND 目标应用进程已在运行 THEN hook 应通过 ContentObserver 监听设置变化并更新缓存，或明确提示用户需要重启相关进程

2.3 WHEN 用户修改设置后 AND 模块提示需要重启 SystemUI/Launcher THEN 重启命令应正确执行，目标进程应重启并重新加载模块配置

#### Bug 2: 设置丢失 - 修复
2.4 WHEN 用户在模块应用内保存设置 AND 应用使用 `SharedPreferences` 存储本地配置 THEN 设置应在应用重启后正确保留，使用 `commit()` 而非 `apply()` 确保同步写入

2.5 WHEN 用户修改 `Settings.Global` 设置 AND 设备重启或目标应用重启 THEN `Settings.Global` 值应正确持久化并在重启后保留

2.6 WHEN 用户同时修改多个设置项 AND 保存操作并发执行 THEN 所有设置项应正确保存，使用同步机制避免竞态条件

#### Bug 3: 桌面窗口风格无法切换 - 修复
2.7 WHEN 用户在模块设置中切换桌面图标包/风格 AND 设置保存成功 THEN 桌面图标应在重启桌面后显示新风格

2.8 WHEN 用户切换桌面窗口风格 AND 触发重启桌面 THEN 系统应清理 `/data/bbkcore/theme/icons` 图标缓存，并设置 `icon_in_db_dirty=true` 标记

2.9 WHEN 用户选择 AOSP 主题图标/ColorOS 图标风格 AND 设置写入成功 THEN `LauncherIconPack` 和相关 hook 应立即读取到新值，或在桌面重启后读取到正确值

#### Bug 4: Material You 音量面板问题 - 修复
2.10 WHEN 用户开启 Material You 音量面板功能 THEN 音量面板应正确显示 Material You 风格，包括滑块、背景色和按钮样式

2.11 WHEN `MaterialOriginOsVolumeHook.install()` 执行 AND 任何 hook 安装步骤失败 THEN 异常应被捕获并记录，不应影响 SystemUI 其他功能正常运行

2.12 WHEN Material You 音量面板功能开启 AND hook 修改资源返回值 THEN 修改应仅影响目标资源，不应波及其他模块依赖的资源

2.13 WHEN 多个 hook 同时检查 enabled 状态 THEN 应使用线程安全的缓存机制，避免竞态条件

#### Bug 5: 状态栏图标重叠 - 修复
2.14 WHEN 状态栏图标数量变化 AND 应用了自定义缩放 THEN 图标间距应根据缩放比例正确计算，图标不应重叠

2.15 WHEN 替换图标比原图大 AND `fitToSlot()` 调整尺寸 THEN inset 值应为非负，图标应完整显示在原槽位内

2.16 WHEN 应用自定义缩放后 THEN `fixIconSpacing()` 应正确补偿缩放导致的视觉宽度变化，保持图标间距一致

2.17 WHEN 下拉通知栏展开时渲染图标 THEN 应使用与折叠状态栏一致的缩放和间距逻辑

#### Bug 6: 发热严重 - 修复
2.18 WHEN 模块活跃时 AND 热路径 hook 被高频调用 THEN 应使用带有效期的缓存机制，避免每次调用都执行跨进程查询（当前 `cachedFlagsAt` 1秒缓存应正确工作）

2.19 WHEN `StatusBarIconScaleHook` 被调用 THEN 应一次性读取所有需要的设置值并缓存，通过 ContentObserver 监听变化时才更新缓存

2.20 WHEN hook 需要获取 Application 实例 THEN 应缓存 Application 引用，避免每次都通过反射获取

2.21 WHEN hook 方法内需要触发重布局 THEN 应检查当前值是否已经与目标值相同，相同则跳过 `requestLayout()` 调用，避免无效重布局

2.22 WHEN `LauncherIconPack.bitmap()` 被调用 THEN 应缓存 effect 相关设置值，仅在设置变化时更新缓存

### Unchanged Behavior (Regression Prevention)

3.1 WHEN 用户未修改任何设置 THEN 系统应保持默认行为，模块 hook 不应产生任何可见影响

3.2 WHEN 用户正常使用手机且模块功能关闭 THEN 手机不应因模块存在而产生额外发热或卡顿

3.3 WHEN SafeMode 启用 (`persist.originceiler.safe_mode=1`) THEN 所有 hook 应被跳过，系统应完全正常运行

3.4 WHEN 玻璃效果（Liquid Glass/Kyant Glass）功能开启 THEN 玻璃效果应正常渲染，不应因修复其他 bug 而受影响

3.5 WHEN 用户使用原有正常工作的功能（如圆形搜索、Pixel 主屏布局） THEN 这些功能应继续正常工作

3.6 WHEN 状态栏图标缩放值为默认值(100%) THEN 状态栏应保持原生外观，不应有任何布局变化

3.7 WHEN Material You 音量面板功能关闭 THEN 音量面板应显示 OriginOS 原生样式

3.8 WHEN 桌面图标包设置为"系统图标" THEN 应显示 vivo/iQOO 原生图标，不应有任何修改

3.9 WHEN 用户在设置页面操作时 THEN 设置页面响应应流畅，不应因 hook 造成卡顿

3.10 WHEN 现有 OriginOS 6 功能正常工作 THEN 修复不应破坏 OriginOS 6 的原生功能
