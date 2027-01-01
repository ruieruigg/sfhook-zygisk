package com.xhr.micrelay;

import android.content.Context;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.Method;

public final class RelayMain {
    private static final String TAG = "SfMicRelay";

    private RelayMain() {}

    public static void main(String[] args) {
        try {
            Looper.prepareMainLooper();
            String moduleDir = args.length > 0 ? args[0] : "/data/adb/modules/sf_mic_relay";
            String dataDir = "/data/adb/sf-mic-relay";
            Context ctx = createSystemContext();
            if (ctx == null) {
                Log.e(TAG, "system context unavailable");
                return;
            }
            RelayService service = new RelayService(ctx, moduleDir, dataDir);
            service.start();
            Log.i(TAG, "relay started");
            Looper.loop();
        } catch (Throwable t) {
            Log.e(TAG, "relay fatal", t);
            System.out.println("relay fatal: " + t);
        }
    }

    private static Context createSystemContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method systemMain = at.getDeclaredMethod("systemMain");
            systemMain.setAccessible(true);
            Object thread = systemMain.invoke(null);
            Method getSystemContext = at.getDeclaredMethod("getSystemContext");
            getSystemContext.setAccessible(true);
            Object context = getSystemContext.invoke(thread);
            if (context instanceof Context) {
                return (Context) context;
            }
        } catch (Throwable t) {
            Log.e(TAG, "system context error", t);
        }
        return null;
    }
}
