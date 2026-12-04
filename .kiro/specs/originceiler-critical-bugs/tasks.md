# Implementation Plan

## 阶段 1: 探索性测试（验证 Bug 存在）

- [x] 1. 编写 Bug 条件探索测试
  - **Property 1: Bug Condition** - 设置同步延迟与缓存失效
  - **CRITICAL**: 此测试必须在未修复代码上执行
  - **GOAL**: 验证 bug 存在并理解根本原因
  - **测试内容**:
    - 修改 Settings.Global 设置后立即读取 hook 缓存值
    - 验证 `MaterialOriginOsHook.flags()` 1 秒缓存机制是否导致延迟
    - 验证 `StatusBarIconScaleHook` 每次调用都执行 9 次 `Settings.Global.getInt()` 查询
    - 验证 `LauncherIconPack.applyEffects()` 每次调用都读取 4 个设置值
  - **EXPECTED OUTCOME**: 测试 FAIL（确认 bug 存在）
  - **记录发现的反例**: 例如 "修改设置后 500ms 内 hook 仍返回旧值"
  - _Requirements: 1.1, 1.2, 6.1, 6.2, 6.5_

- [x] 2. 编写保留性属性测试（修复前在原代码上执行）
  - **Property 2: Preservation** - 现有功能行为基线
  - **IMPORTANT**: 遵循观察优先方法论
  - **测试内容**:
    - 在未修复代码上观察玻璃效果（Liquid Glass/Kyant Glass）渲染行为
    - 在未修复代码上观察 SafeMode (`persist.originceiler.safe_mode=1`) 下 hook 跳过行为
    - 在未修复代码上观察默认设置值(100%缩放、功能关闭)时的系统行为
    - 在未修复代码上观察圆形搜索、Pixel 主屏布局等功能的正常行为
  - **EXPECTED OUTCOME**: 测试 PASS（确认基线行为）
  - 记录观察到的行为作为保留性基准
  - _Requirements: 3.1, 3.2, 3.3, 3.4, 3.5, 3.6, 3.7, 3.8, 3.9, 3.10_

## 阶段 2: 核心组件实现

- [x] 3. 新建 SettingsCache 统一缓存管理器

  - [x] 3.1 创建 SettingsCache.kt 文件骨架
    - 路径: `app/src/main/java/dev/unvoid/originceiler/SettingsCache.kt`
    - 创建 `object SettingsCache` 单例
    - 添加必要的 import 语句
    - _Requirements: 2.1, 2.2, 2.18, 2.19_

  - [x] 3.2 实现 CacheEntry 数据结构
    - 定义 `data class CacheEntry(intValue: Int, stringValue: String?, timestamp: Long)`
    - 添加 `ConcurrentHashMap<String, CacheEntry>` 缓存存储
    - _Requirements: 2.18_

  - [x] 3.3 实现 init() 初始化方法
    - 使用 `AtomicBoolean` 确保只初始化一次
    - 保存 `applicationContext` 引用
    - _Requirements: 2.18_

  - [x] 3.4 实现 getInt() 缓存读取方法
    - 优先从缓存读取
    - 缓存未命中时从 `Settings.Global` 读取并缓存
    - 使用 `runCatching` 处理异常
    - _Requirements: 2.18, 2.19_

  - [x] 3.5 实现 getString() 缓存读取方法
    - 与 getInt() 类似的逻辑
    - _Requirements: 2.18, 2.19_

  - [x] 3.6 实现 ContentObserver 机制
    - 创建 `ensureObserver(context, key)` 方法
    - 为每个被访问的 key 注册 ContentObserver
    - 设置变化时调用 `cache.remove(key)` 失效缓存
    - _Requirements: 2.1, 2.2, 2.3_

  - [x] 3.7 实现 addListener() 变化监听器
    - 维护 `listeners: ConcurrentHashMap<String, MutableList<() -> Unit>>`
    - ContentObserver 触发时回调所有监听器
    - _Requirements: 2.2_

  - [x] 3.8 实现 invalidate() 和 clear() 方法
    - `invalidate(key)` 移除指定缓存
    - `clear()` 清空所有缓存
    - _Requirements: 2.18_

  - [x] 3.9 编写 SettingsCache 单元测试
    - 测试缓存命中逻辑
    - 测试缓存失效逻辑
    - 测试 ContentObserver 回调
    - 测试线程安全性
    - _需要在设备上手动验证: 是_
    - _Requirements: 2.18, 2.19_

