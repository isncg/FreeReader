package com.freereader.android.finder;

import android.content.Context;

import com.freereader.android.core.finder.SourceDef;
import com.freereader.android.diag.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/** 书源配置：首次运行把 assets/finder/sources.json 复制到 files/finder/sources.json（用户可改）。 */
public final class SourceStore {

    private SourceStore() {
    }

    public static File file(Context ctx) {
        return new File(new File(ctx.getFilesDir(), "finder"), "sources.json");
    }

    public static synchronized List<SourceDef> load(Context ctx) {
        File f = file(ctx);
        try {
            if (!f.exists()) {
                String def = readAsset(ctx, "finder/sources.json");
                if (def.isEmpty()) def = SourceDef.FALLBACK_JSON;
                File dir = f.getParentFile();
                if (dir != null && !dir.exists() && !dir.mkdirs()) throw new java.io.IOException("建目录失败");
                try (FileOutputStream fo = new FileOutputStream(f)) {
                    fo.write(def.getBytes(StandardCharsets.UTF_8));
                }
            }
            String json = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            List<SourceDef> list = SourceDef.parse(json);
            if (!list.isEmpty()) return list;
            Log.line("finder", "sources.json 解析为空，回退内置默认");
        } catch (Throwable t) {
            Log.line("finder", "读取 sources.json 失败，回退内置默认 " + Log.stack(t));
        }
        return SourceDef.parse(SourceDef.FALLBACK_JSON);
    }

    private static String readAsset(Context ctx, String name) {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }
}
