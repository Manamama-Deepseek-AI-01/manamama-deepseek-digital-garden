package ai.deepseek.dafitremap;

import android.media.AudioManager;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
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
 *   shutter  CRPCameraOperationListener.onTakePhoto   -> a chosen key
 *   ring     CRPFindPhoneListener.onFindPhone         -> a chosen key
 *
 * The two extra buttons are found through the SDK's own listener registration
 * (CRPBleConnection.setXxxListener), because the app's implementing classes are
 * obfuscated and get renamed on every Da Fit update.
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
    static final String KEY_NOTIFY_TERMUX = "notify_termux";
    static final String KEY_NOTIFY_FAIREMAIL = "notify_fairemail";

    private static final String MODE_PAGE = "page";
    private static final int PORT = 5557;
    private static final int CTRL_PORT = 5558;   // loopback control, inside this process

    private ClassLoader appLoader;

    /** The SDK's live BLE connection, captured when the app connects. */
    private static volatile Object bleConn;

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
        hookConnection();
        startControlServer();
        hookNotifyWhitelist();
    }

    // The app's notification settings have a fixed app list plus one all-or-nothing
    // "Others" switch. The mapper n3.c.d(pkg) returns the app's slot code, or 153
    // (which the caller drops) for anything it does not know; it returns the
    // "Others" code 128 only when OTHERS_ENABLE is on. To forward *just* a couple
    // of packages without turning Others on, hand them 128 here. Packages left
    // alone keep their normal mapping, so Messages/calls/others are unaffected.
    // Which packages is chosen by the two switches on the module's settings screen.
    private static final String PKG_TERMUX = "com.termux.api";
    private static final String PKG_FAIREMAIL = "eu.faircode.email";

    private boolean notifyWhitelisted(String pkg) {
        if (PKG_TERMUX.equals(pkg)) {
            return bool(KEY_NOTIFY_TERMUX, true);
        }
        if (PKG_FAIREMAIL.equals(pkg)) {
            return bool(KEY_NOTIFY_FAIREMAIL, true);
        }
        return false;
    }

    private void hookNotifyWhitelist() {
        XC_MethodHook allow = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    Object a = param.args[0];
                    if (!(a instanceof String)) {
                        return;
                    }
                    String pkg = (String) a;
                    if (notifyWhitelisted(pkg)) {
                        param.setResult(Integer.valueOf(128));   // "Others" bucket
                        XposedBridge.log("DaFitRemap: notify whitelist -> " + pkg);
                    }
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        };
        hookKnown("n3.c", "d", new Class<?>[]{String.class}, allow);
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

    // ------------------------------------------------ extra-button hooks
    //
    // Found by interface, never by name. Up to 2.8.1 the app's listeners were
    // the obfuscated classes j0.f / j0.p / j0.q; 2.9.26 renamed them to Du /
    // UN0 / k02, and the next release will rename them again. So the hook now
    // follows the app's own registration call — CRPBleConnection.setXxxListener
    // is SDK API and therefore not obfuscated — and attaches to whatever class
    // the app hands it. The current names are still tried first, so the hook
    // also exists in a build that never calls that setter.

    private final java.util.Set<java.lang.reflect.Method> hookedMethods =
            java.util.Collections.synchronizedSet(
                    new java.util.HashSet<java.lang.reflect.Method>());

    /** Hook one method at most once: two hooks on one callback would send two keys. */
    private void hookMethod(java.lang.reflect.Method m, XC_MethodHook hook) {
        if (m == null || !hookedMethods.add(m)) {
            return;
        }
        XposedBridge.hookMethod(m, hook);
        XposedBridge.log("DaFitRemap: hooked " + m.getDeclaringClass().getName()
                + "." + m.getName());
    }

    /** The method, declared in this class or any superclass. Null if absent. */
    private static java.lang.reflect.Method method(Class<?> c, String name, Class<?>[] types) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                return k.getDeclaredMethod(name, types);
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    /** Hook a method of a class named in this build; quiet if it was renamed away. */
    private void hookKnown(String className, String name, Class<?>[] types, XC_MethodHook hook) {
        try {
            java.lang.reflect.Method m = method(
                    XposedHelpers.findClass(className, appLoader), name, types);
            if (m == null) {
                XposedBridge.log("DaFitRemap: " + className + " has no " + name
                        + " (renamed again?)");
                return;
            }
            hookMethod(m, hook);
        } catch (Throwable t) {
            XposedBridge.log("DaFitRemap: " + className + " missing - " + t);
        }
    }

    /**
     * Follow a listener registration: hook every `setter(iface)` on `owners`,
     * and when the app calls one, hook `callback` on the class it passed in.
     */
    private void followRegistration(String[] owners, String setter, String iface,
                                    final String callback, final Class<?>[] callbackTypes,
                                    final XC_MethodHook hook) {
        for (String owner : owners) {
            try {
                Class<?> ownerClass = XposedHelpers.findClass(owner, appLoader);
                Class<?> ifaceClass = XposedHelpers.findClass(iface, appLoader);
                java.lang.reflect.Method m = method(ownerClass, setter,
                        new Class<?>[]{ifaceClass});
                if (m == null) {
                    continue;
                }
                hookMethod(m, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object listener = param.args[0];
                        if (listener == null) {
                            return;
                        }
                        hookMethod(method(listener.getClass(), callback, callbackTypes), hook);
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log("DaFitRemap: " + owner + "." + setter + " - " + t);
            }
        }
    }

    /**
     * The watch's shutter button: CRPCameraOperationListener.onTakePhoto().
     *
     * Hooked BEFORE, so the original can be swallowed. Hooking after (the first
     * version) meant Da Fit opened its own camera *and* we sent a key — which is
     * not what "remap the button" means.
     */
    private void hookCamera() {
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (!bool(KEY_CAMERA_ON, false)) {
                        if (bool(KEY_LOG_OPS, false)) {
                            XposedBridge.log("DaFitRemap: onTakePhoto (disabled)");
                        }
                        return;          // leave Da Fit entirely alone
                    }
                    int key = num(KEY_CAMERA_KEY, KeyEvent.KEYCODE_CAMERA);
                    boolean replace = bool(KEY_CAMERA_REPLACE, true);
                    XposedBridge.log("DaFitRemap: shutter -> key " + key
                            + (replace ? " (replacing)" : " (in addition)"));
                    cmd("key " + key);
                    if (replace) {
                        param.setResult(null);   // stop Da Fit opening its camera
                    }
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        };
        hookKnown("com.android.mltcode.paycertificationapi.Du", "onTakePhoto",
                new Class<?>[0], hook);
        followRegistration(
                new String[]{"com.crrepa.ble.conn.CRPBleConnection", "com.crrepa.i.a"},
                "setCameraOperationListener",
                "com.crrepa.ble.conn.listener.CRPCameraOperationListener",
                "onTakePhoto", new Class<?>[0], hook);
    }

    /** The watch's find-my-phone button: CRPFindPhoneListener.onFindPhone(). */
    private void hookFindPhone() {
        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                try {
                    if (!bool(KEY_RING_ON, false)) {
                        return;          // leave Da Fit's ringing alone
                    }
                    int key = num(KEY_RING_KEY, 0);
                    boolean replace = bool(KEY_RING_REPLACE, false);
                    if (key != 0) {
                        XposedBridge.log("DaFitRemap: find-phone -> key " + key
                                + (replace ? " (replacing)" : " (in addition)"));
                        cmd("key " + key);
                    }
                    if (replace) {
                        param.setResult(null);   // stop the phone ringing
                    }
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        };
        hookKnown("com.android.mltcode.paycertificationapi.UN0", "onFindPhone",
                new Class<?>[0], hook);
        followRegistration(
                new String[]{"com.crrepa.ble.conn.CRPBleConnection", "com.crrepa.i.a"},
                "setFindPhoneListener",
                "com.crrepa.ble.conn.listener.CRPFindPhoneListener",
                "onFindPhone", new Class<?>[0], hook);
    }

    /** Da Fit's generic button callback: CRPPhoneOperationListener.onOperationChange(int). */
    private void hookOperations() {
        XC_MethodHook hook = new XC_MethodHook() {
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
        };
        hookKnown("com.android.mltcode.paycertificationapi.k02", "onOperationChange",
                new Class<?>[]{int.class}, hook);
        followRegistration(
                new String[]{"com.crrepa.ble.conn.CRPBleConnection", "com.crrepa.i.a"},
                "setPhoneOperationListener",
                "com.crrepa.ble.conn.listener.CRPPhoneOperationListener",
                "onOperationChange", new Class<?>[]{int.class}, hook);
    }

    // ------------------------------------------------ talking TO the watch
    //
    // The SDK can make the band buzz: CRPBleConnection.findDevice() (the app's
    // own "Find device" feature), and the intensity is settable with
    // sendVibrationStrength(CRPVibrationStrength). Both are SDK API, so their
    // names are stable across app updates.
    //
    // The catch: the call needs the *live* connection, which only exists inside
    // this process. So the module opens its own loopback listener and answers
    // one-line commands from the shell:
    //
    //     printf 'find\n'            | nc -w1 127.0.0.1 5558   # buzz
    //     printf 'find strong\n'     | nc -w1 127.0.0.1 5558   # buzz, loud
    //     printf 'strength low\n'    | nc -w1 127.0.0.1 5558   # set intensity
    //     printf 'status\n'          | nc -w1 127.0.0.1 5558
    //
    // No root, no daemon, no su: it runs in the app's own process, with the
    // app's own INTERNET permission.

    private void hookConnection() {
        // Capture the live CRPBleConnection (an interface; the object is an app
        // class) from whatever hands it out. The concrete connect() lives on
        // obfuscated facades, so try each and also the implementation's ctor.
        final XC_MethodHook capture = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object r = param.getResult();
                if (r == null) {
                    r = param.thisObject;   // constructors have no result
                }
                if (r == null) {
                    return;
                }
                try {
                    Class<?> iface = XposedHelpers.findClass(
                            "com.crrepa.ble.conn.CRPBleConnection", appLoader);
                    if (iface.isInstance(r)) {
                        bleConn = r;
                        XposedBridge.log("DaFitRemap: captured connection "
                                + r.getClass().getName());
                    }
                } catch (Throwable t) {
                    XposedBridge.log(t);
                }
            }
        };

        hookKnown("com.crrepa.ble.conn.CRPBleDevice", "connect",
                new Class<?>[0], capture);
        try {
            XposedHelpers.findAndHookConstructor("y9.a", appLoader, capture);
            XposedBridge.log("DaFitRemap: watching y9.a()");
        } catch (Throwable t) {
            XposedBridge.log("DaFitRemap: y9.a ctor - " + t);
        }
        hookKnown("y9.c", "connect", new Class<?>[0], capture);
        hookKnown("h0.c", "b", new Class<?>[0], capture);
        try {
            hookKnown("y9.b", "a",
                    new Class<?>[]{XposedHelpers.findClass("y9.d", appLoader)}, capture);
            hookKnown("h0.x2", "b1",
                    new Class<?>[]{XposedHelpers.findClass("h0.x2", appLoader)}, capture);
        } catch (Throwable t) {
            XposedBridge.log("DaFitRemap: extra captures - " + t);
        }
    }

    /** The live connection: the one we captured, or the app's singleton. */
    private Object getConn() {
        Object c = bleConn;
        if (c != null) {
            return c;
        }
        try {
            // h0.c is obfuscated and version-specific; last-resort fallback only.
            Object holder = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("h0.c", appLoader), "e");
            Object conn = XposedHelpers.callMethod(holder, "b");
            if (conn != null) {
                bleConn = conn;
                return conn;
            }
            return null;
        } catch (Throwable t) {
            XposedBridge.log("DaFitRemap: getConn fallback - " + t);
            return null;
        }
    }

    private String doStrength(String level, Object conn) {
        try {
            Class<?> vs = XposedHelpers.findClass(
                    "com.crrepa.ble.conn.type.CRPVibrationStrength", appLoader);
            Object e = Enum.valueOf((Class) vs, level.toUpperCase());
            XposedHelpers.callMethod(conn, "sendVibrationStrength",
                    new Class<?>[]{vs}, new Object[]{e});
            XposedBridge.log("DaFitRemap: vibration strength " + level.toUpperCase());
            return "ok strength " + level.toLowerCase();
        } catch (Throwable t) {
            XposedBridge.log(t);
            return "err strength: " + t;
        }
    }

    private String doFind(String level) {
        Object conn = getConn();
        if (conn == null) {
            return "err not connected";
        }
        if (level != null) {
            String r = doStrength(level, conn);
            if (r.startsWith("err")) {
                return r;
            }
        }
        try {
            XposedHelpers.callMethod(conn, "findDevice");
            XposedBridge.log("DaFitRemap: findDevice"
                    + (level != null ? " strength=" + level : ""));
            return "ok find" + (level != null ? " " + level.toLowerCase() : "");
        } catch (Throwable t) {
            XposedBridge.log(t);
            return "err find: " + t;
        }
    }

    private static byte[] fromHex(String hex) {
        String h = hex.replaceAll("[^0-9a-fA-F]", "");
        if (h.length() % 2 != 0) {
            throw new IllegalArgumentException("odd hex length");
        }
        byte[] b = new byte[h.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(h.substring(2 * i, 2 * i + 2), 16);
        }
        return b;
    }

    private static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 3);
        for (byte x : b) {
            sb.append(String.format("%02x ", x));
        }
        return sb.toString().trim();
    }

    /** Build the packet the app would build for this opcode, and send it. */
    private String doCmd(String opStr, String hexPayload) {
        Object conn = getConn();
        if (conn == null) {
            return "err not connected";
        }
        try {
            int op = Integer.parseInt(opStr.replace("0x", ""), 16);
            byte[] payload = (hexPayload == null || hexPayload.isEmpty())
                    ? new byte[0] : fromHex(hexPayload);
            Class<?> a2 = XposedHelpers.findClass("u9.a2", appLoader);
            byte[] pkt = (byte[]) XposedHelpers.callStaticMethod(a2, "b",
                    new Class<?>[]{int.class, byte[].class},
                    new Object[]{op, payload});
            XposedHelpers.callMethod(conn, "f",
                    new Class<?>[]{byte[].class}, new Object[]{pkt});
            XposedBridge.log("DaFitRemap: cmd op=0x" + Integer.toHexString(op)
                    + " -> " + toHex(pkt));
            return "ok cmd " + Integer.toHexString(op) + " -> " + toHex(pkt);
        } catch (Throwable t) {
            XposedBridge.log(t);
            return "err cmd: " + t;
        }
    }

    /** Send a hand-built packet verbatim (the caller owns the header). */
    private String doRaw(String hex) {
        Object conn = getConn();
        if (conn == null) {
            return "err not connected";
        }
        try {
            byte[] pkt = fromHex(hex);
            XposedHelpers.callMethod(conn, "f",
                    new Class<?>[]{byte[].class}, new Object[]{pkt});
            XposedBridge.log("DaFitRemap: raw -> " + toHex(pkt));
            return "ok raw " + toHex(pkt);
        } catch (Throwable t) {
            XposedBridge.log(t);
            return "err raw: " + t;
        }
    }

    private String handleCommand(String line) {        String[] a = line.trim().split("\\s+");
        if (a.length == 0 || a[0].isEmpty()) {
            return "err empty";
        }
        String verb = a[0].toLowerCase();
        try {
            if (verb.equals("find") || verb.equals("buzz") || verb.equals("vibrate")) {
                return doFind(a.length > 1 ? a[1] : null);
            }
            if (verb.equals("strength")) {
                if (a.length < 2) {
                    return "err strength needs low|medium|strong";
                }
                Object conn = getConn();
                if (conn == null) {
                    return "err not connected";
                }
                return doStrength(a[1], conn);
            }
            if (verb.equals("status")) {
                return "conn=" + (getConn() != null)
                        + " pid=" + android.os.Process.myPid();
            }
            if (verb.equals("bound")) {
                Object conn = getConn();
                if (conn == null) {
                    return "err not connected";
                }
                XposedHelpers.callMethod(conn, "sendBoundVibration");
                return "ok bound";
            }
            if (verb.equals("cmd")) {
                // cmd <opcode> [hex payload]  — build a packet with the app's own
                // builder and send it. For probing opcodes the SDK does not expose.
                if (a.length < 2) {
                    return "err cmd needs an opcode";
                }
                return doCmd(a[1], a.length > 2 ? a[2] : null);
            }
            if (verb.equals("raw")) {
                // raw <hex bytes> — send a hand-built packet, header included.
                if (a.length < 2) {
                    return "err raw needs hex bytes";
                }
                return doRaw(a[1]);
            }
            return "err unknown " + verb;
        } catch (Throwable t) {
            XposedBridge.log(t);
            return "err " + t;
        }
    }

    private void serveControl(Socket c) {
        try {
            c.setSoTimeout(3000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), "UTF-8"));
            OutputStream out = c.getOutputStream();
            String line;
            while ((line = in.readLine()) != null) {
                out.write((handleCommand(line) + "\n").getBytes("UTF-8"));
                out.flush();
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void startControlServer() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ServerSocket ss = new ServerSocket(CTRL_PORT, 4,
                            InetAddress.getByName("127.0.0.1"));
                    XposedBridge.log("DaFitRemap: control listening on 127.0.0.1:"
                            + CTRL_PORT);
                    while (true) {
                        final Socket c = ss.accept();
                        Thread h = new Thread(new Runnable() {
                            @Override
                            public void run() {
                                serveControl(c);
                            }
                        }, "dafitremap-ctl-client");
                        h.setDaemon(true);
                        h.start();
                    }
                } catch (Throwable e) {
                    XposedBridge.log("DaFitRemap: control server - " + e);
                }
            }
        }, "dafitremap-ctl");
        t.setDaemon(true);
        t.start();
    }
}
