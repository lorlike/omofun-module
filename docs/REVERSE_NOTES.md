# Omofun 逆向分析笔记

> 目标: `com.omofuns.com` (omofun) v1.1.77 (versionCode 34)
> 分析日期: 2026-12-09 (更新: 2026-12-16)
> 用途: 为 LSPosed 模块 (本仓库) 提供持续开发的知识基础

## 1. 应用架构

| 项 | 值 |
|---|---|
| 包名 | `com.omofuns.com` |
| Application | `com.future.anime.MyApplication` (smali_classes4) |
| 框架 | **Flutter** (Dart AOT, `libapp.so` ~13.9MB + `libflutter.so`) |
| Dart 包名 | `package:dm233/...` (如 `dm233/features/sponsorship/...`) |
| 本地存储 | **GetStorage** (`get_storage` pub 包), UTF-8 JSON 文件 |
| 存储路径 | `/data/user/0/com.omofuns.com/app_flutter/GetStorage.gs` (+ `.bak`) |
| 广告 SDK | 穿山甲(bykv/bytedance)、快手(kwad)、sigmob、windmill、广点通(gdt)、meishu、octopus |
| 网络 | gRPC (libgrpc-proxy-lib.so, 本地回环 TCP 转发 + TLS 到远端) |
| 版本号来源 | package_info_plus (`dev.fluttercommunity.plus/package_info` channel), 5.x 走 `getApplicationInfo` |

### 关键 Java 类 (smali_classes4/com/future/anime/)

- `MainActivity` — 完整性信号采集 (`collectIntegritySignals`, `rootIndicatorHits`,
  `collectSignatureDigests`)。**只是遥测上报，本地不阻断**。
- `MyApplication` — `nativeInitializeGrpcProxyEvidence()` (libgrpc-proxy-lib.so)

### 完整性检测指标 (MainActivity, 仅供参考)

检查 `/data/adb/magisk`、`/data/adb/ksu`、`/system/bin/su`、
`/data/local/tmp/frida-server`、`/data/local/tmp/re.frida.server` 等，
结果作为 map 传给 Dart 层上报。未发现本地阻断逻辑。

## 2. 赞助弹窗 (SponsorRequestSheet) 机制

弹窗 UI: 底部弹窗, 文案 "看一段广告，支持我们继续更新 / 完成后可获得3次免费下载，
并在24小时内不再弹出。你也可以选择直接赞助，完全自愿。"
按钮: 观看广告 / 直接赞助 / 暂时跳过 (`sponsor_skip_button`)

相关 Dart 代码 (libapp.so 字符串证据):

- `package:dm233/features/sponsorship/presentation/widgets/sponsor_request_sheet.dart`
- `package:dm233/core/services/episode_counter_service.dart`
- `package:dm233/common/ads/reward_ad_manager.dart`
- `package:dm233/features/downloads/application/download_reward_ad_service.dart`
- 方法: `_recordLocalViewAndMaybeShowSponsor`, `recordLocalViewAndClaimPrompt`,
  `get:shouldShowPrompt`, `_maybePrompt`, `recordPromptPresented`,
  `sponsorCountdownSecondsForPresentation`
- 日志: `VodDetailController: sponsor prompt suppressed because membership state is unresolved`

## 3. 触发状态存储 (GetStorage.gs)

JSON 文件, 键以用户 ID 为后缀 (如 `.13579`):

| 键 | 语义 | 示例值 |
|---|---|---|
| `episode_counter_watched_count.<uid>` | 累计观看集数 | 635 |
| `episode_counter_last_prompt.<uid>` | **上次弹窗时的观看数快照** (非时间戳!) | 635 |
| `episode_counter_last_support_at.<uid>` | 上次看广告/赞助的时间戳 (ms) | 1775000000000 |
| `episode_counter_prompt_presentation_count.<uid>` | 弹窗展示次数 | 6 |
| `download.free_credits` | 免费下载次数余额 | 46 |
| `download.last_reward_at` | 上次看广告领次数时间戳 (ms) | 同上量级 |

### 触发逻辑 (推断, 已实测验证)

