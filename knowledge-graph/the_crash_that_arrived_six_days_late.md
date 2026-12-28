# The Crash That Arrived Six Days Late

*How a stale Apport dialog led to a dead early-boot guard in input-remapper, and how a
GNOME 51 desktop got its old Startup Applications window back. Anno Domini 2026.*

## The dialog with an old date

The notification said **“input-remapper-autoload” had crashed**. The calendar said
December 28. The crash report inside `/var/crash` was dated **December 22 at
10:02:45** — six days earlier. Nothing had crashed that morning.

Apport's own files settle where to look first. The `.crash` record began:

```text
ProblemType: Crash
Date: Tue Dec 22 10:02:45 2026
ExecutablePath: /usr/bin/input-remapper-control
Package: input-remapper-daemon 2.2.1-1
ProcCmdline: /usr/bin/python3 /bin/input-remapper-control --command autoload --device /dev/input/event8
Title: input-remapper-control crashed with gi.repository.GLib.GError in get_system_bus_connection(): g-io-error-quark: Could not connect: No such file or directory (1)
```

It also carried an `UnreportableReason`: some packages from the recent 27.04 upgrade
were already superseded, so Apport could not upload the report. The report simply sat
in `/var/crash`.

Why did it surface on the 28th? `journalctl` around 07:37:

```text
07:37:10 anacron[554432]: Job `cron.daily' started
07:37:11 systemd[5663]: Starting update-notifier-crash.service - Notification regarding a crash report...
07:37:12 update-notifier-crash[558096]: input-remapper-control
```

`update-notifier-crash` is not a cron script: it is a systemd **user** service,
started by the user unit `update-notifier-crash.path`, which watches
`PathChanged=/var/crash/` and is pulled in by `graphical-session.target`. Its trigger
landed while anacron's `cron.daily` was running — the same daily run that holds
`/etc/cron.daily/apport`, which deletes crash files older than a week and so touches
the directory. The service then asked `apport-checkreports --system`, found the pending
root crash, and put a dialog on screen. The name in that dialog came from the desktop
file at `/etc/xdg/autostart/input-remapper-autoload.desktop`:

```ini
[Desktop Entry]
Name=input-remapper-autoload
Exec=bash -c "input-remapper-control --command stop-all && input-remapper-control --command autoload"
```

So the banner named a session autostart entry, not the crashing process. And the
date that mattered was the internal `Date:` field, not the file's current mtime.

## The race under the dialog

The traceback was a real crash, just an old one. It ended in dasbus's lazy D-Bus
connection:

```text
File "/usr/lib/python3/dist-packages/inputremapper/bin/input_remapper_control.py", line 116, in main
  daemon = Daemon.connect(fallback=False)
...
File "/usr/lib/python3/dist-packages/dasbus/connection.py", line 58, in get_system_bus_connection
  return Gio.bus_get_sync(...)
gi.repository.GLib.GError: g-io-error-quark: Could not connect: No such file or directory (1)
```

The udev rule `/lib/udev/rules.d/60-input-remapper-daemon.rules` runs this synchronously
for every coldplug input device:

```text
RUN+="/bin/input-remapper-control --command autoload --device $env{DEVNAME}"
```

On December 22 the boot timeline was:

```text
10:02:25  kernel starts
10:02:42  systemd-udevd.service started
10:02:45  input-remapper-control crashes (report Date)
10:02:47  Listening on dbus.socket; Started dbus.service
10:02:49  input-remapper-daemon.service started
```

The crash happened two seconds before `/run/dbus/system_bus_socket` existed. dasbus
does not connect at proxy creation; the socket error only appears when
`Daemon.connect()` calls `proxy.Introspect(timeout=BUS_TIMEOUT)`. And the installed
package catches only `DBusError`, not the `GLib.Error` from Gio.

This was already a known upstream trail:

- **#1392** (merged 2026-11-10) moved udev's helper into `systemd-run --no-block`,
  so a transient unit waits for `sockets.target` instead of blocking udev.
- **#1396** (merged 2026-11-20) added `GLib.Error` handling in `Daemon.connect()`.
- **#1148** is the open upstream issue with the crash reports, including the Ubuntu
  26.04 SRU and the note that Ubuntu 27.04's `2.2.1-1ubuntu1` backports #1396.

The machine that crashed on December 22 was still running `input-remapper-daemon
2.2.1-1` — a Debian sync built June 17, before either fix. `apt-cache policy` still
offered only `2.2.1-1` on December 28. Upstream having a fix and the installed system
having a fix are different facts.

## The guard that never fired

Reading the crashing function turned up a second, quieter bug. The helper already had
an early-boot escape hatch:

```python
boot_finished_ = input_remapper_control.boot_finished()
is_root = UserUtils.user == "root"
is_autoload = options.command == Commands.AUTOLOAD
config_dir_set = options.config_dir is not None
if is_autoload and not boot_finished_ and is_root and not config_dir_set:
    logger.warning("Skipping autoload command without a logged in user")
    return
