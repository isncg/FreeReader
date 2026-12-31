package com.freereader.android.core.tts;

/** 主线程上的朗读与试听互斥；没有朗读服务时也可以先启动试听。 */
public final class TtsPlayback {
    private boolean pausedByFocus;
    private Runnable preview;

    public void beginPreview(Runnable stop) {
        cancelPreview();
        preview = stop;
    }

    public void endPreview(Runnable stop) {
        if (preview == stop) preview = null;
    }

    private void cancelPreview() {
        Runnable stop = preview;
        preview = null;
        if (stop != null) stop.run();
    }

    public void beforeBookPlayback() {
        pausedByFocus = false;
        cancelPreview(); // 临时失焦不等于放弃焦点，不能依赖系统回调停止试听
    }

    public void pause(TtsController controller) {
        // 用户明确暂停（包括试听）优先于先前的临时失焦，即使已经暂停。
        pausedByFocus = false;
        if (controller != null) controller.pause();
    }

    public void pauseForFocus(TtsController controller) {
        if (controller != null && controller.state() == TtsController.State.PLAYING) {
            pausedByFocus = true;
            controller.pause();
        }
    }

    public void resumeAfterFocus(TtsController controller) {
        if (pausedByFocus && controller != null && controller.state() == TtsController.State.PAUSED) {
            beforeBookPlayback();
            controller.resume();
        }
    }
}
