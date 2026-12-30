package com.freereader.android.core.paginate;

/** 一个块排好后的行度量（由引擎实现：StaticLayout 适配；JVM 测试用假度量）。坐标相对块内第一行顶部。 */
public interface BlockLayout {
    int lineCount();

    float lineTop(int i);

    float lineBottom(int i);

    /** 第 i 行在块纯文本里的起始/结束偏移（UTF-16）。 */
    int lineStart(int i);

    int lineEnd(int i);

    default float height() {
        return lineCount() == 0 ? 0f : lineBottom(lineCount() - 1) - lineTop(0);
    }
}
