package com.xhr.micrelay;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Properties;

public final class RelayService {
    private static final String TAG = "SfMicRelay";

    private final Context ctx;
    private final String moduleDir;
    private final String dataDir;

    private final int callSource;
    private final int captureRate;
    private final int mixRate;
    private final int[] injectSources;
    private final String captureChannels;
    private final int[] targetUids;
    private final int[] excludeUids;
    private final boolean debugWav;
    private final boolean testTone;
    private final String modeName;

    private final ArrayDeque<short[]> injectQueue = new ArrayDeque<short[]>();
    private volatile boolean running = true;
    private volatile Object policyRef;
    private volatile Object mixRef;
    private AudioRecord activeRecord;
    private int callIndex = 0;
    private final TelephonyManager telephony;
    private int lastCallState = -1;
    private String bootId = "";
    private boolean fgTriggeredForBoot = false;
    private boolean fgVerifyPending = false;

    public RelayService(Context ctx, String moduleDir, String dataDir) {
        this.ctx = ctx;
        this.moduleDir = moduleDir;
        this.dataDir = dataDir;
        TelephonyManager tm = null;
        try {
            tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
        } catch (Throwable ignored) {}
        this.telephony = tm;

        Properties p = new Properties();
        File cfg = new File(dataDir, "config.properties");
        try {
            if (cfg.isFile()) {
                FileInputStream in = new FileInputStream(cfg);
                try {
                    p.load(in);
                } finally {
                    in.close();
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "load config failed", t);
        }
        this.callSource = parseInt(p.getProperty("call_source", String.valueOf(MediaRecorder.AudioSource.VOICE_CALL)), MediaRecorder.AudioSource.VOICE_CALL);
        this.captureRate = parseInt(p.getProperty("capture_rate", "16000"), 16000);
        this.mixRate = parseInt(p.getProperty("mix_rate", "48000"), 48000);
        this.injectSources = parseList(p.getProperty("inject_sources", "4"));
        this.captureChannels = normalizeChannels(p.getProperty("capture_channels", "auto"));
        int[] configuredUids = parseList(p.getProperty("target_uids", ""));
        java.util.LinkedHashSet<Integer> uidSet = new java.util.LinkedHashSet<Integer>();
        for (int u : configuredUids) uidSet.add(u);
        int autoUid = resolvePackageUid("com.sgs.next");
        if (autoUid > 0) uidSet.add(autoUid);
        String[] extraPkgs = new String[] {
            "com.android.soundrecorder", "com.miui.soundrecorder",
            "com.android.incallui", "com.android.phone"
        };
        for (String pkg : extraPkgs) {
            int uid = resolvePackageUid(pkg);
            if (uid > 0) uidSet.add(uid);
        }
        int[] merged = new int[uidSet.size()];
        int idx = 0;
        for (Integer u : uidSet) merged[idx++] = u.intValue();
        this.targetUids = merged;
        java.util.LinkedHashSet<Integer> excludeSet = new java.util.LinkedHashSet<Integer>();
        for (int u : parseList(p.getProperty("exclude_uids", "0"))) excludeSet.add(u);
        int wechatUid = resolvePackageUid("com.tencent.mm");
        if (wechatUid > 0) excludeSet.add(wechatUid);
        int[] excludeMerged = new int[excludeSet.size()];
        int eidx = 0;
        for (Integer u : excludeSet) excludeMerged[eidx++] = u.intValue();
        this.excludeUids = excludeMerged;
        this.debugWav = "1".equals(p.getProperty("debug_wav", "0"));
        this.testTone = "1".equals(p.getProperty("test_tone", "0"));
        this.modeName = p.getProperty("mode", "relay").trim();
    }

    private int resolvePackageUid(String pkg) {
        try {
            int uid = ctx.getPackageManager().getPackageUid(pkg, 0);
            if (uid > 0) {
                String ver = "";
                try {
                    PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg, 0);
                    ver = " version=" + pi.versionName + "(" + pi.versionCode + ")";
                } catch (Throwable ignored) {}
                logEvent("pkg " + pkg + " uid=" + uid + ver);
                return uid;
            }
            logEvent("pkg " + pkg + " not installed");
        } catch (Throwable t) {
            logEvent("pkg " + pkg + " resolve failed: " + t);
        }
        return 0;
    }

