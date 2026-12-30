package com.freereader.android;

import android.app.Application;
import android.content.pm.PackageInfo;

import com.freereader.android.diag.Log;

/** 应用入口：初始化「下载」日志（无 adb 时的唯一真机观测通道）与崩溃捕获。 */
public final class FreeReaderApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        String ver = "?";
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            ver = pi.versionName + " (" + pi.versionCode + ")";
        } catch (Throwable ignored) {
        }
        Log.init(this, ver);
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            Log.line("crash", "thread=" + t.getName() + " " + android.util.Log.getStackTraceString(e));
            if (prev != null) prev.uncaughtException(t, e);
        });
    }
}
