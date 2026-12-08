# DaFit Watch Remap

An LSPosed module that rewrites what the watch's buttons do, plus the root daemon
that lets it inject keys **without the app holding any privilege**.

| Watch control | What Da Fit does | What you get |
|---|---|---|
| ⏭ forward | `AudioManager.dispatchMediaKeyEvent(KEYCODE_MEDIA_NEXT)` | `PageDown`, or nothing (your choice) |
| ⏮ rewind | `…KEYCODE_MEDIA_PREVIOUS` | `PageUp`, or nothing (your choice) |
| ▶︎/⏸ play | media play/pause | unchanged |
| Vol + / − dots | `AudioManager.setStreamVolume(…, FLAG_PLAY_SOUND)` | real volume + on-screen panel, always |
| shutter | SDK callback `j0.f.onTakePhoto()` | a key you choose (off by default) |
| find phone | SDK callback `j0.p.onFindPhone()` | a key you choose (off by default) |
| — | SDK callback `j0.q.onOperationChange(int)` | logged to logcat, for discovery (off) |

There is a settings screen with the module (launcher entry **DaFit Watch Remap**).
It explains each mapping and why the excluded ones are excluded.

## Architecture: the app has no privilege

```
watch ──BLE──► com.crrepa.band.dafit  (SELinux u:r:untrusted_app:s0, NO root)
                     │
                     │  LSPosed hooks, in-process:
                     │    AudioManager.dispatchMediaKeyEvent
                     │    AudioManager.setStreamVolume
                     │    j0.f.onTakePhoto / j0.p.onFindPhone / j0.q.onOperationChange
                     │
                     │  TCP 127.0.0.1:5557   ("cfg" / "key <n>" / "wheel <n>")
                     ▼
              dafitd  (root, /data/adb/dafitremap/dafitd, started by service.d)
                     │
                     ▼
              /dev/uinput  →  InputDispatcher  →  focused window
```

**Why not just call `su` from the module?** The first version did exactly that, and it
was wrong twice over:

1. **Security.** It meant granting a closed-source vendor app permanent root.
2. **It does not work.** Da Fit runs in SELinux domain `u:r:untrusted_app:s0`; Magisk's
   `su` refuses there — measured `rc=1`, zero bytes on stdout — while the *same call for
   the same uid* succeeds from a root shell. The app-root path is a dead end that also
   happens to be the wrong thing to want.

So the daemon holds the privilege and the app holds none. The app only opens a loopback
socket, which needs `INTERNET` and nothing else.

## Buzzing the watch from the shell (and vibration strength)

The SDK can make the band buzz — `CRPBleConnection.findDevice()`, the app's own
"Find device" — and the intensity is settable with
`sendVibrationStrength(CRPVibrationStrength)`. Both need the *live* connection, which
only exists inside Da Fit's process, and Da Fit exposes nothing you could poke with `am`
(its only exported receivers listen for system broadcasts). So the **module** opens its
own loopback listener, in-process, and answers one-line commands:

```
watch ──BLE──► Da Fit   (module: ServerSocket 127.0.0.1:5558)
                     ▲
     shell ── nc ────┘
```

```sh
printf 'find\n'         | nc -w1 127.0.0.1 5558   # buzz
printf 'find strong\n'  | nc -w1 127.0.0.1 5558   # buzz, loudest
printf 'strength low\n' | nc -w1 127.0.0.1 5558   # set intensity only
printf 'status\n'       | nc -w1 127.0.0.1 5558   # conn=… pid=…
```

`./dafit-buzz` wraps that (`dafit-buzz find strong`); it is a plain shell script with an
`nc`, `ncat` or `/dev/tcp` transport. Strength values are the SDK enum: `low` / `medium`
/ `strong` (1 / 2 / 3). No root, no daemon, no `su` — the listener runs in the app's own
process, under the app's own `INTERNET` permission.

### Why three buzzes — and can it be one?

`findDevice()` is a single packet: **opcode `0x61`, no payload**, wrapped in the SDK
envelope `FE EA <vlen> <len+5> <opcode> <payload…>`:

```
findDevice      ->  fe ea 20 05 61
sendBoundVibration -> fe ea … 53 0c
sendVibrationStrength(low/med/strong) -> fe ea … b8 00 <1|2|3>
```

The pulse count is the **watch firmware's** reaction to `0x61`; the packet carries no
timing, and the SDK exposes no pattern/duration API — its only vibration knob is
`sendVibrationStrength` (`CRPVibrationStrength`). So a *single*, or a *short/long single*,
buzz is **not reachable through the public SDK**; the three pulses are baked in.

Two escape hatches let you probe firmware the SDK never exposes:

```sh
printf 'cmd 61\n'             | nc -w1 127.0.0.1 5558   # same packet as findDevice
printf 'cmd 61 00\n'          | nc -w1 127.0.0.1 5558   # 0x61 + one payload byte
printf 'raw fe ea 20 05 61\n' | nc -w1 127.0.0.1 5558   # hand-built packet
printf 'bound\n'              | nc -w1 127.0.0.1 5558   # SDK sendBoundVibration
```