    private String readSmallFile(String path) {
        try {
            File f = new File(path);
            if (!f.isFile()) return "";
            FileInputStream in = new FileInputStream(f);
            try {
                byte[] b = new byte[256];
                int n = in.read(b);
                return new String(b, 0, Math.max(0, n), "UTF-8").trim();
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return "";
        }
    }

    private String execRead(String... cmd) {
        try {
            Process p = Runtime.getRuntime().exec(cmd);
            java.io.InputStream in = p.getInputStream();
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[1024];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            p.waitFor();
            return new String(out.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    private void initBootForegroundMarker() {
        bootId = readSmallFile("/proc/sys/kernel/random/boot_id");
        String marker = readSmallFile(new File(dataDir, "fg_boot_id").getAbsolutePath());
        fgTriggeredForBoot = bootId.length() > 0 && bootId.equals(marker);
        logEvent("boot=" + bootId + " fgMarker=" + fgTriggeredForBoot);
    }

    private void prestartRecordingService() {
        logEvent("prestarting RecordingCallService via root for WIU");
        new Thread(new Runnable() {
            @Override
            public void run() {
                execRead("/system/bin/am", "start-foreground-service",
                        "-n", "com.sgs.next/.pd.service.record.RecordingCallService", "--user", "0");
                logEvent("am start-foreground-service returned");
            }
        }, "sfmic-fg").start();
    }

    private void writeBootForegroundMarker() {
        try {
            File f = new File(dataDir, "fg_boot_id");
            FileOutputStream out = new FileOutputStream(f, false);
            try {
                out.write(bootId.getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Throwable ignored) {}
    }

    private void verifyForegroundAllowance() {
        try {
            String dump = execRead("/system/bin/dumpsys", "activity", "services", "com.sgs.next");
            boolean ok = dump.contains("RecordingCallService")
                    && (dump.contains("mAllowWiu_noBinding=PROC_STATE_TOP")
                        || dump.contains("mAllowWiu_noBinding=SYSTEM_UID"));
            logEvent("fg verify ok=" + ok);
            if (!ok) {
                File f = new File(dataDir, "fg_boot_id");
                if (f.exists()) f.delete();
                fgTriggeredForBoot = false;
            }
        } catch (Throwable ignored) {}
    }

    public void start() {
        try {
            new File(dataDir).mkdirs();
        } catch (Throwable ignored) {}
        logEvent("device model=" + Build.MODEL + " android=" + Build.VERSION.RELEASE + " sdk=" + Build.VERSION.SDK_INT);
        logEvent("relay mode=" + modeName + " inject_sources=" + listText(injectSources) + " target_uids=" + listText(targetUids));
        initBootForegroundMarker();
        Thread capture = new Thread(new Runnable() {
            @Override
            public void run() {
                captureLoop();
            }
        }, "sfmic-capture");
        capture.setDaemon(false);
        capture.start();

        Thread inject = new Thread(new Runnable() {
            @Override
            public void run() {
                injectLoop();
            }
        }, "sfmic-inject");
        inject.setDaemon(false);
        inject.start();

        Thread licenseWatch = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    sleepQuiet(15000L);
                    if (!running) return;
                    if (!relayAuthorized()) {
                        logEvent("license invalid, stopping relay");
                        stopRelay();
                        return;
                    }
                }
            }
        }, "sfmic-license");
        licenseWatch.setDaemon(true);
        licenseWatch.start();
    }

    private boolean relayAuthorized() {
        try {
            String licensed = execRead("/system/bin/getprop", "persist.sfhook.licensed").trim();
            String enabled = execRead("/system/bin/getprop", "persist.sfhook.enabled").trim();
            if (!"1".equals(licensed) || !"1".equals(enabled)) return false;
            String text = readText(new File("/data/adb/sfhook/license.receipt"));
            if (text.isEmpty()) return false;
            long expire = -1L;
            for (String line : text.split("\n")) {
                if (line.startsWith("expire=")) {
                    try { expire = Long.parseLong(line.substring(7).trim()); } catch (Throwable ignored) {}
                    break;
                }
            }
            if (expire <= 0L) return false;
            if (expire != Long.MAX_VALUE && System.currentTimeMillis() > expire) return false;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void stopRelay() {
        running = false;
        closeRecord();
        try { Thread.sleep(200L); } catch (Throwable ignored) {}
        System.exit(0);
    }

    private void injectLoop() {
        AudioTrack track = null;
        while (running) {
            try {
                if (track == null) {
                    track = registerPolicyAndCreateTrack();
                    if (track == null) {
                        sleepQuiet(5000L);
                        continue;
                    }
                    Log.i(TAG, "audio policy registered, inject sources=" + listText(injectSources));
                }
                injectAudio(track);
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                Log.e(TAG, "inject loop error: " + cause, cause);
                System.out.println("inject loop error: " + cause);
                try {
                    if (track != null) track.release();
                } catch (Throwable ignored) {}
                track = null;
                policyRef = null;
                mixRef = null;
                sleepQuiet(3000L);
            }
        }
    }

    private void setModuleStatus(String status) {
        try {
            File prop = new File(moduleDir, "module.prop");
            if (!prop.isFile()) return;
            String text = readText(prop);
            StringBuilder sb = new StringBuilder();
            boolean replaced = false;
            for (String line : text.split("\n")) {
                if (line.startsWith("description=")) {
                    sb.append("description=").append(status).append('\n');
                    replaced = true;
                } else if (!line.isEmpty()) {
                    sb.append(line).append('\n');
                }
            }
            if (!replaced) sb.append("description=").append(status).append('\n');
            File tmp = new File(moduleDir, "module.prop.tmp");
            FileOutputStream out = new FileOutputStream(tmp, false);
            try {
                out.write(sb.toString().getBytes("UTF-8"));
            } finally {
                out.close();
            }
            tmp.renameTo(prop);
        } catch (Throwable t) {
            Log.e(TAG, "set module status failed", t);
        }
    }

    private void logEvent(String msg) {
        try {
            Log.i(TAG, "event " + msg);
        } catch (Throwable ignored) {}
        try {
            File f = new File(dataDir, "service.log");
            FileOutputStream out = new FileOutputStream(f, true);
            try {
                out.write((System.currentTimeMillis() + " " + msg + "\n").getBytes("UTF-8"));
            } finally {
                out.close();
            }
        } catch (Throwable ignored) {}
    }

    private AudioTrack registerPolicyAndCreateTrack() throws Exception {
        Class<?> ruleCls = Class.forName("android.media.audiopolicy.AudioMixingRule");
        Class<?> ruleBuilderCls = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
        Object ruleBuilder = ruleBuilderCls.getDeclaredConstructor().newInstance();
        Method addMixRule = ruleBuilderCls.getMethod("addMixRule", int.class, Object.class);
        int ruleCapturePreset = ruleCls.getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null);

        for (int source : injectSources) {
            Object attr = buildCaptureAttributes(source);
            addMixRule.invoke(ruleBuilder, ruleCapturePreset, attr);
        }
        logEvent("policy rule=capture " + listText(injectSources) + " (targetUids=" + listText(targetUids) + ")");
        if (excludeUids.length > 0) {
            try {
                int ruleMatchUid = ruleCls.getField("RULE_MATCH_UID").getInt(null);
                Method exclude = ruleBuilderCls.getMethod("excludeMixRule", int.class, Object.class);
                for (int uid : excludeUids) {
                    exclude.invoke(ruleBuilder, ruleMatchUid, Integer.valueOf(uid));
                }
                logEvent("exclude uid ok " + listText(excludeUids));
            } catch (Throwable t) {
                Log.e(TAG, "exclude uid rule failed", t);
                logEvent("exclude uid failed: " + t);
            }
        }
        try {
            int role = ruleCls.getField("MIX_ROLE_INJECTOR").getInt(null);
            Method setRole = ruleBuilderCls.getMethod("setTargetMixRole", int.class);
            setRole.invoke(ruleBuilder, role);
            logEvent("mix role=INJECTOR");
        } catch (Throwable t) {
            Log.i(TAG, "MIX_ROLE_INJECTOR unavailable: " + t);
            logEvent("mix role=INJECTOR unavailable: " + t);
        }
        Object rule = ruleBuilderCls.getMethod("build").invoke(ruleBuilder);

        Class<?> mixCls = Class.forName("android.media.audiopolicy.AudioMix");
        Class<?> mixBuilderCls = Class.forName("android.media.audiopolicy.AudioMix$Builder");
        Object mixBuilder = mixBuilderCls.getConstructor(ruleCls).newInstance(rule);
        AudioFormat fmt = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(mixRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build();
        mixBuilderCls.getMethod("setFormat", AudioFormat.class).invoke(mixBuilder, fmt);
        int loopBack = mixCls.getField("ROUTE_FLAG_LOOP_BACK").getInt(null);
        mixBuilderCls.getMethod("setRouteFlags", int.class).invoke(mixBuilder, loopBack);
        Object mix = mixBuilderCls.getMethod("build").invoke(mixBuilder);

        Class<?> policyCls = Class.forName("android.media.audiopolicy.AudioPolicy");
        Class<?> policyBuilderCls = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
        Object policyBuilder = policyBuilderCls.getConstructor(Context.class).newInstance(ctx);
        policyBuilderCls.getMethod("addMix", mixCls).invoke(policyBuilder, mix);
        Object policy = policyBuilderCls.getMethod("build").invoke(policyBuilder);

        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) throw new IllegalStateException("AudioManager null");
        Object ret;
        try {
            Method reg = AudioManager.class.getDeclaredMethod("registerAudioPolicy", policyCls);
            reg.setAccessible(true);
            ret = reg.invoke(am, policy);
            logEvent("register via registerAudioPolicy");
        } catch (NoSuchMethodException nsme) {
            Method reg = AudioManager.class.getDeclaredMethod("registerAudioPolicyStatic", policyCls);
            reg.setAccessible(true);
            ret = reg.invoke(null, policy);
            logEvent("register via registerAudioPolicyStatic");
        }
        if (ret instanceof Integer && ((Integer) ret).intValue() != 0) {
            throw new IllegalStateException("registerAudioPolicy returned " + ret);
        }
        Log.i(TAG, "registerAudioPolicy result=" + ret);

        Method createTrack = policyCls.getDeclaredMethod("createAudioTrackSource", mixCls);
        createTrack.setAccessible(true);
        Object trackObj = createTrack.invoke(policy, mix);
        if (!(trackObj instanceof AudioTrack)) {
            throw new IllegalStateException("createAudioTrackSource returned " + trackObj);
        }
        policyRef = policy;
        mixRef = mix;
        AudioTrack track = (AudioTrack) trackObj;
        Log.i(TAG, "inject track state=" + track.getState() + " rate=" + track.getSampleRate() + " ch=" + track.getChannelCount());
        setModuleStatus("relay".equalsIgnoreCase(modeName) ? "[中继模式]" : "[未启用]");
        return track;
    }

    private Object buildCaptureAttributes(int source) throws Exception {
        Class<?> abCls = Class.forName("android.media.AudioAttributes$Builder");
        Object ab = abCls.getDeclaredConstructor().newInstance();
        Method m = abCls.getDeclaredMethod("setCapturePreset", int.class);
        m.setAccessible(true);
        m.invoke(ab, source);
        Method build = abCls.getMethod("build");
        build.setAccessible(true);
        return build.invoke(ab);
    }

    private void injectAudio(AudioTrack track) {
        int frames = Math.max(64, mixRate / 100);
        int chunkSamples = frames * 2;
        if (chunkSamples <= 0) return;
        short[] silence = new short[chunkSamples];
        short[] chunk = new short[chunkSamples];
        track.play();
        logEvent("inject start state=" + track.getState() + " playState=" + track.getPlayState());
        int idleLog = 0;
        while (running) {
            short[] data = null;
            synchronized (injectQueue) {
                data = injectQueue.pollFirst();
            }
            if (data == null) {
                idleLog++;
                if (idleLog == 20) logEvent("inject idle -> silence");
                track.write(silence, 0, silence.length, AudioTrack.WRITE_BLOCKING);
                continue;
            }
            if (idleLog > 20) {
                try {
                    track.pause();
                    track.flush();
                    track.play();
                    logEvent("inject flush at call start idleTicks=" + idleLog + " state=" + track.getState() + " playState=" + track.getPlayState());
                } catch (Throwable t) {
                    logEvent("inject flush failed: " + t);
                }
            }
            if (idleLog > 20) {
                logEvent("inject data resumed ticks=" + idleLog + " samples=" + data.length);
            }
            idleLog = 0;
            int off = 0;
            while (off < data.length && running) {
                int len = Math.min(chunkSamples, data.length - off);
                System.arraycopy(data, off, chunk, 0, len);
                if (len < chunkSamples) {
                    java.util.Arrays.fill(chunk, len, chunkSamples, (short) 0);
                }
                int w = track.write(chunk, 0, chunkSamples, AudioTrack.WRITE_BLOCKING);
                if (w < 0) {
                    logEvent("inject write error=" + w + " state=" + track.getState() + " playState=" + track.getPlayState());
                    sleepQuiet(50);
                }
                off += len;
            }
        }
    }

    private void captureLoop() {
        while (running) {
            int callState = TelephonyManager.CALL_STATE_IDLE;
            try {
                if (telephony != null) callState = telephony.getCallState();
            } catch (Throwable ignored) {}
            if (callState != lastCallState) {
                logEvent("callState " + lastCallState + " -> " + callState);
                lastCallState = callState;
            }
            if (Build.VERSION.SDK_INT >= 34 && callState != TelephonyManager.CALL_STATE_IDLE
                    && !fgTriggeredForBoot) {
                fgTriggeredForBoot = true;
                writeBootForegroundMarker();
                prestartRecordingService();
            }
            if (!isCallActive()) {
                closeRecord();
                if (testTone) {
                    feedTestTone();
                    sleepQuiet(100L);
                } else {
                    sleepQuiet(200L);
                }
                continue;
            }
            CaptureSession session = openCapture(callSource);
            if (session == null) {
                sleepQuiet(1000L);
                continue;
            }
            AudioRecord rec = session.record;
            activeRecord = rec;
            logEvent("capture start source=" + callSource + " rate=" + captureRate
                    + " channels=" + session.channelCount + " probe=" + session.probeResult);
            if (Build.VERSION.SDK_INT >= 34 && !fgVerifyPending) {
                fgVerifyPending = true;
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        sleepQuiet(800L);
                        verifyForegroundAllowance();
                        fgVerifyPending = false;
                    }
                }, "sfmic-fg-verify").start();
            }
            WavWriter wav = null;
            if (debugWav) {
                try {
                    callIndex++;
                    File wf = new File(dataDir, "call-" + System.currentTimeMillis()
                            + (session.channelCount == 2 ? "-st.wav" : "-mo.wav"));
                    wav = new WavWriter(wf, captureRate, session.channelCount);
                    Log.i(TAG, "capture wav=" + wf.getAbsolutePath());
                } catch (Throwable t) {
                    Log.e(TAG, "wav open failed", t);
                }
            }
            try {
                rec.startRecording();
                int min = Math.max(1600, captureRate / 10);
                short[] buf = new short[min * session.channelCount];
                long rmsFrames = 0;
                double rmsSum = 0.0;
                boolean silentDetected = false;
                while (running && isCallActive()) {
                    int n = rec.read(buf, 0, buf.length);
                    if (n > 0) {
                        if (session.channelCount == 2) {
                            short[] mono = deinterleaveAverage(buf, n);
                            if (wav != null) wav.write(buf, n);
                            enqueueMono(mono, n / 2);
                        } else {
                            enqueueMono(buf, n);
                            if (wav != null) wav.write(buf, n);
                        }
                        if (!session.silenceChecked && rmsFrames < captureRate) {
                            int samples = session.channelCount == 2 ? n / 2 : n;
                            int step = session.channelCount == 2 ? 2 : 1;
                            for (int i = 0; i < n; i += step) {
                                rmsSum += (double) buf[i] * buf[i];
                            }
                            rmsFrames += samples;
                            if (rmsFrames >= captureRate) {
                                double rms = Math.sqrt(rmsSum / Math.max(1, rmsFrames));
                                logEvent("capture probe rms=" + String.format("%.1f", rms)
                                        + " channels=" + session.channelCount);
                                session.silenceChecked = true;
                                if (rms < 20.0 && session.canFallback) {
                                    session.needRetryMono = true;
                                    silentDetected = true;
                                }
                            }
                        }
                        if (silentDetected) break;
                    } else if (n < 0) {
                        Log.e(TAG, "AudioRecord.read error=" + n);
                        logEvent("capture read error=" + n);
                        break;
                    }
                }
            } catch (Throwable t) {
                Log.e(TAG, "capture error", t);
            } finally {
                try {
                    rec.stop();
                } catch (Throwable ignored) {}
                try {
                    rec.release();
                } catch (Throwable ignored) {}
                activeRecord = null;
                logEvent("capture stop channels=" + session.channelCount);
                if (wav != null) {
                    try {
                        wav.close();
                    } catch (Throwable ignored) {}
                }
            }
            if (session.needRetryMono) {
                logEvent("capture stereo silent, retry mono");
                AudioRecord rec2 = openRecord(callSource, AudioFormat.CHANNEL_IN_MONO);
                if (rec2 != null) {
                    activeRecord = rec2;
                    WavWriter wav2 = null;
                    if (debugWav) {
                        try {
                            File wf2 = new File(dataDir, "call-" + System.currentTimeMillis() + "-mo.wav");
                            wav2 = new WavWriter(wf2, captureRate, 1);
                        } catch (Throwable t) {
                            Log.e(TAG, "wav open failed", t);
                        }
                    }
                    runMonoCapture(rec2, wav2);
                    try {
                        rec2.stop();
                    } catch (Throwable ignored) {}
                    try {
                        rec2.release();
                    } catch (Throwable ignored) {}
                    activeRecord = null;
                    if (wav2 != null) {
                        try {
                            wav2.close();
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
    }

    @SuppressWarnings("deprecation")
    private CaptureSession openCapture(int source) {
        if ("mono".equals(captureChannels)) {
            AudioRecord rec = openRecord(source, AudioFormat.CHANNEL_IN_MONO);
            return rec == null ? null : new CaptureSession(rec, 1, false, "mono");
        }
        if ("stereo".equals(captureChannels)) {
            AudioRecord rec = openRecord(source, AudioFormat.CHANNEL_IN_STEREO);
            return rec == null ? null : new CaptureSession(rec, 2, false, "stereo");
        }
        AudioRecord st = openRecord(source, AudioFormat.CHANNEL_IN_STEREO);
        if (st != null) {
            return new CaptureSession(st, 2, true, "auto-stereo");
        }
        AudioRecord mo = openRecord(source, AudioFormat.CHANNEL_IN_MONO);
        if (mo != null) {
            return new CaptureSession(mo, 1, false, "auto-mono-fallback");
        }
        return null;
    }

    private void runMonoCapture(AudioRecord rec, WavWriter wav) {
        try {
            rec.startRecording();
            int min = Math.max(1600, captureRate / 10);
            short[] buf = new short[min];
            while (running && isCallActive()) {
                int n = rec.read(buf, 0, buf.length);
                if (n > 0) {
                    enqueueMono(buf, n);
                    if (wav != null) wav.write(buf, n);
                } else if (n < 0) {
                    Log.e(TAG, "AudioRecord.read error=" + n);
                    logEvent("capture read error=" + n);
                    break;
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "capture error", t);
        }
    }

    private static short[] deinterleaveAverage(short[] interleaved, int count) {
        int frames = count / 2;
        short[] mono = new short[frames];
        for (int i = 0; i < frames; i++) {
            mono[i] = (short) ((interleaved[i * 2] + interleaved[i * 2 + 1]) >> 1);
        }
        return mono;
    }

    private static String normalizeChannels(String v) {
        String s = v == null ? "auto" : v.trim().toLowerCase();
        return ("mono".equals(s) || "stereo".equals(s)) ? s : "auto";
    }

    private static final class CaptureSession {
        final AudioRecord record;
        final int channelCount;
        final boolean canFallback;
        boolean silenceChecked;
        final String probeResult;
        boolean needRetryMono;

        CaptureSession(AudioRecord record, int channelCount, boolean canFallback, String probeResult) {
            this.record = record;
            this.channelCount = channelCount;
            this.canFallback = canFallback;
            this.probeResult = probeResult;
        }
    }

    @SuppressWarnings("deprecation")
    private AudioRecord openRecord(int source, int channelMask) {
        try {
            int min = AudioRecord.getMinBufferSize(captureRate, channelMask, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) min = captureRate * 2 / 5;
            int bufSize = Math.max(min, captureRate * 2 / 5);
            AudioRecord rec = new AudioRecord(source, captureRate, channelMask,
                    AudioFormat.ENCODING_PCM_16BIT, bufSize);
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord init failed source=" + source + " mask=" + channelMask + " rate=" + captureRate + " state=" + rec.getState());
                logEvent("capture init failed source=" + source + " mask=" + channelMask);
                rec.release();
                return null;
            }
            Log.i(TAG, "AudioRecord started source=" + source + " mask=" + channelMask + " rate=" + captureRate);
            return rec;
        } catch (Throwable t) {
            Log.e(TAG, "AudioRecord open failed source=" + source + " mask=" + channelMask, t);
            System.out.println("AudioRecord open failed: " + t);
            return null;
        }
    }

    private void closeRecord() {
        AudioRecord rec = activeRecord;
        if (rec != null) {
            activeRecord = null;
            try {
                rec.stop();
            } catch (Throwable ignored) {}
            try {
                rec.release();
            } catch (Throwable ignored) {}
        }
    }

    private boolean isCallActive() {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            int mode = am.getMode();
            if (mode != AudioManager.MODE_IN_CALL) return false;
            if (telephony != null) {
                int state = telephony.getCallState();
                if (state == TelephonyManager.CALL_STATE_IDLE) return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void feedTestTone() {
        int frames = captureRate / 10;
        short[] buf = new short[frames];
        double phase = (System.currentTimeMillis() % 1000L) * 0.0;
        for (int i = 0; i < frames; i++) {
            double t = i / (double) captureRate;
            buf[i] = (short) (Math.sin(2.0 * Math.PI * 440.0 * t) * 8000.0);
        }
        enqueueMono(buf, frames);
    }

    private void enqueueMono(short[] mono, int count) {
        int outFrames = (int) (((long) count * mixRate) / captureRate);
        if (outFrames <= 0) return;
        short[] out = new short[outFrames * 2];
        for (int i = 0; i < outFrames; i++) {
            double pos = (double) i * captureRate / mixRate;
            int i0 = (int) pos;
            if (i0 >= count) i0 = count - 1;
            int i1 = i0 + 1 < count ? i0 + 1 : i0;
            double frac = pos - i0;
            int v = (int) ((1.0 - frac) * mono[i0] + frac * mono[i1]);
            if (v > 32767) v = 32767;
            if (v < -32768) v = -32768;
            out[i * 2] = (short) v;
            out[i * 2 + 1] = (short) v;
        }
        synchronized (injectQueue) {
            if (injectQueue.size() > 40) injectQueue.pollFirst();
            injectQueue.addLast(out);
        }
    }

    private static String readText(File file) {
        try {
            if (!file.isFile()) return "";
            FileInputStream in = new FileInputStream(file);
            try {
                byte[] data = new byte[(int) file.length()];
                int n = in.read(data);
                return new String(data, 0, Math.max(0, n), "UTF-8");
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return "";
        }
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static int[] parseList(String s) {
        if (s == null) return new int[0];
        String[] parts = s.split(",");
        ArrayList<Integer> vals = new ArrayList<Integer>();
        for (String p : parts) {
            p = p.trim();
            if (p.isEmpty()) continue;
            try {
                vals.add(Integer.valueOf(Integer.parseInt(p)));
            } catch (Throwable ignored) {}
        }
        int[] out = new int[vals.size()];
        for (int i = 0; i < out.length; i++) out[i] = vals.get(i).intValue();
        return out;
    }

    private static String listText(int[] vals) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < vals.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(vals[i]);
        }
        return sb.toString();
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {}
    }

    private static final class WavWriter {
        private final RandomAccessFile raf;
        private final int rate;
        private final int channels;
        private long dataLen;

        WavWriter(File file, int sampleRate, int channelCount) throws Exception {
            raf = new RandomAccessFile(file, "rw");
            raf.setLength(0);
            rate = sampleRate;
            channels = channelCount < 1 ? 1 : channelCount;
            writeHeader(0);
        }

        void write(short[] pcm, int count) throws Exception {
            byte[] b = new byte[count * 2];
            for (int i = 0; i < count; i++) {
                int v = pcm[i];
                b[i * 2] = (byte) (v & 0xff);
                b[i * 2 + 1] = (byte) ((v >> 8) & 0xff);
            }
            raf.write(b);
            dataLen += b.length;
        }

        void close() throws Exception {
            raf.seek(0);
            writeHeader(dataLen);
            raf.close();
        }

        private void writeHeader(long len) throws Exception {
            byte[] h = new byte[44];
            putAscii(h, 0, "RIFF");
            putInt(h, 4, (int) (36 + len));
            putAscii(h, 8, "WAVE");
            putAscii(h, 12, "fmt ");
            putInt(h, 16, 16);
            putShort(h, 20, (short) 1);
            putShort(h, 22, (short) channels);
            putInt(h, 24, rate);
            putInt(h, 28, rate * channels * 2);
            putShort(h, 32, (short) (channels * 2));
            putShort(h, 34, (short) 16);
            putAscii(h, 36, "data");
            putInt(h, 40, (int) len);
            raf.write(h);
        }

        private static void putAscii(byte[] b, int off, String s) {
            for (int i = 0; i < s.length(); i++) b[off + i] = (byte) s.charAt(i);
        }

        private static void putInt(byte[] b, int off, int v) {
            b[off] = (byte) (v & 0xff);
            b[off + 1] = (byte) ((v >> 8) & 0xff);
            b[off + 2] = (byte) ((v >> 16) & 0xff);
            b[off + 3] = (byte) ((v >> 24) & 0xff);
        }

        private static void putShort(byte[] b, int off, short v) {
            b[off] = (byte) (v & 0xff);
            b[off + 1] = (byte) ((v >> 8) & 0xff);
        }
    }
}