```
shouldShowPrompt ≈
    (watched_count - last_prompt >= THRESHOLD)      # 观看数差值达到阈值
 && (now - last_support_at > 24h)                    # 不在 24h 免弹窗窗口内
 && membership_state_resolved                        # 会员状态已解析 (会员不弹)
```

实测时间线: 看广告得 3 次下载 + 24h 免弹, 弹窗出现于 24h 窗口过期后 6 分钟 ✓

> 注意: `last_prompt` 存的是观看数快照, 不是时间戳。
> 模块压制策略因此是把 `last_prompt` 对齐到 `watched_count`。

## 4. GetStorage 行为 (Frida 实测)

1. 进程启动时 **一次性整体读取** `GetStorage.gs` (open RDWR → read 全量 → Dart 内存持有 map)
2. 之后每次 `write()` = 全量 JSON 序列化写回 (先写 `.gs` 再写 `.bak`)
3. Dart 写回的是**内存中的 map**, 因此压制必须发生在 **首次读取之前**
4. 文件内容为 UTF-8 JSON (含 CJK), 尾部空白容忍

## 5. 模块压制策略 (已验证生效)

Hook 点: `android.app.ContextImpl#getFilesDir`
(app 启动极早期, Application attach 阶段, 远早于 Flutter 引擎初始化)

改写规则 (见 `app/src/main/java/com/omo/adfree/MainHook.java`):

```
# suppress_sponsor_popup 开关 ON 时:
episode_counter_last_support_at.*  -> now            (永续 24h 免弹窗窗口)
episode_counter_last_prompt.*      -> watched_count  (差值归零)
episode_counter_prompt_presentation_count.* -> 9999  (保险)

# unlimited_download 开关 ON 时:
download.free_credits              -> 99999          (下载次数回满)
```

验证结果:
- LSPosed 日志: `pressed sponsor keys in /data/user/0/.../GetStorage.gs` ✓
- 存储值被改写且 app 正常运行 ✓
- app 后续写回不会复活旧值 (Dart 内存 map 即压制后的值) ✓

## 6. 自动更新提示弹窗机制 (已压制)

弹窗文案: "发现新版本 v<latest> 已发布，建议立即更新。" 按钮: 稍后再说 / 立即更新

### 链路

```
启动 (home_binding.dart 初始化)
  → gRPC /app.bootstrap.v1.AppBootstrapService/CheckAppVersion
    (CheckAppVersionRequest.field6 = build_number, 即客户端 versionCode)
  → CheckAppVersionResponse (含 min_version_code / max_version_code 等字段)
  → app_update_prompter.dart / AppUpdateService 判断
  → 弹窗 (ModalBottomSheetRoute)
```

相关 Dart 文件:
- `package:dm233/features/profile/domain/repositories/app_update_repository.dart`
- `package:dm233/features/profile/data/datasources/app_update_remote_data_source.dart`
- `package:dm233/features/profile/presentation/utils/app_update_prompter.dart`
- `package:dm233/core/services/app_update_service.dart` / `app_update_observer.dart`
- `AppUpdateInfo` / `AppUpdateType` / `latestVersion`

### 版本号来源 (关键)

Dart 通过 package_info_plus (`dev.fluttercommunity.plus/package_info` channel)
获取客户端版本。**5.x 版本的 package_info_plus 走 `PackageManager.getApplicationInfo`
(返回 ApplicationInfo), 而不是 getPackageInfo** —— 最初的模块只 hook 了
getPackageInfo 所以伪装无效; 同时 hook getApplicationInfo (int/Flags 两个重载)
后生效。

### 压制方式 (block_update_popup 开关)

hook 以下方法的返回值, 将 versionCode/longVersionCode 改写为 99999999、
versionName 改写为 "9.9.9":
- `ApplicationPackageManager.getPackageInfo(String, int)`
- `ApplicationPackageManager.getPackageInfo(String, PackageInfoFlags)`
- `ApplicationPackageManager.getApplicationInfo(String, int)`
- `ApplicationPackageManager.getApplicationInfo(String, ApplicationInfoFlags)`
- `ApplicationPackageManager.getPackageInfoAsUser(String, int, int)`

效果: Dart 上报的 build_number = 99999999 → 本地/服务端对比后 "版本不落后"
→ 不弹更新提示。

