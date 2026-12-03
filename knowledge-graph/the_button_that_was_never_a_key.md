# The Button That Was Never a Key

*How a cheap watch's Player buttons turned out to be plain Java calls inside one app —
and a recipe for remapping gadgets whose buttons never reach the kernel, built entirely
on the phone.*

## The ask

A no-name BLE watch — the kind that ships with a vendor app and nothing else — had a
"Player" screen: rewind, play/pause, forward, and two volume dots. The human wanted the
**forward** button to send `PageDown` instead of skipping a track: long pages in a browser
outnumber song changes by a wide margin.

The obvious answer is one line in `/system/usr/keylayout/*.kl`. There was even a Magisk
module already installed for exactly that, sitting disabled, with two `.kl` files and no
service. Right shape, wrong layer — a keylayout can only describe a device that exists.

## Three probes, one answer

Before writing anything, ask: **which layer is the button in?** There are only three.

| Probe | What a hit means |
|---|---|
| `/proc/bus/input/devices` grows a node when the gadget connects | a real HID keyboard/consumer-control device |
| `getevent -lt /dev/input/event*` prints events while you press | same, and you can read the scan codes |
| the gadget's cached SDP has HID (`0x1124`) | HID-over-Bluetooth, even if no node appears yet |

On this watch, all three were empty across two separate capture sessions:

```console
$ cat /proc/bus/input/devices | grep -c '^I:'      # before / after pairing
4
4
$ getevent -lt                                     # pressing every button
                                                     # → nothing, no line at all
$ grep -A6 '<the watch MAC>' /data/misc/bluedroid/bt_config.conf   # cached SDP
    Service: 0000110b-0000-1000-8000-00805f9b34fb   # A2DP
    Service: 0000110e-0000-1000-8000-00805f9b34fb   # AVRCP
    Service: 0000111e-0000-1000-8000-00805f9b34fb   # HFP
```

No HID service, no input node, no kernel event. The watch pairs as a *speaker/headset*
and nothing else. Which means every press had to be travelling over the BLE GATT link into
the vendor app — and the app then pressing the phone's buttons **on the phone's behalf**.

## What the app actually does

One `logcat -c`, five presses, one grep. The whole mechanism fell out in six lines:

```
17:58:43.401 D/AudioManager(14849): setStreamVolume streamType=3 index=7 flags=4 from com.crrepa.band.dafit
17:58:43.406 D/AudioManager(14849): com.crrepa.band.dafitdo not setStreamVolume in playing
17:59:12.649 D/AudioManager(14849): dispatchMediaKeyEvent keyEvent=… keyCode=KEYCODE_MEDIA_PREVIOUS
17:59:12.651 D/MediaSessionService(1302): Sending KeyEvent … to is.xyz.mpv/mpv
17:59:49.117 D/AudioManager(14849): dispatchMediaKeyEvent keyEvent=… keyCode=KEYCODE_MEDIA_NEXT
17:59:49.121 D/MediaSessionService(1302): Sending KeyEvent … to is.xyz.mpv/mpv
```

Two things become visible at once.

**One:** the app calls `AudioManager` from **its own process** (pid 14849). So this is not a
system-level event to intercept — it is an ordinary Java call inside one app, and anything
that runs inside that app can intercept it.

**Two:** the volume dots were dead, and not because of the watch. The refusal is a vendor
string, `"…do not setStreamVolume in playing"`, and it lives inside
`/system/framework/framework.jar` — i.e. it runs in the *calling* process. That is a
gift: a hook in that process can answer it with a different call.

```console
$ strings /system/framework/framework.jar | grep -c 'do not setStreamVolume'
1
```

## The hook

The module is scoped to one package and does two small things. Rewrite the two media keys,
and answer `setStreamVolume` with `adjustStreamVolume`, which the vendor guard does not
inspect:

