package ai.deepseek.dafitremap;

import android.media.AudioManager;
import android.view.KeyEvent;

import java.io.OutputStream;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Rewrites the buttons of the Da Fit "Player" screen.
 *
 * The watch is not a HID peripheral: every press travels over the BLE GATT link
 * to com.crrepa.band.dafit, and the app then calls AudioManager itself.
 * So this hooks those AudioManager calls inside the app's own process.
 *
 *   rewind  (KEYCODE_MEDIA_PREVIOUS) -> KEYCODE_PAGE_UP
 *   forward (KEYCODE_MEDIA_NEXT)     -> KEYCODE_PAGE_DOWN
 *   play/pause                       -> untouched
 *
 * Page keys are injected as real input events through a root shell, because a
 * media button would only ever reach the media session, never the focused app.
 *
 * The two volume dots call setStreamVolume(), which this ROM refuses while audio
 * is playing ("do not setStreamVolume in playing", baked into framework.jar).
 * Remapping it to adjustStreamVolume() walks around that guard.
 */
public class Remap implements IXposedHookLoadPackage {

    private static final String TARGET = "com.crrepa.band.dafit";

    private static Process rootShell;
    private static OutputStream rootIn;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!TARGET.equals(lpparam.packageName)) {
            return;
        }
        XposedBridge.log("DaFitRemap: loading into " + lpparam.packageName
                + " pid=" + android.os.Process.myPid());

        hookMediaKeys();
        hookVolume();
    }

    private void hookMediaKeys() {
        try {
            XposedHelpers.findAndHookMethod(
                    AudioManager.class, "dispatchMediaKeyEvent", KeyEvent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                KeyEvent ev = (KeyEvent) param.args[0];
                                if (ev == null) {
                                    return;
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
                                        return; // play/pause and friends pass through
                                }
                                // swallow it: do not also skip a track in the player
                                param.setResult(null);
                                if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                                    XposedBridge.log("DaFitRemap: " + ev.getKeyCode()
                                            + " -> " + mapped);
                                    injectKey(mapped);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(t);
        }
    }

    private void hookVolume() {
        try {
            XposedHelpers.findAndHookMethod(
                    AudioManager.class, "setStreamVolume",
                    int.class, int.class, int.class,
                    new XC_MethodHook() {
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
                                // the app sends only FLAG_PLAY_SOUND (0x4), which changes
                                // the level invisibly; add the on-screen volume panel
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
            XposedBridge.log(t);
        }
    }

    /** Ask the root shell for a real key event. The shell is kept open on purpose. */
    private static synchronized void injectKey(int keycode) {
        try {
            if (rootIn == null) {
                rootShell = Runtime.getRuntime().exec(new String[]{"su"});
                rootIn = rootShell.getOutputStream();
            }
            rootIn.write(("input keyevent " + keycode + "\n").getBytes("UTF-8"));
            rootIn.flush();
        } catch (Throwable t) {
            XposedBridge.log(t);
            rootIn = null;
        }
    }
}
