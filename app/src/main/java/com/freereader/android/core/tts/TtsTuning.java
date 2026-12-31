package com.freereader.android.core.tts;

/** 单个音色模型的合成参数。稳定性滑块向右增加，传给 VITS 的随机量相应减小。 */
public final class TtsTuning {
    public static final TtsTuning DEFAULT = new TtsTuning(1f, 0.667f, 0.8f, 0.2f);
    public static final TtsTuning CLEAR = new TtsTuning(0.9f, 0.5f, 0.3f, 1f);

    public final float rate;
    public final float noiseScale;
    public final float noiseScaleW;
    public final float silenceScale;

    public TtsTuning(float rate, float noiseScale, float noiseScaleW, float silenceScale) {
        this.rate = Math.max(TtsController.MIN_RATE, Math.min(TtsController.MAX_RATE, rate));
        this.noiseScale = Math.max(0f, Math.min(1f, noiseScale));
        this.noiseScaleW = Math.max(0f, Math.min(1f, noiseScaleW));
        this.silenceScale = Math.max(0.1f, Math.min(2f, silenceScale));
    }

    public static TtsTuning fromSliders(int speed, int voice, int rhythm, int pause) {
        return new TtsTuning((speed + 10) / 20f, (1000 - voice) / 1000f,
                (1000 - rhythm) / 1000f, (pause + 1) / 10f);
    }

    public int speedStep() { return Math.round(rate * 20) - 10; }
    public int voiceStability() { return 1000 - Math.round(noiseScale * 1000); }
    public int rhythmStability() { return 1000 - Math.round(noiseScaleW * 1000); }
    public int pauseStep() { return Math.round(silenceScale * 10) - 1; }
}
