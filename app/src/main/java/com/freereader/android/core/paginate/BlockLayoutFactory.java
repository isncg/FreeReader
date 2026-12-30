package com.freereader.android.core.paginate;

import com.freereader.android.core.ir.Block;

/** 引擎提供给分页器的接口：块布局 + 块上下外边距（px）。 */
public interface BlockLayoutFactory {
    BlockLayout layout(Block b, float width);

    float marginTop(Block b);

    float marginBottom(Block b);
}
