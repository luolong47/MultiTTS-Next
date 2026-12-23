# MultiTTS-Next

<p align="center">
  <strong>基于原版 MultiTTS (v1.8.3) 反编译分析与协议对照的现代开源 Android 重构版</strong><br/>
  Kotlin 2.1 · Jetpack Compose · Material 3 / Fintech 双主题 · minSdk 24 / targetSdk 35
</p>

<p align="center">
  <a href="https://github.com/CatechumenLee/MultiTTS-Next/releases/tag/v1.0.0">
    <img alt="Release" src="https://img.shields.io/github/v/release/CatechumenLee/MultiTTS-Next?label=Release" />
  </a>
  <img alt="Platform" src="https://img.shields.io/badge/Platform-Android%207.0%2B-3DDC84" />
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.1.0-7F52FF" />
</p>

---

## 项目简介

**MultiTTS-Next** 是对经典听书工具 **MultiTTS（v1.8.3 / `org.nobody.multitts`）** 进行协议解析与工程化重构的全新开源客户端。

项目采用**纯净语音包容器**设计：不内置、不重分布任何第三方商业闭源 `.so` 或内置语音包资产；所有外部语音包、云端 AI 引擎与替换规则均由用户自行导入或自带 API Key 配置，专注提供稳定、低功耗、高度可控的本地系统 TTS 与「阅读（Legado）」HTTP 转发听书体验。

---

## 支持的语音包与引擎驱动

### 1. 兼容外部语音包（`.zip` / `config.yaml` / `engines.yaml`）
支持按 `packId` 物理隔离导入兼容原版格式的外部语音包（支持重名覆盖保留调音与默认绑定，或编号顺延共存；支持引擎页排序、重命名与卸载）：

- **讯飞配音（`xfpeiyin`）**：在线合成，结合 Media3 Sonic 实现本地 PCM16 保音调精准变速（支持 `0.4x ~ 5.0x`，调音台 `0.5x ~ 3.0x`）与防削波增益
- **微软 Edge TTS（`EdgeV2Driver`）**：Edge 在线高自然度语音合成
- **微软翻译（`MsTranslatorDriver`）** & **火山翻译（`VolcTranslatorDriver`）**：在线翻译接口语音合成
- **思必驰（AISpeech）** & **自定义 HTTP 模板引擎（`HttpTemplateDriver`）**：支持包内自定义请求模板、多行 YAML 标量与嵌套登录配置

> 注：本 fork 已接入原版 **IssTTS（`isstts`）** 离线语音包，详见下方「离线语音包（fork 新增）」；其余第三方商业离线引擎（`bdetts` / Vocalizer / Acapela / CereProc 等）仍只支持导入与管理，未内置其 SDK。

### 离线语音包（fork 新增）

本 fork（`luolong47/MultiTTS-Next`）在原有在线引擎之外内置了 **IssTTS 离线引擎执行层**：

- 导入原版 `isstts` 离线语音包（`engines.yaml` 中 `code: isstts`、`type: inner`，声线 `type: 0`）后，引擎页状态由「需装插件」变为「已就绪」，可直接试听、选为旁白/对话声线，并用于系统 TTS 与 HTTP 转发。
- 自动识别 `isstts/xTTSRes`、`isstts/30/xTTSRes`、`isstts/40/xTTSRes`；声线 `param` 为 `62915` 时使用 30 变体，`62915,new` 时使用 40 变体。
- 离线合成输出 24 kHz 单声道 PCM16，语速（0.5x–2x）与音量走 Next 统一的本地 Sonic / 防削波管线；支持取消与超时保护。
- 缺少 `xTTSRes` 或没有 `.irf` 模型文件时显示「缺少资源」并给出原因；未内置的离线引擎仍显示「需装插件」，不影响导入与卸载。
- 仅支持 `arm64-v8a`（原生库随 APK 打包，APK 体积因此增加约 46 MB）。旧版本已导入的 `isstts` 包升级后会被自动重新识别，无需重新导入。

> ⚠️ 原生离线库来自原版 MultiTTS 的逆向提取，仅供个人学习、研究与自用；请勿将本 fork 用于商业分发。详见 [docs/07-离线引擎支持.md](docs/07-离线引擎支持.md)。

### 2. 云端 AI TTS 引擎中心（自带 API Key）
引擎页内置 **6 张开箱即用的 AI TTS 预设**，支持多 API Key 轮询与自动容错切换、按包/引擎粒度的健康冷却熔断（HTTP 429/5xx 自动冷却与一键恢复）、音色管理及草稿试听：

| 预设名称 | 协议 / 默认模型 | 特性支持 |
|---|---|---|
| **OpenAI Speech** | `OpenAI 兼容` / `gpt-4o-mini-tts` | 支持 `instructions` 语气/风格指令 |
| **智谱 GLM-TTS** | `OpenAI 兼容` / `glm-tts` | 预设多音色，开箱即用 |
| **阿里百炼（DashScope）** | `DashScope` / `qwen3-tts-flash` | 阿里云通义千问语音合成 |
| **Google Gemini TTS** | `Gemini` / `gemini-3.8-flash-tts` | 支持 `instructions` 提示词控制 |
| **Fish Audio** | `Fish Audio` / `s1` | 支持自定义 Reference ID / 默认音色 |
| **OpenAI 兼容（自定义）** | `OpenAI 兼容` | 支持自定义 Base URL、自动拉取 `/v1/models` 或音色列表、Key 可选 |

