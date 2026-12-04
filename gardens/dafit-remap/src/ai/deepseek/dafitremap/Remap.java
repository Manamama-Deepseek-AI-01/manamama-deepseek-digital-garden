package ai.deepseek.dafitremap;

import android.media.AudioManager;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Rewrites what the watch's buttons do, inside the vendor app's own process.
 *
 * The watch is not a HID device: every press is a BLE packet that Da Fit turns
 * into an API call or an SDK listener callback, so those are what get hooked.
 *
 *   arrows   AudioManager.dispatchMediaKeyEvent  -> PageUp/PageDown, or left alone
 *   volume   AudioManager.setStreamVolume        -> adjustStreamVolume (always)
 *   shutter  j0.f.onTakePhoto()                  -> a chosen key
 *   ring     j0.p.onFindPhone()                  -> a chosen key
 *
 * Privilege: none. This process never runs su and never touches /dev/uinput.
 * It talks to "dafitd", a root daemon we control, over 127.0.0.1:5557. The
 * earlier design had the app shell out to su — which meant granting a
 * closed-source vendor app permanent root, and which does not even work here
 * (the app runs in u:r:untrusted_app:s0, where Magisk's su refuses).
 */
public class Remap implements IXposedHookLoadPackage {

    static final String TARGET = "com.crrepa.band.dafit";
    static final String PREFS = "dafitremap";

    static final String KEY_ARROW_MODE = "arrow_mode";      // "page" | "media"
    static final String KEY_CAMERA_ON = "camera_on";
    static final String KEY_CAMERA_KEY = "camera_key";
    static final String KEY_CAMERA_REPLACE = "camera_replace";
    static final String KEY_RING_ON = "ring_on";
    static final String KEY_RING_KEY = "ring_key";
    static final String KEY_RING_REPLACE = "ring_replace";
    static final String KEY_LOG_OPS = "log_ops";

    private static final String MODE_PAGE = "page";
    private static final int PORT = 5557;

    private ClassLoader appLoader;

    private final java.util.Map<String, String> cfg = new java.util.HashMap<>();
    private volatile boolean cfgLoaded;

    private Socket sock;
    private OutputStream sockOut;
    private InputStream sockIn;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET.equals(lpparam.packageName)) {
            return;
        }
        appLoader = lpparam.classLoader;
        XposedBridge.log("DaFitRemap: loading into " + lpparam.packageName
                + " pid=" + android.os.Process.myPid());

        startConfigLoader();

        hookMediaKeys();
        hookVolume();
        hookCamera();
        hookFindPhone();
        hookOperations();
    }

    // ---------------------------------------------------------------- transport

    private synchronized boolean connect() {
        if (sockOut != null) {
            return true;
        }
        try {
            sock = new Socket();
            sock.connect(new InetSocketAddress("127.0.0.1", PORT), 800);
            sock.setTcpNoDelay(true);
            sockOut = sock.getOutputStream();
            sockIn = sock.getInputStream();
            return true;
        } catch (Throwable t) {
            closeSocket();
            return false;
        }
    }

    private synchronized void closeSocket() {
        try {
            if (sock != null) {
                sock.close();
            }
        } catch (Throwable ignored) {
        }
        sock = null;
        sockOut = null;
        sockIn = null;
    }

    /** Fire and forget. Called from the main thread, so it must not block long. */
    private void cmd(String line) {
        try {
            synchronized (this) {
                if (!connect()) {
                    return;
                }
                sockOut.write((line + "\n").getBytes("UTF-8"));
                sockOut.flush();
            }
        } catch (Throwable t) {
            closeSocket();
        }
    }

    /** Ask the daemon for the settings file it can read and we cannot. */
    private synchronized String fetchConfig() {
        try {
            if (!connect()) {
                return null;
            }
            sockOut.write("cfg\n".getBytes("UTF-8"));
            sockOut.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(sockIn, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                if ("--END--".equals(line)) {
                    break;
                }
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            closeSocket();
            return null;
        }
    }

    private void startConfigLoader() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                for (int attempt = 0; attempt < 20 && !cfgLoaded; attempt++) {
                    String xml = fetchConfig();
                    if (xml != null && xml.length() > 0) {
                        cfg.clear();
                        parsePrefsXml(xml);
                        cfgLoaded = true;
                        XposedBridge.log("DaFitRemap: config ready (attempt "
                                + (attempt + 1) + ") arrowMode=" + arrowMode()
                                + " keys=" + cfg.size());
                        return;
                    }
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                XposedBridge.log("DaFitRemap: daemon unreachable; using defaults");
                cfgLoaded = true;
            }
        }, "dafitremap-config");
        t.setDaemon(true);
        t.start();
    }

    private void parsePrefsXml(String xml) {
        java.util.regex.Matcher a = java.util.regex.Pattern.compile(
                "<(\\w+) name=\"([^\"]+)\"\\s*>([^<]*)</").matcher(xml);
        while (a.find()) {
            cfg.put(a.group(2), a.group(3));
        }
        java.util.regex.Matcher b = java.util.regex.Pattern.compile(
                "<(\\w+) name=\"([^\"]+)\"\\s+value=\"([^\"]*)\"").matcher(xml);
        while (b.find()) {
            cfg.put(b.group(2), b.group(3));
        }
    }

    private String arrowMode() {
        String v = cfg.get(KEY_ARROW_MODE);
        return v == null ? MODE_PAGE : v;
    }

    private boolean bool(String key, boolean def) {
        String v = cfg.get(key);
        return v == null ? def : Boolean.parseBoolean(v);
    }

    private int num(String key, int def) {
        String v = cfg.get(key);
        if (v == null) {
            return def;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (Exception e) {
            return def;
        }
    }

    // ---------------------------------------------------------------- hooks

    private void hookMediaKeys() {
        try {
            XposedHelpers.findAndHookMethod(AudioManager.class, "dispatchMediaKeyEvent",
                    KeyEvent.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                KeyEvent ev = (KeyEvent) param.args[0];
                                if (ev == null) {
                                    return;
                                }
                                if (!MODE_PAGE.equals(arrowMode())) {
                                    return;   // default behaviour: let it through
                                }
                                int mapped;
                                switch (ev.getKeyCode()) {
                                    case KeyEvent.KEYCODE_MEDIA_NEXT:
                                        mapped = KeyEvent.KEYCODE_PAGE_DOWN;
                                        break;
                                    case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                                        mapped = KeyEvent.KEYCODE_PAGE_UP;
                                        break;
                                    default:
                                        return;   // play/pause passes through
                                }
                                param.setResult(null);    // do not also skip a track
                                if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                                    XposedBridge.log("DaFitRemap: " + ev.getKeyCode()
                                            + " -> " + mapped);
                                    cmd("key " + mapped);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("DaFitRemap: media hook failed - " + t);
        }
    }

    private void hookVolume() {
        try {
            XposedHelpers.findAndHookMethod(AudioManager.class, "setStreamVolume",
                    int.class, int.class, int.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                AudioManager am = (AudioManager) param.thisObject;
                                int stream = (Integer) param.args[0];
                                int index = (Integer) param.args[1];
                                int flags = (Integer) param.args[2];
                                int current = am.getStreamVolume(stream);
                                if (index == current) {
                                    return;
                                }
                                int direction = index > current
                                        ? AudioManager.ADJUST_RAISE
                                        : AudioManager.ADJUST_LOWER;
                                // the app sends only FLAG_PLAY_SOUND, which changes the
                                // level invisibly; add the on-screen panel
                                am.adjustStreamVolume(stream, direction,
                                        flags | AudioManager.FLAG_SHOW_UI);
                                param.setResult(null);
                                XposedBridge.log("DaFitRemap: volume " + current + " -> "
                                        + index + " via adjustStreamVolume");
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("DaFitRemap: volume hook failed - " + t);
        }
    }

    /**
     * The watch's shutter button: j0.f implements CRPCameraOperationListener.
     *
     * Hooked BEFORE, so the original can be swallowed. Hooking after (the first
     * version) meant Da Fit opened its own camera *and* we sent a key — which is
     * not what "remap the button" means.
     */
    private void hookCamera() {
        try {
            XposedHelpers.findAndHookMethod("j0.f", appLoader, "onTakePhoto",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!bool(KEY_CAMERA_ON, false)) {
                                    return;          // leave Da Fit entirely alone
                                }
                                int key = num(KEY_CAMERA_KEY, KeyEvent.KEYCODE_CAMERA);
                                XposedBridge.log("DaFitRemap: shutter -> key " + key
                                        + (bool(KEY_CAMERA_REPLACE, true) ? " (replacing)" : " (in addition)"));
                                cmd("key " + key);
                                if (bool(KEY_CAMERA_REPLACE, true)) {
                                    param.setResult(null);   // stop Da Fit opening its camera
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
                        }
                    });
            XposedBridge.log("DaFitRemap: camera hook installed (j0.f.onTakePhoto)");
        } catch (Throwable t) {
            XposedBridge.log("DaFitRemap: camera hook failed - " + t);
        }
    }

    private void hookFindPhone() {
        try {
            XposedHelpers.findAndHookMethod("j0.p", appLoader, "onFindPhone",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!bool(KEY_RING_ON, false)) {
                                    return;          // leave Da Fit's ringing alone
                                }
                                int key = num(KEY_RING_KEY, 0);
                                if (key != 0) {
                                    XposedBridge.log("DaFitRemap: find-phone -> key " + key
                                            + (bool(KEY_RING_REPLACE, false) ? " (replacing)" : " (in addition)"));
                                    cmd("key " + key);
                                }
                                if (bool(KEY_RING_REPLACE, false)) {
                                    param.setResult(null);   // stop the phone ringing
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
                        }
                    });
            XposedBridge.log("DaFitRemap: find-phone hook installed (j0.p.onFindPhone)");
        } catch (Throwable t) {
            XposedBridge.log("DaFitRemap: find-phone hook failed - " + t);
        }
    }

    private void hookOperations() {
        try {
            XposedHelpers.findAndHookMethod("j0.q", appLoader, "onOperationChange", int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (bool(KEY_LOG_OPS, false)) {
                                    XposedBridge.log("DaFitRemap: onOperationChange("
                                            + param.args[0] + ")");
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
                        }
                    });
            XposedBridge.log("DaFitRemap: operation hook installed (j0.q.onOperationChange)");
        } catch (Throwable t) {
            XposedBridge.log("DaFitRemap: operation hook failed - " + t);
        }
    }
}
