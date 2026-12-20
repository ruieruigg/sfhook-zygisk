package com.xhr.sfhook.pine;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Environment;
import android.os.Looper;
import android.telephony.PhoneStateListener;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.view.ViewGroup;
import android.view.WindowManager;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.Executor;

public final class SfHookEntry {
    private static final String TAG = "SfHook";
    private static final Set<String> MODEL_KEYS = new HashSet<String>();
    private static volatile boolean active = false;
    private static volatile Context appContext = null;
    private static volatile int cachedMode = -1;
    private static volatile boolean callStateInit = false;
    private static volatile boolean callUi = false;
    private static volatile boolean cleanupRunning = false;
    private static volatile long lastStart = 0L;
    private static volatile boolean modelLogged = false;
    private static volatile boolean offhook = false;
    private static volatile boolean ringing = false;
    private static Method sysGet1;
    private static Method sysGet2;

    private static native boolean nativeIsActive();
    private static native int nativeGuard();
    private static native boolean nativeLsplantInit();
    static native Method nativeLsplantHook(Method target, Object hooker, Method callback);

    static {
        MODEL_KEYS.add("ro.product.model");
        MODEL_KEYS.add("ro.product.vendor.model");
        MODEL_KEYS.add("ro.product.odm.model");
        MODEL_KEYS.add("ro.product.system.model");
        MODEL_KEYS.add("ro.product.system_ext.model");
        MODEL_KEYS.add("ro.product.product.model");
    }

    private SfHookEntry() {}

    private static String currentProcessName() {
        try {
            String p = System.getProperty("sfhook.process", "");
            if (p != null && !p.isEmpty()) return p;
        } catch (Throwable ignored) {}
        try {
            FileInputStream in = new FileInputStream("/proc/self/cmdline");
            byte[] buf = new byte[128];
            int n = in.read(buf);
            in.close();
            if (n > 0) {
                int i = 0;
                while (i < n && buf[i] != 0) i++;
                return new String(buf, 0, i);
            }
        } catch (Throwable ignored) {}
        try {
            String p = Application.getProcessName();
            if (p != null && !p.isEmpty()) return p;
        } catch (Throwable ignored) {}
        return "";
    }

    public static void install() {
        try {
            HookKit.logi("install begin");
            String libdir = System.getProperty("sfhook.libdir", "");
            System.load(libdir + "/libsfhook_core.so");
            active = nativeCheck();
            HookKit.logi("active=" + active);
            String pn = currentProcessName();
            if (!"com.sgs.next".equals(pn) && !pn.startsWith("com.sgs.next:")) {
                HookKit.logi("skip process " + pn);
                return;
            }
            System.load(libdir + "/liblsplant.so");
            System.load(libdir + "/libsfhook_lsplant.so");
            boolean initOk = nativeLsplantInit();
            HookKit.logi("lsplant init=" + initOk);
            if (!initOk) return;
            watchLicense();
            try {
                Class<?> sp = Class.forName("android.os.SystemProperties");
                sysGet1 = sp.getDeclaredMethod("get", String.class);
                sysGet1.setAccessible(true);
                sysGet2 = sp.getDeclaredMethod("get", String.class, String.class);
                sysGet2.setAccessible(true);
            } catch (Throwable t) {
                HookKit.loge("resolve SystemProperties failed", t);
            }
            hookApplicationAttach();
            hookHandleBindApplication();
            hookSystemProperties();
            hookMediaRecorder();
            hookAudioRecord();
            hookWindowManager();
            HookKit.logi("hooks installed");
        } catch (Throwable t) {
            HookKit.loge("install failed", t);
        }
    }

    public static boolean isActive() {
        return active;
    }

