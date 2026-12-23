# MultiTTS-Next（离线语音包增强 fork）

本仓库是 [CatechumenLee/MultiTTS-Next](https://github.com/CatechumenLee/MultiTTS-Next) 的 Android 源码 fork，仅包含 Android 工程源码（Kotlin 2.1 · Jetpack Compose · Material 3 / Fintech 主题 · minSdk 24 / targetSdk 35）。

## Fork 新增能力

- **声线管理**：声线列表支持单个删除（行内 ⋮ 菜单「删除声线」）与批量删除（抽屉标题栏「批量管理」→ 勾选 / 全选当前筛选列表，可按「男声」「女声」等筛选后一键全选删除）。删除仅移除声线记录，语音包文件保留，可在引擎页卸载或重新导入。
- **BDoTTS（`bdotts`，百度在线语音合成）**：内置直连协议（`wss://tts.baidu.com/ws/sdktts` + LVTV/WebSocket 帧），导入原版 BDoTTS 语音包后即可在线合成，返回 MP3 由统一管线解码为 PCM16。
- **BDeTTS（`bdetts`，百度离线语音合成）**：内置 `arm64-v8a` 百度离线原生引擎（`libbd_etts/ettm/ettf` 等），读取语音包内 `bdetts/<id>/` 下的 `text.dat`、`licence.dat` 与 `acoustic/<code>.voc.dat`，支持原版 `param`（如 `90013,com.baidu.BaiduMap,`、`6082724,com.baidu.searchbox.tts.plugin,`）。
- **导入并合成 IssTTS 离线语音包（`isstts`）**
  - 导入原版格式的 `isstts` 离线语音包（`engines.yaml` 中 `code: isstts`、`type: inner`，声线 `type: 0`）后，可直接试听、选为旁白/对话音色，并用于系统 TTS 与阅读（Legado）HTTP 转发。
  - 自动识别 `isstts/xTTSRes`、`isstts/30/xTTSRes`、`isstts/40/xTTSRes`；声线 `param: '62915'` 使用 30 变体，`param: '62915,new'` 使用 40 变体。
  - 引擎页状态实时反映：**已就绪 / 缺少资源 / 需装插件**；旧版本已导入的 `isstts` 包无需重新导入。
  - 离线合成输出 24 kHz 单声道 PCM16，语速（0.5x–2x）与音量走统一的本地 Sonic / 防削波处理管线。
  - 随包内置 `arm64-v8a` 原生库（IssTTS 与 BDeTTS 引擎库，约 +60 MB）与 JNI 桥；APK 整体仅支持 `arm64-v8a`。
  - 其他未内置的离线引擎（Vocalizer / Acapela / CereProc / 搜狗 等）仍可导入、查看与卸载，状态显示为「需装插件」。

> ⚠️ 原生离线库来自原版 MultiTTS（v1.8.3）逆向提取，仅供个人学习、研究与自用；请勿用于商业分发。

## 构建

要求 JDK 17+（推荐 21）与 Android SDK API 35：

```bash
# 单测（app 288 项 + core:model 2 项）
./gradlew :core:model:test :app:testDebugUnitTest

# Debug APK
./gradlew :app:assembleDebug

# Release APK（需配置签名，见下）
./gradlew :app:assembleRelease
```

### Release 签名

`app/build.gradle.kts` 会读取 `~/.android/multitts-next-signing.properties`：

```properties
storeFile=keystore.jks          # 相对 ~/.android/，或绝对路径
storePassword=******
keyAlias=multitts
keyPassword=******
```

未配置签名时仍可正常构建 Debug 包。

### GitHub Actions 自动发布

推送 `main` 或手动触发 `.github/workflows/build-release.yml` 后，流水线会：

1. 运行全量单元测试；
2. 从仓库 Secrets 还原签名密钥（base64 形式，与 `luolong47/Portal-apk` 流水线一致）：
   - `SIGN_KEYSTORE_BASE64`：PKCS12/JKS keystore 的 base64
   - `SIGN_KEYSTORE_PASSWORD`
   - `SIGN_KEY_PASSWORD`
   - `SIGN_ALIAS`
3. 构建并签名 Release APK；
4. 通过 `gh release create` 发布 Release 并上传 `MultiTTS-Next-v<version>-<sha8>-arm64-v8a.apk`。