## 阶段 3: MaterialOriginOsHook 优化

- [x] 4. 优化 MaterialOriginOsHook 的 flags() 缓存机制

  - [x] 4.1 添加 SettingsCache 依赖
    - 在 `MaterialOriginOsHook.kt` 中导入 SettingsCache
    - 添加 `flagsObserverInstalled = AtomicBoolean(false)` 字段
    - 修改 `cachedFlags` 初始值为 -1 表示未初始化
    - _Bug_Condition: 热路径每次调用都查询 Settings.Global_
    - _Requirements: 2.18, 6.1_

  - [x] 4.2 重构 flags() 方法使用 SettingsCache
    - 首次调用时初始化 SettingsCache 并注册监听
    - 使用 `SettingsCache.addListener()` 监听 3 个设置变化
    - 缓存有效时直接返回 cachedFlags
    - 缓存失效时从 SettingsCache 读取
    - _Expected_Behavior: 热路径不再执行跨进程查询_
    - _Preservation: 玻璃效果和其他功能不受影响_
    - _Requirements: 2.18, 6.1, 3.4_

  - [x] 4.3 添加资源 hook 隔离机制
    - 新增 `targetDpIsolated(resources, id)` 方法
    - 定义 `notificationResources`、`statusBarResources` 资源集合
    - 分离音量面板资源、状态栏资源、通知资源的处理逻辑
    - _Bug_Condition: volumeEnabled() 时修改非音量面板资源_
    - _Expected_Behavior: 功能资源修改相互隔离_
    - _Requirements: 2.11, 2.12, 2.13_

  - [x] 4.4 修改 hookDimension() 使用隔离机制
    - 在 `afterHookedMethod` 中调用 `targetDpIsolated()`
    - 保留原有 `targetDp()` 作为 fallback
    - _Preservation: 现有资源 hook 功能正常工作_
    - _Requirements: 2.11, 2.12_

  - [x] 4.5 验证 Bug 条件探索测试现在通过
    - **Property 1: Expected Behavior** - 设置同步延迟已修复
    - **IMPORTANT**: 重新运行任务 1 中的相同测试
    - **EXPECTED OUTCOME**: 测试 PASS（确认 bug 已修复）
    - _Requirements: 2.18, 6.1_

  - [x] 4.6 验证保留性测试仍然通过
    - **Property 2: Preservation** - 现有功能不受影响
    - **IMPORTANT**: 重新运行任务 2 中的相同测试
    - **EXPECTED OUTCOME**: 测试 PASS（确认无回归）
    - _需要在设备上手动验证: 是（玻璃效果渲染）_
    - _Requirements: 3.4, 3.7_

## 阶段 4: StatusBarIconScaleHook 修复

- [x] 5. 优化 StatusBarIconScaleHook 批量缓存

  - [x] 5.1 定义 ScaleSettings 数据结构
    - 创建 `data class ScaleSettings` 包含所有 9 个设置值
    - 添加 `cachedSettings` 和 `settingsValid` 字段
    - _Requirements: 2.19, 6.2_

  - [x] 5.2 重构 ensureObserver() 统一监听
    - 注册所有 9 个设置的 ContentObserver
    - 设置变化时设置 `settingsValid = false`
    - 触发 `refreshSettings()` 和 `applyAllTracked()`
    - _Requirements: 2.19_

  - [x] 5.3 实现 refreshSettings() 批量读取
    - 一次性读取所有 9 个设置值
    - 应用 `coerceIn()` 范围限制
    - 设置 `settingsValid = true`
    - _Expected_Behavior: 设置读取从 9 次减少到按需 1 次_
    - _Requirements: 2.19, 6.2_

  - [x] 5.4 重构所有 get*Scale/X() 方法使用缓存
    - `getBatteryScale()`, `getBatteryX()`, `getBatteryTextScale()`, `getBatteryTextWeight()`
    - `getWifiScale()`, `getWifiX()`, `getClockScale()`, `getClockX()`, `getSystemIconsScale()`
    - 检查 `settingsValid` 后从 `cachedSettings` 读取
    - _Requirements: 2.19_

