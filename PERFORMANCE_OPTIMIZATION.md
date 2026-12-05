# OriginCeiler v1.4.7-zh 性能优化改动说明

## 版本信息
- 版本号: 1.4.7-zh
- versionCode: 347

## 开关清单

| 开关名 | 设置键 | 默认 | 控制范围 |
|--------|--------|------|----------|
| sw_p02 | originceiler_perf_sw_p02 | 1 | 光照重绘扇出 |
| sw_p03 | originceiler_perf_sw_p03 | 1 | 光照回调解绑 |
| sw_p04 | originceiler_perf_sw_p04 | 1 | 桌面组效果 |
| sw_p05 | originceiler_perf_sw_p05 | 1 | 安全模式兜底 |
| sw_p12 | originceiler_perf_sw_p12 | 1 | saveLayerAlpha优化 |
| sw_p13 | originceiler_perf_sw_p13 | 1 | popIn模糊量化 |
| sw_p14 | originceiler_perf_sw_p14 | 1 | 温度自动降级 |
| sw_p21 | originceiler_perf_sw_p21 | 1 | 背景半尺寸捕获 |

## 关闭开关命令
adb shell settings put global originceiler_perf_sw_pXX 0