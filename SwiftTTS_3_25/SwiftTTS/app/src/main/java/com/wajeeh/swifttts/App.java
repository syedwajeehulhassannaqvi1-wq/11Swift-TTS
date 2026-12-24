package com.wajeeh.swifttts;

import android.app.Application;

/** Loads the "save logs" choice as soon as the app process starts. */
public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        try {
            DebugLog.setEnabled(Prefs.logsEnabled(this));
        } catch (Throwable ignored) { }
        // Word Voice Rules are read from their file once, away from the main thread.
        final java.io.File rulesDir = getFilesDir();
        new Thread(new Runnable() {
            @Override public void run() {
                try { WordRules.load(rulesDir); } catch (Throwable ignored) { }
                try { UrduWords.warmUp(); } catch (Throwable ignored) { }   // built-in Urdu word library
            }
        }, "sw-rules-app").start();
    }
}