> 调参记录: 最初用 0x3FFFFFFF (1073741823) 伪装, app 会在更新流程抛异常
> (因异常中断而"不弹", 但伴随 SIGSEGV 风险); 改为温和的 99999999/9.9.9 后
> 无异常且不弹, 伪装被正常处理。

副作用提示: "我的"页面/关于页显示的版本号会变成 9.9.9 (99999999), 这是预期行为。

注意: gRPC 走 TLS (Dart 层终结, 自签证书 pinning, assets/flutter_assets/assets/cert/),
网络层无法拦截; 伪装客户端版本号是唯一 LSPosed 可行点。

## 6.1 下载次数无限 (unlimited_download 开关)

机制: 启动时 (Dart 读取前) 把 GetStorage 的 `download.free_credits` 回满到
**99999**。之后扣减都在这个大数上进行, "次数不足弹广告"永不触发。

相关 Dart 代码:
- `package:dm233/features/downloads/application/download_credit_service.dart`
- `DownloadCreditService` / `get:availableCredits` / `consumeCredits` /
  `_consumeDownloadCredits` / `addCredits` / `_ensureDownloadCredits` /
  `_remainingCreditsLabel`

> 调参记录 (番剧详情页闪退排查):
> - 999999 → **番剧详情页必闪退** (静默 SIGSEGV, 无 tombstone/logcat 痕迹;
>   推测本地次数与服务端记录做一致性校验, 值过大失败)
> - 500 / 999 / 99999 → 均正常
> - 定版 99999: 实际用不完, 且离崩溃值有 10 倍安全距离

> 已知 bug 修复: pressStorageKeys 曾无视 suppress 开关始终压制 episode 键;
> 已修复, episode 键仅在 suppress_sponsor_popup=true 时处理。

## 7. 开发环境备忘

- 构建: mise 固定 java 21 / android-sdk 23 / gradle 9 (见 .mise.toml),
  AGP 8.7.3, compileSdk 35, JDK 21 必需 (27 会 JdkImageTransform 失败)
- 设备: OnePlus PKG110, Android 15, KernelSU + Zygisk + LSPosed v2.1.1 (7790)
- frida-server 需 su 启动; Frida 17.24.3: `Memory.readUtf8String` 已移除,
  用 `pointer.readUtf8String()`
- LSPosed 配置库 `/data/adb/lspd/config/modules_config.db` 直接改写会被
  lspd daemon 内存态覆盖, 启用模块请走管理器 UI
- LSPosed 模块更新 APK 后, 模块 meta-data 缓存不刷新 (apk_path 仍旧),
  需重启手机 / 重新启用模块才会识别新增 meta-data (如 xposedsharedprefs)
- APK 签名: debug.keystore (android/androiddebugkey), zipalign + apksigner
- 图标渲染: SVG→PNG 用 Edge headless screenshot (cairosvg 在 Windows 缺 cairo DLL),
  注意 SVG 需显式 width/height 否则小尺寸渲染错位; 包一层 HTML 控制铺满

## 8. Frida 工具脚本 (tools/frida/)

- `tools/frida/observe_storage.js` — 观察 GetStorage.gs 的 open/read/write
- `tools/frida/suppress_test.js` — 写入时改写 JSON 的原型 (模块逻辑的前身)
- 用法: `frida -U -f com.omofuns.com -l tools/frida/observe_storage.js`
- 其他验证脚本 (grpc 嗅探/package_info 追踪等) 在 E:/Desktop/project/anime/frida/

## 9. 待办 / 后续方向

技术待办:

- [ ] 弹窗阈值 THRESHOLD 的具体数值未确认 (可能来自服务端配置)
- [ ] 第三方广告 SDK (穿山甲/快手/sigmob/windmill) 的激励视频加载链路
- [ ] gRPC 本地代理 (libgrpc-proxy-lib.so) 与广告请求的关系
- [ ] omofun app 更新后键名/逻辑变更的跟踪方案
- [ ] 更新提示: "关于"页版本号显示为 9.9.9 (伪装副作用), 可考虑只 mock
      CheckAppVersion 上报值而不改全局版本号
- [ ] free_credits 崩溃的确切原因 (服务端校验接口) 未定位, 仅靠经验值规避
