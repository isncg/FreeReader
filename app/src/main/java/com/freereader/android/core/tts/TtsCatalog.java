package com.freereader.android.core.tts;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 可下载的离线中文朗读音色目录（纯 Java，JVM 可断言）。
 *
 * 音色 = sherpa-onnx 开源模型的数据文件（model.onnx / tokens.txt / lexicon.txt / rule fst 等），
 * 由 App 内嵌的 sherpa-onnx 运行时加载（引擎在 APK 的 jniLibs/arm64-v8a 里），
 * 下载到私有目录 files/tts/models/<id>/ 即可，不用装 APK、不用卸载旧音色，可同时保留多个模型。
 *
 * 文件清单与字节数按 hf-mirror（csukuangfj/<id>）实际文件固化，下载完成后据此校验完整性；
 * 模型配置（modelFile / lexicon / ruleFsts）照抄 sherpa-onnx v2.0.4 官方 TTS 引擎 APK 生成脚本
 * scripts/apk/generate-tts-apk-script.py（espeak-ng-data 与 dict/ 在 2.0.4 已不用，不下载）。
 * 需要额外 piper-phonemize 原生库的 piper 音色、hf-mirror 上找不到仓库的音色不在目录里。
 */
public final class TtsCatalog {

    public static final String VERSION = "2.0.4";
    public static final String HF_BASE = "https://hf-mirror.com/csukuangfj/";
    public static final String VOCODER_BASE =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/vocoder-models/";

    /** 单个文件下载大小上限（目录里最大 170 MB；留余量并防异常响应）。 */
    public static final long MAX_FILE_BYTES = 300L * 1024 * 1024;

    /** 下载状态（UI 与断言共用）。 */
    public static final int ST_NONE = 0;
    public static final int ST_DOWNLOADING = 1;
    public static final int ST_DOWNLOADED = 2;
    public static final int ST_FAILED = 5;

    /** 模型目录里的一个文件（相对路径 + 期望字节数 + 下载 URL）。 */
    public static final class FileSpec {
        public final String relPath;
        public final long sizeBytes;
        public final String url;

        FileSpec(String relPath, long sizeBytes, String url) {
            this.relPath = relPath;
            this.sizeBytes = sizeBytes;
            this.url = url;
        }
    }

    /** 一条可下载音色（一个模型目录）。 */
    public static final class Entry {
        public final String id;
        public final String name;
        public final String detail;
        public final boolean recommended;
        /** 纯中文模型（词表无拉丁字母，英文要按字母读音替换后再合成）。 */
        public final boolean zhOnly;
        /** "vits" 或 "matcha"。 */
        public final String kind;
        /** 主模型文件（相对模型目录）。 */
        public final String modelFile;
        /** Matcha 的 vocoder 文件（相对模型目录）；VITS 为空串。 */
        public final String vocoderFile;
        public final String lexiconFile;
        public final String tokensFile;
        /** 规则 FST（csv，相对模型目录）；没有则空串。 */
        public final String ruleFsts;
        /** 规则 FAR（csv，相对模型目录）；没有则空串。 */
        public final String ruleFars;
        public final List<FileSpec> files;
        public final long sizeBytes;
        /** 许可说明（音色管理页展示；模型是运行期由用户下载的纯数据文件，不随 App 分发）。 */
        public String license = "";
        /** 模型来源仓库地址。 */
        public String sourceUrl = "";

        Entry(String id, String name, String detail, boolean recommended, boolean zhOnly, String kind,
              String modelFile, String vocoderFile, String lexiconFile, String tokensFile,
              String ruleFsts, String ruleFars, List<FileSpec> files) {
            this.id = id;
            this.name = name;
            this.detail = detail;
            this.recommended = recommended;
            this.zhOnly = zhOnly;
            this.kind = kind;
            this.modelFile = modelFile;
            this.vocoderFile = vocoderFile;
            this.lexiconFile = lexiconFile;
            this.tokensFile = tokensFile;
            this.ruleFsts = ruleFsts;
            this.ruleFars = ruleFars;
            this.files = Collections.unmodifiableList(files);
            long total = 0;
            for (FileSpec f : files) total += f.sizeBytes;
            this.sizeBytes = total;
        }

        /** 约 86.0 MB 这类展示文本。 */
        public String sizeLabel() {
            return TtsCatalog.sizeLabel(sizeBytes);
        }
    }

    private static final List<Entry> ALL;

