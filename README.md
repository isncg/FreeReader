# FreeReader

本地电子书阅读器（Android）。只读本机文件，无账号、无网络也能完整阅读；核心目标是舒适的排版阅读体验。

## 功能

- **可重排正文**（纯 Java 解析 + 系统 `StaticLayout` 排版）：TXT（自动识别编码/章节/目录）、无 DRM 的可重排 EPUB 2/3（支持部分 CSS）。Markdown 文件按纯文本导入和阅读。
- **固定版式**：PDF（系统 `PdfRenderer`，适页/适宽/捏合缩放/裁白边/横屏连续滚动/内部与外部链接跳转）。暂不支持单独导入 HTML、FB2、CBZ。
- **排版设置**：字体（内置思源宋体子集 / 系统字体）、字号、行距、段距、缩进、页边距、对齐、主题、章节标题分页方式，改设置即时重排并停在原处
- **书架**：导入（内置文件浏览器，支持 ZIP/GZ 自动解压）、分组、重命名、导出到「下载」、分享给其它 App（微信等）
- **AI 找书**（可选前端，独立于阅读链路）：用户自配 OpenAI 兼容 API + 内嵌 WebView 浏览器 Agent，聊天式找书、下载校验、确认入库；在线阅读时可自动分段摘抄/抄录导出 Markdown
- **语音朗读**（离线）：内置 sherpa-onnx 运行时，音色为可下载的纯数据模型（VITS/Matcha 中文模型，含多说话人），支持锁屏/后台续读、句级高亮、自动翻页、通知与媒体按键
- **本地存储**：书架分组和阅读/朗读进度保存在 SQLite；摘抄使用本地 JSON 和分段文本，可导出 Markdown。当前高亮用于跟随朗读，尚未提供手动高亮和书签。无自有账号、无云同步。

## 构建

环境：JDK 17、Android SDK（compileSdk 34 / buildTools 36.1.0）、Gradle（非 wrapper）。

```bash
gradle :app:assembleDebug --offline
# 或：./build.sh [patch|minor|major|none]   # 升版本号 → 编译 → 复制 APK 到 Download
```

- 版本号唯一数据源是 `version.properties`，由 `scripts/bump-version.py` 修改；`versionCode` 独立递增。
- 仓库不包含 `local.properties`、`build/`、`.gradle/`、APK 与签名文件。
- `gradle.properties` 里的 `android.aapt2FromMavenOverride` 是 Termux/aarch64 本机覆盖项；在普通开发机上请删除该行（或使用本机对应的 aapt2）。
- 依赖仅一份本地 jar（`app/libs/sherpa-onnx-classes.jar`，sherpa-onnx 的 Java/Kotlin 接口类）与两份官方预编译 `.so`（`app/src/main/jniLibs/arm64-v8a/`，未压缩存储）；无 AndroidX、无其它在线依赖。

## 测试

```bash
tools/run-tests.sh            # 纯 Java 断言（不需要 Android SDK）
gradle :app:compileDebugJavaWithJavac
```

真机排版样张：App 设置页「生成样张」→ `Download/FreeReader/sample-<时间>/`（每页 PNG + meta.json），再执行
`python3 tools/check-samples.py`（断言禁则标点、孤寡行、行宽/行高、PNG 像素级版心外墨迹为 0、页尾无漏画行）。

## 目录

```
app/src/main/java/com/freereader/android/
  core/      纯 Java（不 import android.*）：IR、格式解析、分页、文本、AI 客户端、摘抄、找书、TTS 状态机、PDF 模型
  engine/    Android 适配：TextEngine/StaticLayout、字体、图片、PDF 渲染、TTS 引擎与服务
  render/    ReaderView / PagePainter（自绘阅读页与翻页）
  ui/        书架、阅读、设置、文件选择、音色管理
  finder/    找书（全工程唯一允许发网络请求的包）：AI HTTP、WebView 浏览器、下载器、找书页
  store/     SQLite 书架、书籍文件、导入/导出、ContentProvider
  diag/      诊断日志、样张导出
tools/       测试、样张检查、字体子集与图标生成脚本
AGENTS.md    设计与实现记录（开发日志）
```

## 许可

本项目以 [Apache License 2.0](LICENSE) 发布，第三方组件声明见 [NOTICE](NOTICE) 与 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

- 随包分发的第三方：Noto Serif SC 子集（OFL-1.1）、sherpa-onnx 2.0.4（Apache-2.0）、ONNX Runtime（MIT）、Kotlin stdlib（Apache-2.0）。许可全文在 `app/src/main/assets/licenses/`，App 内「设置 → 关于 → 开源许可」可查看。
- **运行期下载的 TTS 音色模型不随 App 分发**，由用户在音色管理页自行下载；各模型仓库的许可情况见音色列表与 `THIRD_PARTY_NOTICES.md`（社区上传的 `vits-zh-hf-*` 模型仓库未声明许可）。

## 免责声明

FreeReader 只是本地阅读与找书工具，不提供、不内置任何书籍内容；导入或下载的书籍版权归原权利人所有，请遵守当地法律与各站点的使用条款。「找书」功能不绕过登录/验证码/付费，AI 生成结果与第三方页面内容需自行判断。
