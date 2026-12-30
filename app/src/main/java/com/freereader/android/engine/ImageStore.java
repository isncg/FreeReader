package com.freereader.android.engine;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.lang.ref.WeakReference;
import java.util.Map;

/**
 * 书内图片解码与缓存（EPUB 等）：按目标显示宽度降采样解码（2 的幂），LRU 上限 32 MB。
 * 资源字节来自 Book.resources（解析期从 EPUB 容器按引用提取）。
 */
public final class ImageStore {

    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int MAX_DECODE_EDGE = 2048;

    private static LruCache<String, Bitmap> cache;
    private static WeakReference<Map<String, byte[]>> owner = new WeakReference<>(null);

    private ImageStore() {
    }

    private static synchronized LruCache<String, Bitmap> cache(Map<String, byte[]> resources) {
        // 同名路径只在同一本书内有效。换书时换整个 LRU，旧解码任务回写也不会污染新书。
        if (cache == null || owner.get() != resources) {
            owner = new WeakReference<>(resources);
            cache = new LruCache<String, Bitmap>(MAX_BYTES) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value == null ? 0 : value.getByteCount();
                }
            };
        }
        return cache;
    }

    public static Bitmap get(Context ctx, Map<String, byte[]> resources, String ref, int targetWidthPx) {
        if (resources == null || ref == null || ref.isEmpty()) return null;
        byte[] data = resources.get(ref);
        if (data == null || data.length == 0) return null;
        int target = Math.max(96, Math.min(MAX_DECODE_EDGE, targetWidthPx <= 0 ? 720 : targetWidthPx));
        // 目标宽度量化到 64px 一档，排版/字体改变时缓存命中率更高
        int bucket = ((target + 63) / 64) * 64;
        String key = ref + "@" + bucket;
        LruCache<String, Bitmap> c = cache(resources);
        Bitmap cached = c.get(key);
        if (cached != null && !cached.isRecycled()) return cached;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) return null;
            int sample = 1;
            while (w / (sample * 2) >= bucket && h / (sample * 2) >= 1) sample *= 2;
            while (w / sample > MAX_DECODE_EDGE || h / sample > MAX_DECODE_EDGE) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (b == null) return null;
            c.put(key, b);
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    public static synchronized void clear() {
        if (cache != null) cache.evictAll();
    }
}