    static {
        List<Entry> l = new ArrayList<>();
        l.add(new Entry("matcha-icefall-zh-baker", "Matcha 中文 · baker", "Matcha 中文模型（Baker 数据集，单女声，自然；纯中文模型，英文按字母读音、不拼单词）", true, true, "matcha",
                "model-steps-3.onnx", "vocos-22khz-univ.onnx", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 19591L, HF_BASE + "matcha-icefall-zh-baker/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 1363705L, HF_BASE + "matcha-icefall-zh-baker/resolve/main/lexicon.txt"), new FileSpec("model-steps-3.onnx", 75624612L, HF_BASE + "matcha-icefall-zh-baker/resolve/main/model-steps-3.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "matcha-icefall-zh-baker/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "matcha-icefall-zh-baker/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "matcha-icefall-zh-baker/resolve/main/number.fst"), new FileSpec("vocos-22khz-univ.onnx", 53884024L, VOCODER_BASE + "vocos-22khz-univ.onnx"))));
        l.add(new Entry("vits-melo-tts-zh_en", "MeloTTS 中英混合 · melo-tts-zh_en", "MeloTTS 中英混合模型（体积较大，中英混读）", true, false, "vits",
                "model.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 655L, HF_BASE + "vits-melo-tts-zh_en/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 6837671L, HF_BASE + "vits-melo-tts-zh_en/resolve/main/lexicon.txt"), new FileSpec("model.onnx", 170429550L, HF_BASE + "vits-melo-tts-zh_en/resolve/main/model.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-melo-tts-zh_en/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-melo-tts-zh_en/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-melo-tts-zh_en/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-fanchen-C", "社区音色 · fanchen-C", "vits-zh-hf 社区中文音色（fanchen-C；纯中文模型，英文按字母读音、不拼单词）", true, true, "vits",
                "vits-zh-hf-fanchen-C.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 331L, HF_BASE + "vits-zh-hf-fanchen-C/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2457843L, HF_BASE + "vits-zh-hf-fanchen-C/resolve/main/lexicon.txt"), new FileSpec("vits-zh-hf-fanchen-C.onnx", 121266652L, HF_BASE + "vits-zh-hf-fanchen-C/resolve/main/vits-zh-hf-fanchen-C.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-fanchen-C/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-fanchen-C/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-fanchen-C/resolve/main/number.fst"))));
        l.add(new Entry("sherpa-onnx-vits-zh-ll", "VITS 中文 · zh-ll", "VITS 中文模型（sherpa-onnx 官方；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "model.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 331L, HF_BASE + "sherpa-onnx-vits-zh-ll/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 376868L, HF_BASE + "sherpa-onnx-vits-zh-ll/resolve/main/lexicon.txt"), new FileSpec("model.onnx", 121100803L, HF_BASE + "sherpa-onnx-vits-zh-ll/resolve/main/model.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "sherpa-onnx-vits-zh-ll/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "sherpa-onnx-vits-zh-ll/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "sherpa-onnx-vits-zh-ll/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-fanchen-wnj", "社区音色 · fanchen-wnj", "vits-zh-hf 社区中文音色（fanchen-wnj；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "vits-zh-hf-fanchen-wnj.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 331L, HF_BASE + "vits-zh-hf-fanchen-wnj/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2457843L, HF_BASE + "vits-zh-hf-fanchen-wnj/resolve/main/lexicon.txt"), new FileSpec("vits-zh-hf-fanchen-wnj.onnx", 121076185L, HF_BASE + "vits-zh-hf-fanchen-wnj/resolve/main/vits-zh-hf-fanchen-wnj.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-fanchen-wnj/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-fanchen-wnj/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-fanchen-wnj/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-fanchen-unity", "社区音色 · fanchen-unity", "vits-zh-hf 社区中文音色（fanchen-unity；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "vits-zh-hf-fanchen-unity.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 331L, HF_BASE + "vits-zh-hf-fanchen-unity/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2457843L, HF_BASE + "vits-zh-hf-fanchen-unity/resolve/main/lexicon.txt"), new FileSpec("vits-zh-hf-fanchen-unity.onnx", 121076187L, HF_BASE + "vits-zh-hf-fanchen-unity/resolve/main/vits-zh-hf-fanchen-unity.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-fanchen-unity/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-fanchen-unity/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-fanchen-unity/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-fanchen-ZhiHuiLaoZhe", "社区音色 · fanchen-ZhiHuiLaoZhe", "vits-zh-hf 社区中文音色（fanchen-ZhiHuiLaoZhe；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "vits-zh-hf-fanchen-ZhiHuiLaoZhe.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 331L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2457843L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe/resolve/main/lexicon.txt"), new FileSpec("vits-zh-hf-fanchen-ZhiHuiLaoZhe.onnx", 121076194L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe/resolve/main/vits-zh-hf-fanchen-ZhiHuiLaoZhe.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-fanchen-ZhiHuiLaoZhe_new", "社区音色 · fanchen-ZhiHuiLaoZhe_new", "vits-zh-hf 社区中文音色（fanchen-ZhiHuiLaoZhe_new；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "vits-zh-hf-fanchen-ZhiHuiLaoZhe_new.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 331L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe_new/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2457843L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe_new/resolve/main/lexicon.txt"), new FileSpec("vits-zh-hf-fanchen-ZhiHuiLaoZhe_new.onnx", 121076198L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe_new/resolve/main/vits-zh-hf-fanchen-ZhiHuiLaoZhe_new.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe_new/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe_new/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-fanchen-ZhiHuiLaoZhe_new/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-doom", "社区音色 · doom", "vits-zh-hf 社区中文音色（doom；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "doom.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 268L, HF_BASE + "vits-zh-hf-doom/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2764076L, HF_BASE + "vits-zh-hf-doom/resolve/main/lexicon.txt"), new FileSpec("doom.onnx", 121913906L, HF_BASE + "vits-zh-hf-doom/resolve/main/doom.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-doom/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-doom/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-doom/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-echo", "社区音色 · echo", "vits-zh-hf 社区中文音色（echo；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "echo.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 268L, HF_BASE + "vits-zh-hf-echo/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2764076L, HF_BASE + "vits-zh-hf-echo/resolve/main/lexicon.txt"), new FileSpec("echo.onnx", 121913906L, HF_BASE + "vits-zh-hf-echo/resolve/main/echo.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-echo/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-echo/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-echo/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-zenyatta", "社区音色 · zenyatta", "vits-zh-hf 社区中文音色（zenyatta；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "zenyatta.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 268L, HF_BASE + "vits-zh-hf-zenyatta/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2764076L, HF_BASE + "vits-zh-hf-zenyatta/resolve/main/lexicon.txt"), new FileSpec("zenyatta.onnx", 121913906L, HF_BASE + "vits-zh-hf-zenyatta/resolve/main/zenyatta.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-zenyatta/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-zenyatta/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-zenyatta/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-abyssinvoker", "社区音色 · abyssinvoker", "vits-zh-hf 社区中文音色（abyssinvoker；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "abyssinvoker.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 268L, HF_BASE + "vits-zh-hf-abyssinvoker/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2764076L, HF_BASE + "vits-zh-hf-abyssinvoker/resolve/main/lexicon.txt"), new FileSpec("abyssinvoker.onnx", 121913906L, HF_BASE + "vits-zh-hf-abyssinvoker/resolve/main/abyssinvoker.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-abyssinvoker/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-abyssinvoker/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-abyssinvoker/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-keqing", "社区音色 · keqing", "vits-zh-hf 社区中文音色（keqing；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "keqing.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 268L, HF_BASE + "vits-zh-hf-keqing/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2764076L, HF_BASE + "vits-zh-hf-keqing/resolve/main/lexicon.txt"), new FileSpec("keqing.onnx", 121913906L, HF_BASE + "vits-zh-hf-keqing/resolve/main/keqing.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-keqing/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-keqing/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-keqing/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-eula", "社区音色 · eula", "vits-zh-hf 社区中文音色（eula；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "eula.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 268L, HF_BASE + "vits-zh-hf-eula/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2764076L, HF_BASE + "vits-zh-hf-eula/resolve/main/lexicon.txt"), new FileSpec("eula.onnx", 121913906L, HF_BASE + "vits-zh-hf-eula/resolve/main/eula.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-eula/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-eula/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-eula/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-bronya", "社区音色 · bronya", "vits-zh-hf 社区中文音色（bronya；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "bronya.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 268L, HF_BASE + "vits-zh-hf-bronya/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2764076L, HF_BASE + "vits-zh-hf-bronya/resolve/main/lexicon.txt"), new FileSpec("bronya.onnx", 121913906L, HF_BASE + "vits-zh-hf-bronya/resolve/main/bronya.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-bronya/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-bronya/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-bronya/resolve/main/number.fst"))));
        l.add(new Entry("vits-zh-hf-theresa", "社区音色 · theresa", "vits-zh-hf 社区中文音色（theresa；纯中文模型，英文按字母读音、不拼单词）", false, true, "vits",
                "theresa.onnx", "", "lexicon.txt", "tokens.txt", "phone.fst,date.fst,number.fst", "",
                files(new FileSpec("tokens.txt", 268L, HF_BASE + "vits-zh-hf-theresa/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 2764076L, HF_BASE + "vits-zh-hf-theresa/resolve/main/lexicon.txt"), new FileSpec("theresa.onnx", 121913906L, HF_BASE + "vits-zh-hf-theresa/resolve/main/theresa.onnx"), new FileSpec("phone.fst", 88630L, HF_BASE + "vits-zh-hf-theresa/resolve/main/phone.fst"), new FileSpec("date.fst", 59154L, HF_BASE + "vits-zh-hf-theresa/resolve/main/date.fst"), new FileSpec("number.fst", 64482L, HF_BASE + "vits-zh-hf-theresa/resolve/main/number.fst"))));
        l.add(new Entry("matcha-icefall-zh-en", "Matcha 中英混合 · zh-en", "Matcha 中英混合模型（中英混读，需配套 vocoder）", false, false, "matcha",
                "model-steps-3.onnx", "vocos-16khz-univ.onnx", "lexicon.txt", "tokens.txt", "phone-zh.fst,date-zh.fst,number-zh.fst", "",
                files(new FileSpec("tokens.txt", 21146L, HF_BASE + "matcha-icefall-zh-en/resolve/main/tokens.txt"), new FileSpec("lexicon.txt", 1400278L, HF_BASE + "matcha-icefall-zh-en/resolve/main/lexicon.txt"), new FileSpec("model-steps-3.onnx", 75717082L, HF_BASE + "matcha-icefall-zh-en/resolve/main/model-steps-3.onnx"), new FileSpec("phone-zh.fst", 88630L, HF_BASE + "matcha-icefall-zh-en/resolve/main/phone-zh.fst"), new FileSpec("date-zh.fst", 59154L, HF_BASE + "matcha-icefall-zh-en/resolve/main/date-zh.fst"), new FileSpec("number-zh.fst", 64482L, HF_BASE + "matcha-icefall-zh-en/resolve/main/number-zh.fst"), new FileSpec("vocos-16khz-univ.onnx", 53882848L, VOCODER_BASE + "vocos-16khz-univ.onnx"))));
        for (Entry e : l) {
            e.sourceUrl = HF_BASE + e.id;
            if (e.id.startsWith("matcha-icefall-")) {
                e.license = "Apache-2.0 / MIT（icefall / Matcha 系列；模型仓库未单独声明许可；vocoder 来自 sherpa-onnx 发布页）";
            } else if (e.id.equals("vits-melo-tts-zh_en")) {
                e.license = "MIT（MeloTTS 转换模型；模型仓库未单独声明许可）";
            } else if (e.id.startsWith("sherpa-onnx-")) {
                e.license = "Apache-2.0（sherpa-onnx 官方模型）";
            } else {
                e.license = "未声明许可（社区上传的 vits-zh-hf 模型，仅由用户自行下载使用）";
            }
        }
        ALL = Collections.unmodifiableList(l);
    }

    private static List<FileSpec> files(FileSpec... specs) {
        List<FileSpec> list = new ArrayList<>();
        Collections.addAll(list, specs);
        return list;
    }

    private TtsCatalog() {
    }

    public static List<Entry> all() {
        return ALL;
    }

    public static Entry find(String id) {
        if (id == null) return null;
        for (Entry e : ALL) {
            if (e.id.equals(id)) return e;
        }
        return null;
    }

    /** 字节数展示：<1 MB 用 KB，其它保留 1 位小数的 MB。 */
    public static String sizeLabel(long bytes) {
        if (bytes <= 0) return "0 MB";
        if (bytes < 1024L * 1024L) return String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0);
        return String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    /** 模型文件是否完整（大小必须与目录登记字节数一致；不一致按未下载/断点续传处理）。 */
    public static boolean looksComplete(long actualBytes, long expectedBytes) {
        return expectedBytes > 0 && actualBytes == expectedBytes;
    }

    /** 下载状态文案（下载状态列）。 */
    public static String downloadStatusText(int state, long got, long total, long expectedSize) {
        switch (state) {
            case ST_DOWNLOADING: {
                long t = total > 0 ? total : expectedSize;
                int pct = t > 0 ? (int) Math.min(100, got * 100 / t) : 0;
                return "下载中 " + pct + "%（" + sizeLabel(got) + " / " + sizeLabel(t) + "）";
            }
            case ST_DOWNLOADED:
                return "已下载（" + sizeLabel(expectedSize) + "）";
            case ST_FAILED:
                return "下载失败";
            default:
                return "未下载（约 " + sizeLabel(expectedSize) + "）";
        }
    }

    public static String enabledStatusText(boolean active) {
        return active ? "使用中" : "未启用";
    }
}
