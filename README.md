# FreeReader

电子书阅读器
- [x] Android 
- [ ] iOS
## AI 找书

*token is all you need, for freedom*

App 内置 AI Agent，以 browser use 方式全自动抓取互联网图书资源。可对在线阅读的图书做摘抄。

**支持搜索方式**
- 书名、作者、书籍图片等直接信息搜索
- 题材、内容片段等关联信息搜索
- 闲聊，对话中确定想看的书

**AI 模型设置方式**

在「设置 → AI 找书模型」中任选一种方式，配置后点击「测试连接」。

- **OpenAI 兼容 API**：填写服务地址、API Key 和模型名。模型需支持工具调用（`tool_calls`）。
- **ChatGPT 订阅（测试中）**：无需 API Key。点击「Continue with ChatGPT」，在系统浏览器中授权后切回 FreeReader。账号或工作区须允许 FreeReader 使用订阅额度，且有可用模型。仅登录成功并不代表已获授权。

## 书籍格式

- **TXT**：自动识别编码和章节。
- **EPUB 2/3**：仅支持无 DRM 的可重排版式。
- **Markdown（.md）**：按纯文本阅读，不渲染 Markdown 样式。
- **PDF**：按原版式阅读，暂不支持朗读。

也可从 ZIP 或 GZIP（.gz）压缩包中导入上述格式的文件。

## TTS 引擎与朗读音色

FreeReader 内置开源语音合成引擎 [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)，不依赖 Android 系统的 TTS 服务。语音在设备上离线合成，朗读时不会上传书籍内容，也不消耗 AI 找书额度。

朗读需要 ARM64 设备。首次使用时，在「设置 → 音色管理」下载并启用一个音色即可，无需另装引擎。共 17 个音色模型，部分可切换说话人。

- **中文**：Matcha 中文（baker）、VITS 中文（zh-ll）及社区音色。英文单词按字母逐个读出。
- **中英混读**：MeloTTS 中英混合、Matcha 中英混合。
