# omofun module

LSPosed 模块：压制 omofun (`com.omofuns.com`) 的赞助弹窗
（"看一段广告，支持我们继续更新" 底部弹窗 / `SponsorRequestSheet`）。

模块在 omofun 启动早期（Dart 读取本地存储之前）改写 GetStorage 中的弹窗触发
状态，使 24 小时免弹窗窗口永续、观看计数差值归零，弹窗不再出现。
技术细节见 [docs/REVERSE_NOTES.md](docs/REVERSE_NOTES.md)。

## 安装

1. 设备需要 root + Zygisk + LSPosed（在 LSPosed v2.1.1 / Android 15 上验证）
2. 安装 APK（GitHub Actions 构建产物或自行构建）
3. LSPosed 管理器 → 模块 → **omofun module** → 启用，作用域勾选 `com.omofuns.com`
4. 强停 omofun 后重新打开

验证：`adb logcat | grep OmofunAdFree` 应看到 `pressed sponsor keys in ...`

## 开发

环境由 mise 固定（`.mise.toml`：java 21 / android-sdk 23 / gradle 9）：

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

项目结构：

```
app/src/main/java/com/omo/adfree/MainHook.java   # 核心: 存储压制逻辑
docs/REVERSE_NOTES.md                            # 逆向分析笔记
tools/frida/                                     # Frida 验证脚本
```

## 待办

- [ ] 更新提示: "关于"页版本号显示为 9.9.9 (伪装副作用), 可考虑只 mock CheckAppVersion 上报值
- [ ] 弹窗阈值 THRESHOLD 的具体数值确认（可能来自服务端配置）
- [ ] `download.free_credits`（免费下载次数）是否可扩展利用
- [ ] 第三方广告 SDK（穿山甲/快手/sigmob/windmill）激励视频链路分析
- [ ] omofun 版本更新后键名/逻辑变更跟踪（先跑 `tools/frida/observe_storage.js`）

## 许可

仅供学习研究，请勿用于商业用途。对目标应用的使用请遵守其服务条款。