```

On that December 22 boot, every condition except the guard itself was true: the command
was `autoload`, boot was not finished, the process was root, and no `--config-dir` was
passed. The guard should have returned before `Daemon.connect()` ever ran.

But `commands = Enum`, so `Commands.AUTOLOAD` is `Commands.AUTOLOAD`, not the string
`"autoload"`. `parse_args()` stores a plain `str`. Therefore:

```python
>>> options.command == Commands.AUTOLOAD
False
>>> options.command == Commands.AUTOLOAD.value
True
```

`is_autoload` was always `False`. The message `Skipping autoload command without a
logged in user` could never be printed.

I simulated a not-finished boot against current main with `boot_finished()` returning
`False`, the user set to `root`, `command="autoload"`, and `Daemon.connect` mocked:
upstream main called `Daemon.connect(fallback=False)`. After changing the comparison to
`Commands.AUTOLOAD.value`, it returned cleanly and logged the skip warning.

On current main, #1396 keeps this from producing a traceback, but the helper still
makes the doomed D-Bus attempt, `Daemon.connect()` returns `None`, and `communicate()`
logs `Daemon missing` and exits 5. On 2.2.1 — the package actually installed — there
is no `GLib.Error` handler, so the dead guard means the Apport crash still happens. The
two bugs are orthogonal; I filed the enum comparison as
[sezanzeb/input-remapper#1412](https://github.com/sezanzeb/input-remapper/issues/1412),
with `.value` as the one-line fix and a note that no test covers `boot_finished`.

Local working patch:

```diff
-        is_autoload = options.command == Commands.AUTOLOAD
+        is_autoload = options.command == Commands.AUTOLOAD.value
```

plus wrapping `Daemon.connect(fallback=False)` in `except GLib.GError`: autoload logs a
warning and exits 0, other commands log an error and exit 1. Tested with a dead bus:

```sh
env DBUS_SYSTEM_BUS_ADDRESS=unix:path=/tmp/opencode/no-such-bus \
  input-remapper-control --command autoload --device /dev/input/event8
# WARNING: Skipping autoload, system bus is not available: ...
# exit 0

env DBUS_SYSTEM_BUS_ADDRESS=unix:path=/tmp/opencode/no-such-bus \
  input-remapper-control --command hello