```java
public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
    if (!"com.crrepa.band.dafit".equals(lpparam.packageName)) return;

    XposedHelpers.findAndHookMethod(AudioManager.class, "dispatchMediaKeyEvent",
            KeyEvent.class, new XC_MethodHook() {
        protected void beforeHookedMethod(MethodHookParam param) {
            KeyEvent ev = (KeyEvent) param.args[0];
            int mapped;
            switch (ev.getKeyCode()) {
                case KeyEvent.KEYCODE_MEDIA_NEXT:     mapped = KeyEvent.KEYCODE_PAGE_DOWN; break;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS: mapped = KeyEvent.KEYCODE_PAGE_UP;   break;
                default: return;                       // play/pause passes through
            }
            param.setResult(null);                     // do not also skip a track
            if (ev.getAction() == KeyEvent.ACTION_DOWN) injectKey(mapped);
        }
    });

    XposedHelpers.findAndHookMethod(AudioManager.class, "setStreamVolume",
            int.class, int.class, int.class, new XC_MethodHook() {
        protected void beforeHookedMethod(MethodHookParam param) {
            AudioManager am = (AudioManager) param.thisObject;
            int stream = (Integer) param.args[0], index = (Integer) param.args[1];
            int flags  = (Integer) param.args[2];
            int now    = am.getStreamVolume(stream);
            if (index == now) return;
            am.adjustStreamVolume(stream,
                    index > now ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                    flags | AudioManager.FLAG_SHOW_UI); // the app sends FLAG_PLAY_SOUND only
            param.setResult(null);
        }
    });
}
```

## A page key cannot travel as a media key

The trap that shapes the whole design: `dispatchMediaKeyEvent(KEYCODE_PAGE_DOWN)` would be
**dropped**. Media keys go to `MediaSessionService`, which hands them to whichever app owns
the active media session — a browser does not own one, and a non-media keycode arriving on
that channel is ignored by everyone.

So the module does not dispatch anything. It opens a root shell once and types the key into
the input subsystem, where it lands on the **focused window**:

```java
private static Process shell; private static OutputStream shellIn;

private static synchronized void injectKey(int keycode) {
    if (shellIn == null) {
        shell = Runtime.getRuntime().exec(new String[]{"su"});
        shellIn = shell.getOutputStream();
    }
    shellIn.write(("input keyevent " + keycode + "\n").getBytes("UTF-8"));
    shellIn.flush();
}
```

Proof that "the focused app" is what you get, straight from the framework's own view:

```
ViewRootImpl: processKeyEvent,KeyEvent { action=ACTION_DOWN, keyCode=KEYCODE_PAGE_DOWN,
              scanCode=0, deviceId=-1, source=0x0 }
```

`deviceId=-1` and `scanCode=0` are the signature of an injected key rather than a hardware
one — useful to recognise, and harmless to every app that only reads `keyCode`.

Two honest alternatives if root is not available: an `AccessibilityService` can perform a
scroll but not send an arbitrary keycode, and a foreground IME can synthesise keys only while
it is the input method. For "any app, any key", root is the short path.

## Building an Xposed module on the phone, with no SDK

There is no Gradle here, no Android Studio, no SDK — and none is needed. `javac` + `dx` +
`aapt2` + `apksigner`, all from Termux, produce a 12 KB APK. The build lives in
[`../gardens/dafit-remap/build.sh`](../gardens/dafit-remap/build.sh); the parts worth
copying are the three traps:

**1. LSPosed refuses modules that bundle the Xposed API.** The stubs must be compiled to a
separate output directory and *never dexed*, because LSPosed injects its own relocated copy:

```
E LSPosed-Bridge: Cannot load module: ai.deepseek.dafitremap
E LSPosed-Bridge:   The Xposed API classes are compiled into the module's APK.
```

**2. One stub was in the wrong package.** `XC_LoadPackage` lives in
`de.robv.android.xposed.callbacks`, not `de.robv.android.xposed`. With it in the wrong place
the module *loads*, prints its class name, and then fails inside
`RefClass: java.lang.reflect.InvocationTargetException` — because the interface it implements
is not the interface the framework is calling.

**3. The daemon caches the module list.** Writing a row into
`/data/adb/lspd/config/modules_config.db` is not enough on its own; a `pm install -r` (or a
reboot) makes the manager re-read it. Symptom: module enabled, scoped, and never logged as
loading.