- [x] 6. 修复 fixIconSpacing() 算法

  - [x] 6.1 定义 IconInfo 数据结构
    - 创建 `data class IconInfo(view, originalLeft, originalWidth, scale)`
    - 用于存储图标布局信息
    - _Requirements: 2.14, 2.16_

  - [x] 6.2 重写 fixIconSpacing() 核心算法
    - 收集所有可见图标及其布局信息
    - 计算每个图标缩放后的视觉宽度
    - 使用累积偏移量补偿缩放导致的间距变化
    - 公式: `compensationForPrev = prevWidthDelta / 2f`
    - 公式: `compensationForCurr = currWidthDelta / 2f`
    - _Bug_Condition: scale != 1.0 时 icon[i].visualRight > icon[i+1].visualLeft_
    - _Expected_Behavior: 图标视觉等距且不重叠_
    - _Requirements: 2.14, 2.15, 2.16_

  - [x] 6.3 处理 scale > 1.0 的情况
    - 当前代码仅处理 `scale < 1f`
    - 添加对放大场景的正确补偿
    - 确保图标不溢出到相邻区域
    - _Requirements: 2.14, 2.15_

  - [x] 6.4 同步 ViewState 的 translationX
    - 调用 `getViewState(container, view)` 获取状态
    - 使用 `setFloatField(state, "translationX", value)` 更新
    - _Requirements: 2.14, 2.17_

  - [x] 6.5 编写 fixIconSpacing() 单元测试
    - 测试 scale = 0.9 时的间距计算
    - 测试 scale = 1.1 时的间距计算
    - 测试混合缩放（WiFi 0.8, 其他 1.0）
    - 测试边界情况（单个图标、空容器）
    - _需要在设备上手动验证: 是（视觉验证）_
    - _Requirements: 2.14, 2.15, 2.16_

## 阶段 5: LauncherIconSettingsHook 增强

- [x] 7. 增强 LauncherIconSettingsHook 图标缓存清理

  - [x] 7.1 增强 restartLauncher() 缓存清理
    - 清理 `/data/bbkcore/theme/icons` 目录
    - 清理 `context.cacheDir/icon_cache` 目录
    - 清理 `context.cacheDir/app_icons` 目录
    - 调用 `contentResolver.notifyChange()` 通知 Launcher DB
    - _Bug_Condition: 桌面重启后图标缓存未清理_
    - _Expected_Behavior: 重启后显示新图标风格_
    - _Requirements: 2.7, 2.8_

  - [x] 7.2 增强 SharedPreferences 写入
    - 添加 `icon_cache_clear_time` 时间戳强制变化
    - 使用 `commit()` 替代 `apply()` 确保同步写入
    - _Requirements: 2.4, 2.8_

  - [x] 7.3 实现更可靠的重启机制
    - 使用时间戳作为 `PendingIntent` requestCode 确保唯一性
    - 添加 AlarmManager 失败时的 Handler fallback
    - 记录重启失败日志
    - _Requirements: 2.3, 2.9_

  - [x] 7.4 验证桌面图标风格切换功能
    - 切换到 AOSP 主题图标并验证显示
    - 切换到 ColorOS 图标风格并验证显示
    - 切换回系统图标并验证显示
    - _需要在设备上手动验证: 是_
    - _Requirements: 2.7, 2.8, 2.9, 3.8_

## 阶段 6: LauncherIconPack 缓存优化

