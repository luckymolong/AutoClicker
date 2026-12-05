package com.autoclick.app.engine;

import android.content.Context;

import com.autoclick.app.engine.adb.AdbEngine;
import com.autoclick.app.model.Profile;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 引擎注册表。 */
public class EngineManager {

    private static volatile EngineManager instance;

    private final Context appContext;
    private final AccessibilityEngine accessibilityEngine = new AccessibilityEngine();
    private final RootEngine rootEngine = new RootEngine();
    private final AdbEngine adbEngine;
    private final ExecutorService checkExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "engine-check");
        t.setDaemon(true);
        return t;
    });

    public static EngineManager get(Context context) {
        if (instance == null) {
            synchronized (EngineManager.class) {
                if (instance == null) instance = new EngineManager(context);
            }
        }
        return instance;
    }

    private EngineManager(Context context) {
        appContext = context.getApplicationContext();
        adbEngine = new AdbEngine(appContext);
    }

    public ClickEngine engine(String id) {
        if (Profile.ENGINE_ROOT.equals(id)) return rootEngine;
        if (Profile.ENGINE_ADB.equals(id)) return adbEngine;
        return accessibilityEngine;
    }

    public AccessibilityEngine accessibility() {
        return accessibilityEngine;
    }

    public RootEngine root() {
        return rootEngine;
    }

    public AdbEngine adb() {
        return adbEngine;
    }

    public void checkRootAsync(Runnable done) {
        rootEngine.checkAsync(checkExecutor, done);
    }

    public Context appContext() {
        return appContext;
    }
}