    private static boolean nativeCheck() {
        try {
            return nativeIsActive() && nativeGuard() == 0x5A3C;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean allowed() {
        return active;
    }

    private static void watchLicense() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(30000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                    boolean ok = nativeCheck();
                    if (ok != active) {
                        HookKit.logi("license state changed: " + ok);
                    }
                    active = ok;
                }
            }
        }, "sfhook-watch");
        t.setDaemon(true);
        t.start();
    }

    private static Context getContext() {
        Context ctx = appContext;
        if (ctx != null) return ctx;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            return app instanceof Context ? (Context) app : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void hookApplicationAttach() {
        Method attach = HookKit.findMethod(Application.class, "attach", Context.class);
        HookKit.hook(attach, new HookKit.Handler() {
            @Override
            public Object invoke(Object[] args, Method backup) throws Throwable {
                Object result = HookKit.proceed(backup, args);
                try {
                    Object ctx = args.length > 1 ? args[1] : null;
                    if (ctx instanceof Context) {
                        appContext = (Context) ctx;
                        initCallState((Context) ctx);
                    }
                } catch (Throwable t) {
                    HookKit.loge("attach hook failed", t);
                }
                return result;
            }
        });
    }

    private static void hookHandleBindApplication() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Class<?> bindData = Class.forName("android.app.ActivityThread$AppBindData");
            Method m = HookKit.findMethod(at, "handleBindApplication", bindData);
            HookKit.hook(m, new HookKit.Handler() {
                @Override
                public Object invoke(Object[] args, Method backup) throws Throwable {
                    Object result = HookKit.proceed(backup, args);
                    try {
                        Context ctx = getContext();
                        if (ctx != null) {
                            appContext = ctx;
                            initCallState(ctx);
                        }
                    } catch (Throwable t) {
                        HookKit.loge("bindApplication hook failed", t);
                    }
                    return result;
                }
            });
        } catch (Throwable t) {
            HookKit.loge("hook ActivityThread.handleBindApplication failed", t);
        }
    }

    private static void setCallState(int state) {
        if (state == TelephonyManager.CALL_STATE_RINGING) {
            ringing = true;
            offhook = false;
        } else if (state == TelephonyManager.CALL_STATE_OFFHOOK) {
            ringing = false;
            offhook = true;
        } else {
            ringing = false;
            offhook = false;
        }
    }

    private static void initCallState(Context ctx) {
        if (ctx == null || callStateInit) return;
        callStateInit = true;
        try {
            final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            try {
                TelephonyManager tm = (TelephonyManager) app.getSystemService(Context.TELEPHONY_SERVICE);
                if (tm != null) {
                    tm.listen(new PhoneStateListener() {
                        @Override
                        public void onCallStateChanged(int state, String phoneNumber) {
                            setCallState(state);
                        }
                    }, PhoneStateListener.LISTEN_CALL_STATE);
                    setCallState(tm.getCallState());
                }
            } catch (Throwable ignored) {}
            try {
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        if (intent == null) return;
                        String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
                        if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
                            setCallState(TelephonyManager.CALL_STATE_RINGING);
                        } else if (TelephonyManager.EXTRA_STATE_OFFHOOK.equals(state)) {
                            setCallState(TelephonyManager.CALL_STATE_OFFHOOK);
                        } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(state)) {
                            setCallState(TelephonyManager.CALL_STATE_IDLE);
                        }
                    }
                };
                IntentFilter filter = new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
                if (Build.VERSION.SDK_INT >= 33) {
                    app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
                } else {
                    app.registerReceiver(receiver, filter);
                }
            } catch (Throwable ignored) {}
            try {
                AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    cachedMode = am.getMode();
                    if (Build.VERSION.SDK_INT >= 31) {
                        am.addOnModeChangedListener(new Executor() {
                            @Override
                            public void execute(Runnable runnable) {
                                new Thread(runnable, "sfhook-mode").start();
                            }
                        }, new AudioManager.OnModeChangedListener() {
                            @Override
                            public void onModeChanged(int mode) {
                                cachedMode = mode;
                            }
                        });
                    }
                }
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private static boolean isCallActive() {
        if (offhook) return true;
        Context ctx = getContext();
        if (ctx != null) {
            try {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    int mode = am.getMode();
                    cachedMode = mode;
                    if (mode == AudioManager.MODE_IN_CALL ||
                        mode == AudioManager.MODE_IN_COMMUNICATION) {
                        return true;
                    }
                }
                TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
                if (tm != null) {
                    return tm.getCallState() == TelephonyManager.CALL_STATE_OFFHOOK;
                }
            } catch (Throwable ignored) {}
        }
        return cachedMode == AudioManager.MODE_IN_CALL ||
               cachedMode == AudioManager.MODE_IN_COMMUNICATION;
    }

    private static void prepareCallState() {
        if (!allowed()) return;
        if (isCallActive() || Looper.myLooper() == Looper.getMainLooper()) return;
        long end = System.currentTimeMillis() + 45000L;
        while (!isCallActive() && System.currentTimeMillis() < end) {
            try {
                Thread.sleep(50L);
            } catch (InterruptedException ignored) {
                return;
            }
        }
    }

    private static boolean shouldForce(Object source) {
        if (!(source instanceof Integer)) {
            return false;
        }
        int s = ((Integer) source).intValue();
        if (!allowed() || s < 0 || s > 10) {
            return false;
        }
        prepareCallState();
        boolean call = isCallActive();
        HookKit.logi("source observed=" + s + " inCall=" + call);
        return call;
    }

    private static void hookSystemProperties() {
        if (sysGet1 == null || sysGet2 == null) return;
        HookKit.Handler handler = new HookKit.Handler() {
            @Override
            public Object invoke(Object[] args, Method backup) throws Throwable {
                Object key = args.length > 0 ? args[0] : null;
                if (key instanceof String && MODEL_KEYS.contains(key) && allowed()) {
                    if (!modelLogged) {
                        modelLogged = true;
                        HookKit.logi("SystemProperties model spoof: " + key);
                    }
                    return "HHT8C";
                }
                return HookKit.proceed(backup, args);
            }
        };
        HookKit.hook(sysGet1, handler);
        HookKit.hook(sysGet2, handler);
    }

    private static void hookMethod(Class<?> clazz, String name, Class<?>[] params, HookKit.Handler handler) {
        try {
            Method m = HookKit.findMethod(clazz, name, params);
            if (m == null) {
                HookKit.loge("method not found: " + clazz.getSimpleName() + "." + name, null);
                return;
            }
            HookKit.hook(m, handler);
        } catch (Throwable t) {
            HookKit.loge("hook " + name + " failed", t);
        }
    }

    private static void hookMediaRecorder() {
        HookKit.Handler audioSourceHandler = new HookKit.Handler() {
            @Override
            public Object invoke(Object[] args, Method backup) throws Throwable {
                if (args.length > 1) {
                    HookKit.logi("setAudioSource observed=" + args[1] + " inCall=" + isCallActive()
                            + " allowed=" + allowed());
                    if (shouldForce(args[1])) {
                        HookKit.logi("setAudioSource forced 4");
                        args[1] = Integer.valueOf(4);
                    }
                }
                return HookKit.proceed(backup, args);
            }
        };
        hookMethod(MediaRecorder.class, "setAudioSource", new Class[]{int.class}, audioSourceHandler);
        hookMethod(MediaRecorder.class, "native_setAudioSource", new Class[]{int.class}, audioSourceHandler);
        hookMethod(MediaRecorder.class, "prepare", new Class[]{}, new HookKit.Handler() {
            @Override
            public Object invoke(Object[] args, Method backup) throws Throwable {
                prepareCallState();
                return HookKit.proceed(backup, args);
            }
        });
        hookMethod(MediaRecorder.class, "start", new Class[]{}, new HookKit.Handler() {
            @Override
            public Object invoke(Object[] args, Method backup) throws Throwable {
                prepareCallState();
                lastStart = System.currentTimeMillis();
                return HookKit.proceed(backup, args);
            }
        });
        HookKit.Handler stopHandler = new HookKit.Handler() {
            @Override
            public Object invoke(Object[] args, Method backup) throws Throwable {
                Object result = HookKit.proceed(backup, args);
                scheduleCleanup();
                return result;
            }
        };
        hookMethod(MediaRecorder.class, "stop", new Class[]{}, stopHandler);
        hookMethod(MediaRecorder.class, "release", new Class[]{}, stopHandler);
        try {
            Class<?> builder = Class.forName("android.media.AudioRecord$Builder");
            hookMethod(builder, "setAudioSource", new Class[]{int.class}, audioSourceHandler);
        } catch (Throwable t) {
            HookKit.loge("hook AudioRecord.Builder failed", t);
        }
    }

    private static void hookAudioRecord() {
        hookMethod(AudioRecord.class, "startRecording", new Class[]{}, new HookKit.Handler() {
            @Override
            public Object invoke(Object[] args, Method backup) throws Throwable {
                prepareCallState();
                lastStart = System.currentTimeMillis();
                return HookKit.proceed(backup, args);
            }
        });
        HookKit.Handler stopHandler = new HookKit.Handler() {
            @Override
            public Object invoke(Object[] args, Method backup) throws Throwable {
                Object result = HookKit.proceed(backup, args);
                scheduleCleanup();
                return result;
            }
        };
        hookMethod(AudioRecord.class, "stop", new Class[]{}, stopHandler);
        hookMethod(AudioRecord.class, "release", new Class[]{}, stopHandler);
    }

    private static void hookWindowManager() {
        try {
            Class<?> wmi = Class.forName("android.view.WindowManagerImpl");
            Method addView = HookKit.findMethod(wmi, "addView",
                    Class.forName("android.view.View"), ViewGroup.LayoutParams.class);
            HookKit.hook(addView, new HookKit.Handler() {
                @Override
                public Object invoke(Object[] args, Method backup) throws Throwable {
                    if (allowed()) {
                        for (int i = 0; i < args.length; i++) {
                            Object a = args[i];
                            if (a instanceof WindowManager.LayoutParams) {
                                int t = ((WindowManager.LayoutParams) a).type;
                                if (t == 2038 || t == 2002 || t == 2003) {
                                    callUi = true;
                                }
                            }
                        }
                    }
                    return HookKit.proceed(backup, args);
                }
            });
        } catch (Throwable t) {
            HookKit.loge("hook WindowManagerImpl failed", t);
        }
    }

    private static void scheduleCleanup() {
        if (!allowed() || cleanupRunning) {
            return;
        }
        cleanupRunning = true;
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(1500L);
                    cleanup();
                    Thread.sleep(2500L);
                    cleanup();
                } catch (Throwable ignored) {
                } finally {
                    cleanupRunning = false;
                }
            }
        }, "sfhook-cleanup");
        thread.setDaemon(true);
        thread.start();
    }

    private static void cleanup() {
        if (!allowed()) {
            return;
        }
        long since = (lastStart > 0L ? lastStart : System.currentTimeMillis()) - 15000L;
        LinkedHashSet<File> dirs = new LinkedHashSet<File>();
        dirs.add(new File("/storage/emulated/0/MIUI/sound_recorder/call_rec"));
        dirs.add(new File("/sdcard/MIUI/sound_recorder/call_rec"));
        try {
            File base = Environment.getExternalStorageDirectory();
            if (base != null) {
                dirs.add(new File(base, "MIUI/sound_recorder/call_rec"));
            }
        } catch (Throwable ignored) {}
        for (File dir : dirs) {
            try {
                File[] files = dir.listFiles();
                if (files == null) {
                    continue;
                }
                for (File f : files) {
                    if (f != null && f.isFile() && f.lastModified() >= since) {
                        try {
                            f.delete();
                        } catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable ignored) {}
        }
    }
}