---

## 核心功能特性

- **旁白 / 对话分轨与角色配音工坊**
  - 无状态成对栈式引号分轨，支持跨采样率（如 16kHz / 24kHz）混搭自动归一化。
  - **TXT / EPUB 角色提取与 AI 分析**：原生流式读取 TXT 与 EPUB，可复用云端 OpenAI 兼容模型提取人物主名、别名与性别，配合男/女/未知**声音池**抽签或自动绑定声线。
  - **听书角色发现与双人对话记忆**：支持在朗读过程中识别「角色说：『对白』」短动词归因并动态发现新角色，支持角色独立调音与句尾停顿（`0–400 ms`）。
- **替换规则工坊**
  - 兼容原版 `replacement.zip` / `replaces.yaml` 与旧版 `dict.txt` 格式导入导出，内置预置模板库与组合试听。
  - 采用支持超时/步数熔断的正则引擎（Florian Ingerl），避免恶意/灾难性回溯正则卡死朗读。
  - **三段式可折叠导入预览**：按「已跳过/无法导入（默认折叠）→ 冲突项（默认展开不勾）→ 新增项（默认展开全勾）」隔离展示，支持独立全选/反选与同键互斥覆盖。
- **双通道听书接入**
  - **阅读（Legado）HTTP 转发**：本地 `127.0.0.1:8774` 服务，支持设置页一键「添至阅读」、3 路并发 + 10 路排队、客户端断连即时取消合成，以及开启/关闭「优先使用本地配置」控制外部倍率叠加。
  - **Android 系统 TTS 服务**：完整实现 `TextToSpeechService`，支持 WakeLock 智能续期释放与可选前台常驻通知保活。
- **现代交互与可视化调试**
  - 浅色 / 极夜深色双主题、统一 56dp 顶栏与对称列表骨架、全长列表右侧可拖拽快滑滚动条。
  - 内置进程级**实时运行日志抽屉**（支持展开全屏、长按复制、分享与导出文本）。

---

## 目录结构

```text
MultiTTS-Next/
├── core/model/             # 共享纯 Kotlin 数据模型（声线 / 角色 / 替换规则 / 引擎）
└── app/                    # Android 主应用（Compose UI / ViewModel / 引擎驱动 / 系统 TTS & HTTP 服务）
docs/                       # 架构、协议对照、语音包格式、UI 设计系统与开发手册
packs/                      # 语音包配置示例（不含商业二进制或个人凭据）
```

---

## 本地构建与验证

项目工程位于 `MultiTTS-Next/`（Gradle 多模块工程，JDK 17+ / Android SDK API 35）：

```powershell
# 运行全量 JVM 单元测试（283 项，含 UI 设计系统静态门禁）
./MultiTTS-Next/gradlew -p ./MultiTTS-Next :app:testDebugUnitTest :core:model:test

# 编译 Debug APK
./MultiTTS-Next/gradlew -p ./MultiTTS-Next :app:assembleDebug
```

- 如需在本地配置 Release 正式签名，可在仓库外（如 `~/.android/multitts-next-signing.properties` 或 `MultiTTS-Next/local.properties`）提供签名属性；未配置时工程仍可正常编译 Debug 包。
- 详细开发规范、模块边界与 UI 设计系统说明请参见 [docs/06-Next开发手册.md](docs/06-Next开发手册.md) 与 [docs/ui-design-system.md](docs/ui-design-system.md)。

---

## 致谢与参考

- **原版 MultiTTS（`v1.8.3` / `org.nobody.multitts`）**：感谢原作者开创的多语音包容器、`config.yaml` / `engines.yaml` 规范、替换规则体系以及系统 TTS + 阅读 HTTP 转发双通道设计。
- **[Orientalsilk/multitts-md3](https://github.com/Orientalsilk/multitts-md3)**：特别感谢该项目提供的开源思路与参考！本项目在规划与实现过程中，重点参考了其 **Material 3 现代 UI 架构化重构方向**、**工坊（角色分配 / 声音池 / 替换规则）与云端 AI TTS 引擎中心的产品化模块划分**，以及面向 **OpenAI / 智谱 / 阿里百炼 / Gemini / Fish Audio 等 AI TTS 接入与阅读联动** 的交互设计思路。
- **开源生态组件**：感谢 [AndroidX Media3 (Sonic)](https://github.com/androidx/media)、[NanoHTTPD](https://github.com/NanoHttpd/nanohttpd)、[OkHttp](https://square.github.io/okhttp/)、[Room](https://developer.android.com/jetpack/androidx/releases/room) 与 [Florian Ingerl Regex](https://github.com/florianingerl/com.florianingerl.util.regex) 等优秀开源项目。

---

## 下载体验

前往 [Releases](https://github.com/CatechumenLee/MultiTTS-Next/releases) 下载最新正式签名安装包 **`MultiTTS-Next-v1.0.0-release.apk`**（`minSdk 24` / `targetSdk 35`）。

> 本项目仅作为开源技术学习与个人听书工具重构研究，请勿将任何第三方商业语音接口或凭据用于违规用途。