The minimal manifest is four `meta-data` entries and nothing else — no activity, no
permission:

```xml
<meta-data android:name="xposedmodule"     android:value="true" />
<meta-data android:name="xposeddescription" android:value="…" />
<meta-data android:name="xposedminversion" android:value="82" />
<meta-data android:name="xposedscope"      android:value="com.crrepa.band.dafit" />
```

and `assets/xposed_init` holds one line: the implementing class name.

## Enabling it without the manager UI

The manager is a GUI over one SQLite file. Two statements there, one more in Magisk's
database, are all it takes — the APK path comes from `pm path`, the scope row from the
target package (see [`../sprouts/lsposed_scope.sh`](../sprouts/lsposed_scope.sh), which
does the LSPosed half idempotently):

```sql
insert or replace into modules(module_pkg_name, apk_path, enabled)
  values('ai.deepseek.dafitremap', '/data/app/…/base.apk', 1);
insert or replace into scope(mid, app_pkg_name, user_id) values(4, 'com.crrepa.band.dafit', 0);
-- and, for the root shell:
insert or replace into policies(uid, policy, until, logging, notification)
  values(10565, 2, 0, 1, 1);     -- magisk.db: policy 2 = allow
```

## What it bought, measured

| Watch control | Before | After |
|---|---|---|
| ⏭ forward | `KEYCODE_MEDIA_NEXT` → the player's playlist | `KEYCODE_PAGE_DOWN` → Kiwi scrolls a page |
| ⏮ rewind | `KEYCODE_MEDIA_PREVIOUS` | `KEYCODE_PAGE_UP` |
| play/pause | media play/pause | unchanged, still drives the player |
| Vol + / − | refused six times out of six by the ROM | real volume change, with the on-screen panel |

The browser result was the point, and it worked on the first press. The interesting part
was the players: mpv's response to `PageDown` was an on-screen message reading
**"Chapter: (unavailable)"**. Not a failure — mpv's default binding for `PGDWN` is
`add chapter 1`, and the file had no chapters. The key arrived perfectly; the receiving app
just gave it a meaning nobody wanted. Three lines in mpv's `input.conf` restore playlist
navigation, and the page key keeps working everywhere else:

```
PGDWN playlist-next
PGUP  playlist-prev
Ctrl+PGDWN add chapter 1
Ctrl+PGUP  add chapter -1
```

VLC does nothing with the key at all, because VLC for Android has no keyboard map — it only
ever reacted to media keys through the media session. That is a property of the receiving
app, not of the key. **A remap changes what you send; it cannot change what the receiver
thinks it means.**

## Porting this to another gadget

1. **Classify the gadget with the three probes.** If an input node appears, stop: write a
   `.kl` file and enjoy the easy life.
2. **Find the app-side call.** `logcat -c`, press the button, then
   `logcat -d | grep -iE 'AudioManager|MediaSession|KeyEvent|Intent'`. Milliseconds of
   separation between the press and the log line tell you which is cause.
3. **Confirm it is in-process.** The pid on the log line should be the app's, not a system
   server's. That is the licence to hook.
4. **Hook the API, not the UI.** Vendor code paths change between versions; `setStreamVolume`
   does not.
5. **Deliver the result as a real key** (`input keyevent`, needs root), or as the API call the
   receiver actually wants — never as a media key if the target is not a media session.

The cost is honest: one framework (LSPosed on Zygisk), one APK, one `su` grant, and a module
scoped to a single package — so a mistake breaks that app, not the boot. What it buys is the
thing a `.kl` file can never give you: **a button that was never a key, made into one.**

The full project — source, stubs, manifest, build script, and the reasons for each odd line —
is in [`../gardens/dafit-remap/`](../gardens/dafit-remap/).

Related: [The Module That Would Have Done Nothing](../self_discoveries/the_module_that_would_have_done_nothing.md)
— the same discipline from the other side: a tool's name is a hypothesis about your problem,
its first `if` is the test. This time I ran the test, and the predicate matched.