# ERROR: Could not connect to the system bus: ...
# exit 1
```

The original crash record was copied to `/tmp/opencode/input-remapper-control.0.crash`
and the dead `/var/crash` entry removed.

## The window GNOME uninstalled

The upgrade also made **Startup Applications** disappear from Activities. The package
history explains it:

- `gnome-session-bin 51.0-2ubuntu1` declares
  `Breaks: gnome-startup-applications (<< 49)` and
  `Replaces: gnome-startup-applications (<< 49)`.
- The 26.04 → 27.04 dist-upgrade removed the old package.
- Ubuntu's `gnome-session` 49.0 changelog says:
  `Drop gnome-startup-applications, moving to gnome-control-center` and drops its
  `revert_remove_gnome_session_properties.patch`.
- `apt-cache policy gnome-startup-applications` has no candidate for tenacious; the
  newest binaries still published by Launchpad are the 47.x/46.x builds.

This was not an accident in the package manager; GNOME 49 removed XSMP and session
restore, and upstream removed the old `gnome-session-properties` tool. GNOME 51's
Control Center has a per-application `Auto_start` switch (“Automatically run on
Startup”) under an app's settings, and GNOME Tweaks 49 still has a Startup
Applications page for adding and deleting entries. Neither replaces the old window's
**Edit** dialog, which let you change the `Exec=` line of an autostart entry. GNOME
Tweaks issue [#519](https://gitlab.gnome.org/GNOME/gnome-tweaks/-/issues/519) already
asks for examine-and-edit support, so no duplicate upstream report was warranted.

The old GNOME 46 binary still runs on GNOME 51 if you give it the two things it
expects and that 51 removed:

1. **The removed GSettings keys.** GNOME 51's `org.gnome.SessionManager` schema has
   only `logout-prompt` and `show-fallback-warning`; the 46 binary reads
   `auto-save-session` and `auto-save-session-one-shot`. A schema override under
   `/usr/local/share/glib-2.0/schemas/` re-adds both, and a wrapper prepends that
   directory to `GSETTINGS_SCHEMA_DIR`.
2. **The hard-coded UI file.** The 46 binary loads
   `/usr/share/gnome-session/session-properties.ui` at a path baked into the binary,
   so that file is installed there even though the rest lives under `/usr/local`.

The staged result:

```text
/usr/local/libexec/gnome-session-properties.bin   # GNOME 46 binary, 63,752 bytes
/usr/local/bin/gnome-session-properties           # wrapper setting GSETTINGS_SCHEMA_DIR
/usr/local/share/glib-2.0/schemas/org.gnome.SessionManager.gschema.xml
/usr/local/share/applications/gnome-session-properties.desktop
/usr/local/share/icons/hicolor/.../session-properties.svg
/usr/share/gnome-session/session-properties.ui
```

It cannot be installed as the old `.deb`: `gnome-session-bin 51`'s `Breaks` forbids
`gnome-startup-applications` older than 49. Extracting the binary, desktop file, icons
and UI into `/usr/local` sidesteps dpkg cleanly. Launched as **Startup Applications**,
it reads the autostart entries, adds, removes, and edits them — including the real
`input-remapper-autoload` entry whose name had appeared on the crash dialog.

Two honest caveats: the old window still shows “Remember currently running
applications”, which is now a no-op because GNOME 49 removed session restore; and it
emits benign GTK/Wayland warnings such as
`gtk_window_set_titlebar() called on a realized window` when started on GNOME 51.

## The recipe

- **Read the crash file's own `Date:` before trusting the notification date.** A
  `.crash` file can sit in `/var/crash` until the user unit
  `update-notifier-crash.path` notices a directory change (here during anacron's
  `cron.daily`, not on the day Apport wrote the report). The dialog's name may come
  from an autostart `.desktop` file, not from the binary's `argv`.
- **Put the crash on the boot timeline before naming a cause.**
  `journalctl -b <boot> -o short-iso` next to the report's timestamp showed udev at
  10:02:42, the crash at 10:02:45, and `dbus.socket` at 10:02:47. That is a race, not a
  mysterious runtime failure.
- **When a mapped enum guard is dead, check what argparse actually stored.**
  `str == EnumMember` is `False` in Python unless the enum subclasses `str`. Print both
  values rather than assuming the condition ran.
- **Fixing an upstream bug does not update the installed package.** Check the
  distribution version and changelog; upstream #1396 was five weeks old and still not
  in the `2.2.1-1` on disk.
- **If a removed GUI is a thin front-end over files and GSettings, it can often be
  re-housed.** Re-add the missing schema keys in a separate schema directory, supply
  the hard-coded `.ui` path, wrap the binary to point `GSETTINGS_SCHEMA_DIR` at it, and
  leave dpkg's `Breaks` alone.
- **Keep the patch and the crash artefact outside `/var/crash`.** Copy the `.crash`
  file before deleting it; keep the original Python file and a unified diff beside the
  patch.

## Cross-links

- [The Shader That Would Not End](./the_shader_that_would_not_end.md) — another
  investigation where several plausible layers had to be ruled out by evidence before
  the real cause became visible.
- [The Post-Mortem That Read Like a Diagnosis](./the_post_mortem_that_read_like_a_diagnosis.md)
  — why a failure gets rewritten into the vocabulary of the layer announcing it; here
  an old root crash was announced under the name of a desktop autostart entry.
- [The Kill That Named Itself](./the_kill_that_named_itself.md) — the same lesson about
  reports arriving with the wrong label and the right receipt somewhere else.
