# FreeReader 第三方组件与许可清单

本项目自身以 **Apache License 2.0** 发布（见根目录 `LICENSE`，第三方声明见 `NOTICE`）。

## 1. 随 APK 分发的组件

| 组件 | 版本 | 许可 | 版权 | 上游 | 在仓库/APK 中的位置 | 许可全文 |
|---|---|---|---|---|---|---|
| Noto Serif SC 子集（思源宋体） | 7,890 字形 / 7,656 cmap 子集（3,223,284 B） | SIL Open Font License 1.1（无 Reserved Font Name） | Copyright 2012 Google Inc. | https://fonts.google.com/noto/specimen/Noto+Serif+SC | `app/src/main/assets/fonts/serif-sc-subset.ttf`；生成脚本/字符集 `tools/fonts/` | `app/src/main/assets/licenses/noto-serif-sc-OFL.txt` |
| sherpa-onnx JNI 原生库 | 2.0.4 | Apache-2.0 | k2-fsa / sherpa-onnx contributors | https://github.com/k2-fsa/sherpa-onnx | `app/src/main/jniLibs/arm64-v8a/libsherpa-onnx-jni.so` | `app/src/main/assets/licenses/sherpa-onnx-LICENSE.txt` |
| sherpa-onnx Java/Kotlin 接口类 | 2.0.4 | Apache-2.0 | 同上 | 同上（官方 AAR 内的 classes.jar） | `app/libs/sherpa-onnx-classes.jar` | 同上 |
| ONNX Runtime | 随 sherpa-onnx 2.0.4 预编译 AAR 提供 | MIT | Copyright (c) Microsoft Corporation | https://github.com/microsoft/onnxruntime | `app/src/main/jniLibs/arm64-v8a/libonnxruntime.so` | `app/src/main/assets/licenses/onnxruntime-LICENSE.txt` |
| Kotlin standard library | 2.2.10（AGP Kotlin 插件自带，打入 dex） | Apache-2.0 | JetBrains s.r.o. 及 Kotlin 贡献者 | https://github.com/JetBrains/kotlin | dex（无单独文件） | `app/src/main/assets/licenses/kotlin-stdlib-LICENSE.txt` |

说明：
- 字体是修改过的子集（`tools/fonts/build-subset.sh` 从 Google Fonts CSS API 取源字体，`pyftsubset --no-hinting` 按 `tools/fonts/charset.txt` 生成），文件名已改为 `serif-sc-subset.ttf`，按 OFL-1.1 随附许可原文与版权声明；源字体不进入仓库。
- 以上四份许可文本同时打进 APK（`assets/licenses/`），App 内「设置 → 关于 → 开源许可」可阅读。

### sherpa-onnx 预编译库内静态包含的第三方代码

`libsherpa-onnx-jni.so` 是 sherpa-onnx 官方预编译产物，内部静态链接了其上游依赖（未改动）。从二进制符号/字符串可见包括但不限于：

| 组件 | 许可 | 上游 |
|---|---|---|
| kaldi-decoder、kaldi-hmm-gmm、kaldi-native-fbank、kaldi-native-io | Apache-2.0 | https://github.com/k2-fsa/kaldi-decoder 等 k2-fsa 仓库 |
| OpenFST | Apache-2.0 | https://www.openfst.org/ |
| simple-sentencepiece（含 Darts 双数组 trie） | Apache-2.0（simple-sentencepiece）；darts.h 为 BSD 系许可 | https://github.com/pkufool/simple-sentencepiece |
| nlohmann/json | MIT | https://github.com/nlohmann/json |
| uvw / libuv（若按 sherpa-onnx 构建选项启用） | MIT / MIT | https://github.com/skypjack/uvw |

未包含 espeak-ng / piper-phonemize 代码（2.0.4 起 sherpa-onnx 的 TTS 前端不再使用 espeak-ng；二进制里只有配置字段名与一条弃用提示字符串）。这些子依赖的完整清单以 sherpa-onnx 上游仓库及其 LICENSE 文件为准。

## 2. 运行期由用户下载的 TTS 音色模型（不随 App 分发）

「音色管理」页的模型是纯数据文件，用户点「下载」时从 hf-mirror（`https://hf-mirror.com/csukuangfj/<id>`）与 sherpa-onnx 的 GitHub Release（vocoder）下载到 App 私有目录；App 只提供名称、说明、来源地址与许可提示：

| 模型 id | 上游仓库 | 许可说明 |
|---|---|---|
| `matcha-icefall-zh-baker`、`matcha-icefall-zh-en` | https://hf-mirror.com/csukuangfj/matcha-icefall-zh-baker 等 | icefall / Matcha-TTS 系列模型，上游项目 Apache-2.0 / MIT；模型仓库本身未单独声明许可 |
| `sherpa-onnx-vits-zh-ll` | https://hf-mirror.com/csukuangfj/sherpa-onnx-vits-zh-ll | sherpa-onnx 官方模型，Apache-2.0 |
| `vits-melo-tts-zh_en` | https://hf-mirror.com/csukuangfj/vits-melo-tts-zh_en | MeloTTS（MIT）转换模型；模型仓库本身未单独声明许可 |
| `vits-zh-hf-*`（社区音色） | `https://hf-mirror.com/csukuangfj/<id>` | **仓库未声明许可**（社区上传的转换模型），仅由用户自行下载使用，App 不打包、不转授权 |

App 内音色列表每行显示「来源」与「许可」；如对外分发 APK，请勿删除这些标注。

## 3. 构建期与测试素材

- Gradle / Android Gradle Plugin 9.5.3：仅构建期使用，许可为 Apache-2.0，不打入 APK。
- `tools/fixtures/finder/gutendex-pride.json`：Gutendex（Project Gutenberg 元数据）公开快照，仅测试用，不入 APK。
- `app/src/main/java/com/freereader/android/diag/SampleText.java`：项目自造的排版测试文本，无第三方版权内容。
- 朗读演示/测试文本、摘抄示例：均为项目自造文本。
