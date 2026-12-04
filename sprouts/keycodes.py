#!/usr/bin/env python3
"""keycodes.py — the two key-code namespaces, joined, using only local files.

Why this exists: there are two numbering schemes and they disagree.

  Android  KEYCODE_CAMERA   = 27    android.view.KeyEvent      <- what the module sends
  Linux    KEY_CAMERA       = 212   linux/input-event-codes.h  <- what uinput wants

The names are close enough to be confusing and different enough to bite: page down
is 93 in one and 109 in the other. So rather than trust a table copied from the
internet, read both out of the phone:

  * android.jar  (Termux: share/java/android.jar) via `javap -constants`
  * the kernel headers Termux ships under include/linux/

Usage:
    python3 keycodes.py                 # everything, joined by name
    python3 keycodes.py camera          # filter by substring
    python3 keycodes.py --missing       # names present in one namespace only
    python3 keycodes.py --android 27    # reverse lookup
"""
import os
import re
import subprocess
import sys

PREFIX = os.environ.get("PREFIX", "/data/data/com.termux/files/usr")
JAR = os.path.join(PREFIX, "share", "java", "android.jar")
HDR = os.path.join(PREFIX, "include", "linux", "input-event-codes.h")

# Names that differ between the two schemes. Left side = Android suffix,
# right side = Linux suffix.
ALIASES = {
    "DPAD_UP": "UP",
    "DPAD_DOWN": "DOWN",
    "DPAD_LEFT": "LEFT",
    "DPAD_RIGHT": "RIGHT",
    "DPAD_CENTER": "ENTER",
    "PAGE_UP": "PAGEUP",
    "PAGE_DOWN": "PAGEDOWN",
    "MEDIA_NEXT": "NEXTSONG",
    "MEDIA_PREVIOUS": "PREVIOUSSONG",
    "MEDIA_PLAY_PAUSE": "PLAYPAUSE",
    "MEDIA_STOP": "STOPCD",
    "MEDIA_FAST_FORWARD": "FASTFORWARD",
    "MEDIA_REWIND": "REWIND",
    "ESCAPE": "ESC",
    "MOVE_HOME": "HOME",
    "MOVE_END": "END",
    "BACK": "BACK",
    "MENU": "MENU",
    "POWER": "POWER",
    "VOLUME_UP": "VOLUMEUP",
    "VOLUME_DOWN": "VOLUMEDOWN",
    "VOLUME_MUTE": "MUTE",
    "BRIGHTNESS_UP": "BRIGHTNESSUP",
    "BRIGHTNESS_DOWN": "BRIGHTNESSDOWN",
}


def android_codes():
    out = subprocess.run(
        ["javap", "-constants", "-classpath", JAR, "android.view.KeyEvent"],
        capture_output=True, text=True).stdout
    codes = {}
    for m in re.finditer(r"KEYCODE_([A-Z0-9_]+)\s*=\s*(\d+);", out):
        codes[m.group(1)] = int(m.group(2))
    return codes


def linux_codes():
    codes = {}
    with open(HDR, errors="replace") as f:
        for line in f:
            m = re.match(r"#define KEY_([A-Z0-9_]+)\s+(\d+)", line)
            if m:
                codes[m.group(1)] = int(m.group(2))
    return codes


def main():
    args = [a for a in sys.argv[1:]]
    filt = None if not args or args[0].startswith("-") else args[0].lower()

    if not os.path.exists(JAR):
        sys.exit(f"missing {JAR} — pkg install openjdk-21")
    if not os.path.exists(HDR):
        sys.exit(f"missing {HDR}")

    a = android_codes()
    l = linux_codes()

    android_to_linux = {}
    for name, code in a.items():
        linux_name = ALIASES.get(name, name)
        if linux_name in l:
            android_to_linux[name] = l[linux_name]

    if "--missing" in args:
        print("Android key codes with no Linux counterpart (cannot be sent via uinput):")
        for name in sorted(a):
            if name not in android_to_linux:
                print(f"  KEYCODE_{name:28s} = {a[name]}")
        return

    if "--android" in args:
        want = args[args.index("--android") + 1]
        for name, code in sorted(a.items(), key=lambda kv: kv[1]):
            if str(code) == want:
                print(f"KEYCODE_{name} = {code}"
                      + (f"   linux KEY_{ALIASES.get(name, name)} = {android_to_linux[name]}"
                         if name in android_to_linux else "   (no linux mapping)"))
        return

    print(f"{'Android name':32s} {'a#':>4s} {'linux name':28s} {'l#':>4s}")
    print("-" * 72)
    for name in sorted(a, key=lambda n: a[n]):
        if filt and filt not in name.lower():
            continue
        linux_name = ALIASES.get(name, name)
        lc = l.get(linux_name)
        print(f"KEYCODE_{name:24s} {a[name]:4d} "
              + (f"KEY_{linux_name:24s} {lc:4d}" if lc is not None else f"{'--':28s} {'':>4s}"))
    print()
    print(f"{len(a)} Android constants, {len(l)} Linux constants, "
          f"{len(android_to_linux)} usable via uinput")


if __name__ == "__main__":
    main()