- [x] 8. 优化 LauncherIconPack 效果设置缓存

  - [x] 8.1 定义 EffectSettings 数据结构
    - 创建 `data class EffectSettings(scale, mono, invert, tint)`
    - 添加 `cachedEffects`、`effectsCacheValid`、`effectsObserverInstalled` 字段
    - _Requirements: 2.22, 6.5_

  - [x] 8.2 实现 installEffectsObserver()
    - 为 4 个效果设置注册 ContentObserver
    - 设置变化时设置 `effectsCacheValid = false`
    - _Requirements: 2.22_

  - [x] 8.3 实现 refreshEffectsCache()
    - 一次性读取 scale、monochrome、invert、tint 设置
    - 应用 `coerceIn()` 范围限制
    - 设置 `effectsCacheValid = true`
    - _Expected_Behavior: bitmap() 调用不再重复查询设置_
    - _Requirements: 2.22, 6.5_

  - [x] 8.4 重构 applyEffects() 使用缓存
    - 确保 observer 已安装
    - 检查并刷新缓存
    - 使用 `cachedEffects` 解构获取设置值
    - _Preservation: 图标效果功能正常工作_
    - _Requirements: 2.22, 6.5, 3.5_

## 阶段 7: 集成测试与验证

- [x] 9. 完整功能集成测试

  - [x] 9.1 设置同步流程测试
    - 修改设置 → ContentObserver 触发 → hook 读取新值
    - 验证延迟 < 100ms
    - _需要在设备上手动验证: 是_
    - _Requirements: 2.1, 2.2, 2.3_

  - [x] 9.2 状态栏图标缩放测试
    - 设置缩放值 50%、100%、150%
    - 验证图标不重叠
    - 验证图标间距视觉等距
    - _需要在设备上手动验证: 是_
    - _Requirements: 2.14, 2.15, 2.16, 2.17_

  - [x] 9.3 Material You 音量面板隔离测试
    - 仅开启音量面板功能
    - 验证状态栏资源未被修改
    - 验证通知资源未被修改
    - _需要在设备上手动验证: 是_
    - _Requirements: 2.10, 2.11, 2.12, 2.13_

  - [x] 9.4 桌面图标风格切换测试
    - 执行完整切换流程
    - 验证图标缓存清理
    - 验证桌面重启成功
    - 验证新图标风格显示
    - _需要在设备上手动验证: 是_
    - _Requirements: 2.7, 2.8, 2.9_

  - [x] 9.5 性能测试（发热验证）
    - 监控 SystemUI 进程 CPU 占用
    - 监控 Settings.Global 查询次数
    - 验证热路径使用缓存而非重复查询
    - 目标: CPU 开销降低 80%+
    - _需要在设备上手动验证: 是_
    - _Requirements: 2.18, 2.19, 2.20, 2.21, 2.22_

- [x] 10. 保留性回归测试

  - [x] 10.1 玻璃效果验证
    - 验证 Liquid Glass 效果正常渲染
    - 验证 Kyant Glass 效果正常渲染
    - _需要在设备上手动验证: 是_
    - _Requirements: 3.4_

  - [x] 10.2 SafeMode 验证
    - 设置 `persist.originceiler.safe_mode=1`
    - 验证所有 hook 被跳过
    - 验证系统完全正常运行
    - _需要在设备上手动验证: 是_
    - _Requirements: 3.3_

  - [x] 10.3 默认行为验证
    - 所有设置恢复默认值
    - 验证系统行为无任何变化
    - 验证无额外发热或卡顿
    - _需要在设备上手动验证: 是_
    - _Requirements: 3.1, 3.2, 3.6_

  - [x] 10.4 其他功能验证
    - 验证圆形搜索功能正常
    - 验证 Pixel 主屏布局功能正常
    - 验证 iOS 通知中心功能正常
    - 验证 OriginOS 6 原生功能不受影响
    - _需要在设备上手动验证: 是_
    - _Requirements: 3.5, 3.9, 3.10_

- [x] 11. Checkpoint - 确保所有测试通过
  - 确认所有单元测试通过
  - 确认所有集成测试通过
  - 确认所有保留性测试通过
  - 如有问题，询问用户并解决