`cmd <opcode> [hexpayload]` reuses the app's own packet builder, so the header length and
protocol version stay correct; `raw <hex>` sends bytes verbatim. Both go through the
connection's internal `send([B)`, so a wrong opcode can put the watch in an odd state —
use them while watching it, not in a loop.

If the firmware honours bytes after `0x61` (e.g. a repeat count or duration), `cmd 61 …`
will show it; if it ignores them, then only intensity and the fixed 3-pulse pattern exist
for this watch.

### FYI — measured on the T49

Answered, and the answer is "no, not on this watch". Every vibration path feels exactly
the same:

| command sent | felt |
|---|---|
| `find low` / `find medium` / `find strong` | same three buzzes |
| `bound` (`sendBoundVibration`, op `0x53`) | same |
| `cmd 61` / `cmd 61 00` / `cmd 61 0001` | same |

So on this firmware:

- **the `0x61` payload is ignored** — empty, `00`, `0001` give an identical result;
- **`sendVibrationStrength` (low/medium/strong) is not perceptibly different** on the
  find pattern — the setting is accepted over the wire but changes nothing you can feel;
- **the count and duration are fixed in the watch**, not settable over BLE.

The SDK is deliberately device-agnostic — one command set across a whole family of
watches — so it advertises `sendVibrationStrength` and leaves the rest to firmware. This
particular T49 just implements the plain find: buzz three times, whatever you ask. Treat
`find` as a single fixed on/off, and don't expect strength or pattern control from the CLI
here. (None of this is a bug in the module: the packets were verified byte-for-byte on the
wire; the watch simply reports the same behaviour for all of them.)

Capturing the connection is the fiddly part: `CRPBleConnection` is an **interface**, the
live object is an app class (`y9.a` here), and the facades that hand it out
(`y9.c.connect()`, `h0.c.b()`) are obfuscated and renamed on updates. The module hooks the
implementation's constructor and those facades; the stable SDK name
(`CRPBleDevice.connect()`) is hooked too, but it is abstract in this build — which is why
following only the SDK name was not enough.

On this device the module is loaded by **Vector** (`zygisk_vector`), not LSPosed — LSPosed
carries a `disable` marker. A legacy Xposed module runs under either.

## Notifications for apps the GUI can't select

Da Fit's notification list is fixed, plus one all-or-nothing **"Others"** switch: the
package→slot mapper (`n3.c.d`) returns **`153`** for anything it doesn't know (the caller
drops it) and only yields the "Others" code **`128`** when `OTHERS_ENABLE` is on. So
`Others` is genuinely everything-or-nothing, and an app the list doesn't contain can't be
chosen. Apps like **Termux:API** and **FairEmail** aren't in the list.

The module works around it: it hooks that mapper and hands `128` to a short whitelist
**without turning `Others` on**, so only those packages leak through. The whitelist is
chosen by two switches on the module's settings screen (**Notifications forwarded by
hand → Termux:API / FairEmail**); the values ride the same prefs→daemon→hook path as the
other settings, so changing one needs a Da Fit restart (`am force-stop`).

```java
// inside Da Fit's process
if (notifyWhitelisted(pkg)) return 128;   // forwarded as "Others"; everything else unchanged
```

Two notes: FairEmail posts an **aggregate** notification, so the watch shows
`28 new messages` rather than each subject — frequently better left off; and `n3.c` is
obfuscated, so an app update can rename it and quietly disable the whitelist (the
`notify whitelist -> …` logline would go quiet).



## The key-code trap

uinput speaks **Linux** key codes; `input keyevent` speaks **Android** key codes, and
they disagree — page down is `109` vs `93`. `dafitd` translates through a table of the
25 codes it declares. Anything undeclared falls back to `input keyevent <android>`,
which costs ~700 ms because it starts an `app_process`; the uinput path is
sub-millisecond.

The device declares only navigation/media keys — no alphanumerics — so it does not
normally put the phone into hardware-keyboard mode. Worth knowing if the soft keyboard
ever stops appearing: the device shows as `Classes: 0x80000001` (the low bit is
KEYBOARD) at `/dev/input/eventN` under the name `dafitd-keys`.

## Settings and the cross-process problem

The settings screen runs in the module's own process; the hooks run inside Da Fit's. The
obvious bridge, `XSharedPreferences`, **does not work here** — it needs a world-readable
file in a directory another app cannot traverse, so it silently returns defaults
(measured: with `arrow_mode=media` on disk the hook still reported `page`).

Instead the daemon — which is root, and therefore can read the module's prefs — serves
them over the same socket in answer to `cfg`. The module parses the XML itself. One
transport, no extra moving parts.

Settings are read **once per launch**, so changing one requires a Da Fit restart:

```sh
sudo /system/bin/am force-stop com.crrepa.band.dafit
```

## Build and install

```sh
./build.sh          # javac -> dx -> aapt2 -> zipalign -> apksigner -> pm install
                    # and: gcc -O2 -o dafitd dafitd.c
```

