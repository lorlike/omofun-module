# omofun module

LSPosed 模块：压制 omofun (`com.omofuns.com`) 的赞助弹窗
（"看一段广告，支持我们继续更新" 底部弹窗 / `SponsorRequestSheet`）。

## 原理

omofun 是 Flutter 应用，弹窗触发状态存在 GetStorage
(`/data/user/0/<pkg>/app_flutter/GetStorage.gs`，UTF-8 JSON)：

- `episode_counter_watched_count.<uid>` — 累计观看集数
- `episode_counter_last_prompt.<uid>` — 上次弹窗时的观看数快照
- `episode_counter_last_support_at.<uid>` — 上次看广告/赞助时间戳（24h 免弹窗窗口）
- `episode_counter_prompt_presentation_count.<uid>` — 展示计数

本模块 hook `android.app.ContextImpl#getFilesDir`（Dart 读取存储**之前**），
把上述键改写为压制值（24h 窗口永续 + 计数差值归零）。Dart 启动后读到的
即是压制后的状态，且后续写回不会复活旧值。

详细逆向分析见 [docs/REVERSE_NOTES.md](docs/REVERSE_NOTES.md)。

## 安装使用

1. 设备需要 root + Zygisk + LSPosed（本模块在 LSPosed v2.1.1 / Android 15 上验证）
2. 安装 APK（GitHub Actions 构建产物或自行构建）
3. LSPosed 管理器 → 模块 → **omofun module** → 启用，作用域勾选 `com.omofuns.com`
4. 强停 omofun 后重新打开

验证：`adb logcat | grep OmofunAdFree` 应看到 `pressed sponsor keys in ...`

## 构建

项目用 mise 固定开发环境（`.mise.toml`：java 21 / android-sdk 23 / gradle 9），
进入目录后 mise 自动激活：

```bash
mise install          # 首次进入时安装缺失工具
mise exec -- ./gradlew :app:assembleRelease
# 产物: app/build/outputs/apk/release/app-release-unsigned.apk
```

签名（debug key 示例）：

```bash
zipalign -f -p 4 app-release-unsigned.apk aligned.apk
apksigner sign --ks ~/.android/debug.keystore --ks-pass pass:android \
  --ks-key-alias androiddebugkey --out omofun-module.apk aligned.apk
```

## 项目结构

```
app/src/main/java/com/omo/adfree/
  MainHook.java     # 入口 (xposed_init), 存储压制逻辑
  App.kt            # 空 Application (打包占位)
docs/
  REVERSE_NOTES.md  # 逆向分析笔记 (存储键/触发逻辑/Frida 行为/后续方向)
tools/frida/
  observe_storage.js   # 观察 GetStorage.gs 读写
  suppress_test.js     # Frida 原型验证脚本 (模块逻辑前身)
```

## 后续开发

- 新版本适配：omofun 更新后先跑 `tools/frida/observe_storage.js` 确认键名/行为
- 功能扩展思路见 `docs/REVERSE_NOTES.md` 第 8 节（下载次数、广告 SDK 链路等）
- 注意 app 有完整性遥测（root/frida 指标上报），未发现本地阻断，但请留意

## 许可

仅供学习研究，请勿用于商业用途。对目标应用的使用请遵守其服务条款。
