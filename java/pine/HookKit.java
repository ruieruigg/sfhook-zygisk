package com.xhr.sfhook.pine;

import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;

public final class HookKit {
    private static final String TAG = "SfHook";

    public interface Handler {
        Object invoke(Object[] args, Method backup) throws Throwable;
    }

    public static final class Hooker {
        final Handler handler;
        volatile Method backup;

        Hooker(Handler handler) {
            this.handler = handler;
        }

        public Object callback(Object[] args) throws Throwable {
            return handler.invoke(args, backup);
        }
    }

    private static final ArrayList<Object> KEEP = new ArrayList<Object>();
    private static Method spGet;

    static boolean debugLog() {
        try {
            Method m = spGet;
            if (m == null) {
                Class<?> sp = Class.forName("android.os.SystemProperties");
                m = sp.getDeclaredMethod("get", String.class, String.class);
                m.setAccessible(true);
                spGet = m;
            }
            Object v = m.invoke(null, "persist.sfhook.log", "0");
            return "1".equals(v);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void logi(String msg) {
        if (debugLog()) Log.i(TAG, msg);
    }

    static void loge(String msg, Throwable t) {
        if (debugLog()) Log.e(TAG, msg, t);
    }

    private static final Method CALLBACK;

    static {
        Method cb = null;
        try {
            cb = Hooker.class.getMethod("callback", Object[].class);
        } catch (Throwable t) {
            loge("resolve callback failed", t);
        }
        CALLBACK = cb;
    }

    private HookKit() {}

    static Method hook(Method target, Handler handler) {
        if (target == null || CALLBACK == null) return null;
        try {
            target.setAccessible(true);
            Hooker hooker = new Hooker(handler);
            Method backup = SfHookEntry.nativeLsplantHook(target, hooker, CALLBACK);
            if (backup == null) {
                loge("lsplant hook failed: " + target, null);
                return null;
            }
            hooker.backup = backup;
            KEEP.add(hooker);
            KEEP.add(backup);
            logi("hooked " + target.getDeclaringClass().getSimpleName() + "." + target.getName());
            return backup;
        } catch (Throwable t) {
            loge("hook error: " + target, t);
            return null;
        }
    }

    static Method findMethod(Class<?> clazz, String name, Class<?>... params) {
        Class<?> c = clazz;
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    static Object proceed(Method backup, Object[] args) throws Throwable {
        if (backup == null) return null;
        try {
            int paramCount = backup.getParameterTypes().length;
            if (args != null && args.length == paramCount + 1) {
                Object self = args[0];
                Object[] params = new Object[paramCount];
                System.arraycopy(args, 1, params, 0, paramCount);
                return backup.invoke(self, params);
            }
            return backup.invoke(null, args == null ? new Object[0] : args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause != null) throw cause;
            throw e;
        }
    }
}