Then enable and scope the module, and install the daemon:

```sh
sudo ../../sprouts/lsposed_scope.sh ai.deepseek.dafitremap com.crrepa.band.dafit

sudo mkdir -p /data/adb/dafitremap
sudo cp dafitd /data/adb/dafitremap/ && sudo chmod 755 /data/adb/dafitremap/dafitd
sudo cp dafitd.c /data/adb/dafitremap/          # keep the source with the binary
# and /data/adb/service.d/dafitremap.sh starts it at boot
```

Keep `debug.keystore` — updates must be signed with the same key.

## Gotchas met while building

- **LSPosed rejects a module that bundles the Xposed API classes.** The stubs in
  `src/de/` are compiled to a separate directory and never dexed.
- **`XC_LoadPackage` lives in `de.robv.android.xposed.callbacks`.** In the wrong package
  the module loads and then dies in `RefClass: … InvocationTargetException`.
- **The daemon caches nothing, but the module does**: settings load once per launch.
- **The daemon forks per client.** A single-threaded accept loop never serves a second
  client, because the module keeps its socket open for the life of the app — the first
  client blocks everyone else.
- **Obfuscated class names change on app updates.** `j0.f`, `j0.p`, `j0.q` are the app's
  implementations of the SDK listeners. If they are renamed, only those hooks go quiet;
  the arrow and volume mappings sit on stable Android APIs and keep working.

## The other half: what the app stores

Hooking the buttons is one side of the app; the other is the database it fills from the
watch. [`sensor-data.md`](./sensor-data.md) documents it as measured from the APK and the
live DB: sleep is a **one-minute, run-length-encoded timeline** in `SLEEP.DETAIL`, coded
**0–3** (`sober`, `light`, `restful`, `rem`) — four states, though most nights contain
only three — and **no raw hand-movement or accelerometer data is kept at all**. The
per-minute movement stream the SDK exposes is parsed and thrown away.

## Fixes you apply by hand

Two Da Fit features can't be configured from the app any more, and are repaired by
writing a single row into `crrepa-db` — no update needed:

- **Weather** — the "Enter city, zip code" search calls a retired Yahoo endpoint
  (HTTP 403) and the offline list is China-only, so no non-Chinese city can be chosen.
  The *data* fetch (OpenWeather) still works; a one-row `LOCATION_CITY` insert sets a
  city.
- **Message push (calls / SMS / notifications)** — all of it is gated by one row in
  `MESSAGE_PUSH` that the app reads by **primary key `0`**. It had been rewritten to
  all-zero, so the SMS observer fired and every event was discarded. (The app's own
  toggle lies about the state — see the doc.)

Both, plus the shared lessons (single-row config by key, a row of zeros is "off",
force-stop before editing), are in [`app-fixes.md`](./app-fixes.md).

## Plotting it: sleep vs walk

[`plot_dafit_24h.py`](./plot_dafit_24h.py) reads that database and draws one Plotly
figure — the last N hours (default 24, `now-Nh .. now`) as many lines on a shared time
axis: sleep stage dashes on the right axis, step samples on the left. The point is to see
the two **at the same time**, which the vendor app never shows together.

```sh
python3 plot_dafit_24h.py --refresh-live          # log steps (default): small in-sleep
                                                  # movement stays visible next to walking
python3 plot_dafit_24h.py --refresh-live --linear # linear steps axis
python3 plot_dafit_24h.py --refresh-live --hours 6 --cumulative
```

Requires `plotly`. Nothing about the night is hard-coded — the window is relative to
`date`, and the caption's counts (segments, boundaries, whether the boundaries land on
whole minutes, sample count and interval, how many sleep rows exist and how many fall in
the window) are all measured at run time. `--refresh-live` copies the app-owned DB to a
temp file as root; without it, pass `--db <path>` to a copy you can already read.

Two caveats the figure makes visible rather than hides:

- **On a log steps axis, zero buckets are omitted** (0 has no place on a log scale), so
  the line breaks where you recorded nothing.
- **Sleep is drawn to its true length in time.** On a 24 h axis a 70-minute segment is a
  short dash, not a band — that is the honest shape of a minute-precise, run-length-
  encoded timeline.

## Related

- [`../../knowledge-graph/the_button_that_was_never_a_key.md`](../../knowledge-graph/the_button_that_was_never_a_key.md)
  — why the watch is not a HID device and no keylayout can ever apply.
- [`sensor-data.md`](./sensor-data.md) — the `SLEEP` schema, the minute clock, the four
  stage codes, and the movement data that never reaches the phone.
- [`app-fixes.md`](./app-fixes.md) — weather and message-push, repaired by editing the DB by hand.
- [`plot_dafit_24h.py`](./plot_dafit_24h.py) — the plot above: sleep vs walk on one axis.
- `dafit-buzz` — make the watch buzz (and set vibration strength) from the shell.
- `dafitd.c` — the daemon, self-contained, ~250 lines.
