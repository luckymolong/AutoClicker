package com.autoclick.app;

import android.app.Application;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 全局崩溃日志：把未捕获异常写入应用外部私有目录 logs/crash-*.log，
 * 便于用户通过 adb / 文件管理器导出排查（不会上传任何数据）。
 */
public class App extends Application {

    private static final String TAG = "AutoClickerApp";

    @Override
    public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            saveCrashLog(thread, throwable);
            if (previous != null) {
                previous.uncaughtException(thread, throwable);
            }
        });
    }

    private void saveCrashLog(Thread thread, Throwable throwable) {
        try {
            File base = getExternalFilesDir(null);
            if (base == null) base = getFilesDir();
            File dir = new File(base, "logs");
            if (!dir.exists() && !dir.mkdirs()) return;
            String time = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(new Date());
            File file = new File(dir, "crash-" + time + ".log");
            try (PrintWriter writer = new PrintWriter(new FileWriter(file, true))) {
                writer.println("time=" + new Date());
                writer.println("thread=" + thread.getName());
                writer.println("version=" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")");
                throwable.printStackTrace(writer);
            }
            Log.e(TAG, "crash log saved: " + file.getAbsolutePath(), throwable);
        } catch (Throwable ignored) {
            Log.e(TAG, "save crash log failed", ignored);
        }
    }
}
