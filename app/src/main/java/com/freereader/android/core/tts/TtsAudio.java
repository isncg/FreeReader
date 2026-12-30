package com.freereader.android.core.tts;

/**
 * 朗读音频的播放缓冲换算（纯 Java，JVM 可断言）。
 *
 * sherpa-onnx 合成出来的 float 采样经 android AudioTrack（MODE_STREAM）播放时，
 * 缓冲区没填满就 play() 的话 AudioFlinger 不会真正出声 —— 短句（音频短于一个缓冲区）会
 * 完全没声音、播放头一直是 0。真机日志指纹（vivo V2361A）：整本日志里 5 条 < 0.5s 的短句
 * （如 0.39s 的「墨老！」）句完成时间都比音频时长多 3.2s（= 等死了兜底超时），
 * 320 条 ≥ 0.5s 的句子只有 ~0.18s 开销。
 * 修法：播放前把不足一个缓冲区的采样在末尾补静音凑满（{@link #padToBuffer}），再写满缓冲区后 play()。
 */
public final class TtsAudio {

    private TtsAudio() {
    }

    /** ENCODING_PCM_FLOAT 单声道的每帧字节数。 */
    public static final int BYTES_PER_FRAME = 4;

    /** 缓冲区兜底时长（毫秒）：设备给不出 minBufferSize 时按它算。 */
    public static final int MIN_BUFFER_MS = 50;

    /**
     * AudioTrack 缓冲区的帧数（= float 采样个数）：取 minBufferSize 的 2 倍与 50ms 两者的较大者。
     *
     * @param sampleRate  采样率（Hz）
     * @param minBufBytes AudioTrack.getMinBufferSize 的返回值（≤ 0 视作未知）
     */
    public static int bufferFrames(int sampleRate, int minBufBytes) {
        int sr = Math.max(1, sampleRate);
        int floorBytes = Math.max(1, sr * MIN_BUFFER_MS / 1000) * BYTES_PER_FRAME;
        int bytes = Math.max(minBufBytes > 0 ? minBufBytes * 2 : 0, floorBytes);
        return Math.max(1, bytes / BYTES_PER_FRAME);
    }

    /** 采样短于一个缓冲区时在末尾补静音（0）凑满 bufFrames；够长则原样返回。 */
    public static float[] padToBuffer(float[] samples, int bufFrames) {
        int need = Math.max(0, bufFrames);
        if (samples == null) return new float[need];
        if (samples.length >= need) return samples;
        float[] out = new float[need];
        System.arraycopy(samples, 0, out, 0, samples.length);
        return out;
    }
}
