# DaFitRemap — turning a watch's Player buttons into real keys

An LSPosed module (one class, 12 KB) that rewrites what a vendor wearables app does with
its gadget's buttons, plus the recipe it generalises to.

| Watch control | What the app called | What the phone now receives |
|---|---|---|
| ⏭ forward | `AudioManager.dispatchMediaKeyEvent(KEYCODE_MEDIA_NEXT)` | `KEYCODE_PAGE_DOWN` |
| ⏮ rewind | `AudioManager.dispatchMediaKeyEvent(KEYCODE_MEDIA_PREVIOUS)` | `KEYCODE_PAGE_UP` |
| ▶︎/⏸ play | `KEYCODE_MEDIA_PLAY` / `PAUSE` | unchanged |
| Vol + / − dots | `AudioManager.setStreamVolume(STREAM_MUSIC, n, FLAG_PLAY_SOUND)` | `adjustStreamVolume(…)` + volume panel |

The story, the three probes that classified the gadget, and the on-phone build chain:
[`../../knowledge-graph/the_button_that_was_never_a_key.md`](../../knowledge-graph/the_button_that_was_never_a_key.md).

## Why a hook at all

The watch is **not** a HID peripheral. Its cached SDP carries A2DP + AVRCP + HFP and no
`0x1124` (HID); no `/dev/input` node appears; `getevent` prints nothing while its buttons are
pressed. Every press is a BLE GATT packet that the phone app turns into an `AudioManager`
call **in its own process** — which is exactly why a `/system/usr/keylayout/*.kl` file can
never apply, and why a module scoped to that app can.

```
D/AudioManager(14849): setStreamVolume streamType=3 index=7 flags=4 from com.crrepa.band.dafit
D/AudioManager(14849): com.crrepa.band.dafitdo not setStreamVolume in playing
D/AudioManager(14849): dispatchMediaKeyEvent keyEvent=… keyCode=KEYCODE_MEDIA_PREVIOUS
D/MediaSessionService(1302): Sending KeyEvent … to is.xyz.mpv/mpv
```

The volume refusal is a vendor string inside `/system/framework/framework.jar`, i.e. it runs
in the *calling* process. Replacing `setStreamVolume` with `adjustStreamVolume` — which the
guard does not inspect — is enough to make the dots work.

## Why the key is injected through root

`dispatchMediaKeyEvent(KEYCODE_PAGE_DOWN)` would be dropped: media keys are routed by
`MediaSessionService` to the active media session, and a browser owns none. So the module
keeps one `su` shell open and writes `input keyevent <n>` into it; the key arrives at the
**focused window** as a normal injected event (`deviceId=-1`, `scanCode=0`).

## Build and install

```sh
pkg install openjdk-21 dx aapt apksigner zipalign
./build.sh                     # javac -> dx -> aapt2 -> zipalign -> apksigner -> pm install
sudo pm install -r DaFitRemap.apk   # only if the module is installed for another user
```

Then register it with LSPosed and scope it to the target package — either in the manager UI,
or with [`../../sprouts/lsposed_scope.sh`](../../sprouts/lsposed_scope.sh):

```sh
sudo ./lsposed_scope.sh ai.deepseek.dafitremap com.crrepa.band.dafit
```

Finish by restarting the target app so the hook re-attaches:

```sh
sudo /system/bin/am force-stop com.crrepa.band.dafit      # Termux's `am` wrapper has no force-stop
```

## Layout

```
AndroidManifest.xml                     four meta-data entries, no activity, no permission
assets/xposed_init                      one line: the implementing class
src/ai/deepseek/dafitremap/Remap.java   the module
src/de/robv/android/xposed/*.java       API stubs for javac — compiled, never dexed
build.sh                                the whole toolchain, 60 lines
input.conf.example                      mpv: what PGDWN/PGUP do once they arrive
```

## Adapting it to another gadget

1. Change `TARGET` in `Remap.java`, the `xposedscope` value in the manifest, and the scope
   row passed to the manager.
2. Change the `switch` (what arrives) and `injectKey(...)` (what leaves).
3. If the app drives something other than `AudioManager`, hook that API instead — `Intent`
   broadcasts, a `MediaSession` callback, a vendor SDK class.
4. Rebuild, reinstall with the **same** `debug.keystore`, force-stop the app.

## Gotchas, all met for real

- **LSPosed rejects a module that bundles the API classes.** Stubs must go to a separate
  output dir and never be dexed: `The Xposed API classes are compiled into the module's APK.`
- **`XC_LoadPackage` lives in `de.robv.android.xposed.callbacks`**, not `…xposed`. In the
  wrong package the module loads, then fails in `RefClass: … InvocationTargetException`
  because its interface is not the one the framework calls.
- **The daemon caches the module list.** A row in
  `/data/adb/lspd/config/modules_config.db` is not noticed until a `pm install -r` (or a
  reboot). Symptom: enabled, scoped, never logged as loading.
- **`su` needs a Magisk policy row for the app's uid** (`policies`, policy=2). Otherwise the
  first press blocks on a prompt from a background process, and the press is lost.
- **Receiving apps interpret keys themselves.** mpv binds `PGDWN` to `add chapter 1` and
  answers "Chapter: (unavailable)" on a file without chapters; VLC for Android ignores page
  keys entirely. A remap changes what you send, not what the receiver thinks it means.
