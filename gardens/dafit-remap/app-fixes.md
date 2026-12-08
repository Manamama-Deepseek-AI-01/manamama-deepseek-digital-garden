# Da Fit: features you fix by editing its database by hand

Two subsystems the app can no longer configure itself — one because a third-party
API it depended on died, one because it silently rewrote its own settings row to
"everything off". Both are repaired by writing a single row into `crrepa-db`,
with no app update. Two case studies, then the lessons they share.

The database:

```
/data/data/com.crrepa.band.dafit/databases/crrepa-db     (SQLite / greenDAO)
```

Readable only as root. Edit with the **app force-stopped** (greenDAO caches rows in
memory and holds the file open — an edit under a running app is overwritten, and a
write can hit `database is locked`).

---

## Case 1 — Weather: the city search is dead

**Symptom.** The weather card is empty; "Enter city, zip code" returns nothing.

**Cause.** The city picker (`NetCitySearchActivity`) calls Yahoo:

```
https://www.yahoo.com/news/_tdnews/api/resource/WeatherSearch;text={city}?bkt=…
```

Yahoo retired it — measured **HTTP 403** from the phone, browser UA or not. The
offline alternative (`LocalCitySearchActivity`) reads `assets/cncity.txt`, which is
**97 Chinese cities only**. So no non-Chinese city can be chosen. The weather *data*
path is **OpenWeather** (current + 7-day) and is fine — only the search died.

**Fix.** Choosing a city just inserts a `LOCATION_CITY` row; do it yourself:

```sh
sudo /system/bin/am force-stop com.crrepa.band.dafit
sudo sqlite3 /data/data/com.crrepa.band.dafit/databases/crrepa-db \
  "delete from LOCATION_CITY;
   insert into LOCATION_CITY (_id,CITY,COUNTRY,LATITUDE,LONGITUDE,WOEID,TYPE)
   values (1,'Lisbon','Portugal',38.7223,-9.1393,0,2);"
sudo /system/bin/am start -n com.crrepa.band.dafit/com.crrepa.band.my.SplashActivity
```

```
LOCATION_CITY (_id, CITY, COUNTRY, LATITUDE, LONGITUDE, WOEID, TYPE)
    TYPE   1 = AMAP, 2 = GOOGLE (the network search writes 2)
    WOEID  Yahoo leftover; OpenWeather ignores it -> 0 is fine

WEATHER (_id, CITY, DATE, WEATHER, FORECAST)
    FORECAST  0 = current, 1 = 7-day ; on launch the app fills both
```

---

## Case 2 — Message push (calls / SMS / notifications): a silent all-zero row

**Symptom.** The watch gets no SMS (and, it turned out, no calls or other
notifications). The SMS text is a *dedicated* channel, separate from the generic
notification listener.

**Cause.** All push config is **one row** in `MESSAGE_PUSH`, and the app reads it by
**primary key `0`**:

```java
// BandMessageDaoProxy.get()
this.dao.load(Long.valueOf(0L));     // always _id = 0
```

That row existed but every flag was `0` — the app's own default. The consequence
chain:

```
MESSAGE_ENABLE = 0  ->  j3.d.f() = false
                    ->  j3.d.j() never builds the SMS query (j3.d.i())
                    ->  the ContentObserver on content://sms/inbox fires and the app does nothing
```

`PHONE_ENABLE` (calls), `MESSAGE_ENABLE` (SMS) and `OTHERS_ENABLE` (everything else)
all live in that one row; all-zero means "forward nothing". SMS itself is read by an
observer (`j3/d`) that queries `content://sms/inbox`, takes only the **newest unread**
message, and is registered/unregistered by `BandConnectService` as the band connects.

**Fix.** Set the flags **on key 0** — not on any other row:

```sh
sudo /system/bin/am force-stop com.crrepa.band.dafit
sudo sqlite3 /data/data/com.crrepa.band.dafit/databases/crrepa-db \
  "update MESSAGE_PUSH set PHONE_ENABLE=1, MESSAGE_ENABLE=1, OTHERS_ENABLE=1 where _id=0;
   delete from MESSAGE_PUSH where _id!=0;"
sudo /system/bin/am start -n com.crrepa.band.dafit/com.crrepa.band.my.SplashActivity
```

**What it was *not.*** Not the frozen `com.google.android.apps.messaging` — that holds
the SMS role only on **user 11**; on user 0 the SMS app is **QKSMS**. Not a permission
block either — Da Fit's `READ_SMS` is `appops: allow`, and the observer really did
fire; the app just discarded every event.

### Why the toggle lies

The settings screen draws the switch as **`MESSAGE_ENABLE AND checkSelfPermission("READ_SMS")`**
(`p3/a.i()` → `vd.d0.a()`, which is just `ContextCompat.checkSelfPermission(...) == GRANTED`).
But `READ_SMS` is a **restricted permission** on Android 11 — only the default SMS /
assistant app may hold it — so the two permission layers disagree here:

```
android.permission.READ_SMS: granted=false, flags=[APPLY_RESTRICTION]   # permission API -> checkSelfPermission = DENIED
cmd appops get <pkg> READ_SMS → allow                                    # data layer
```

| layer | set by | state here |
|---|---|---|
| runtime / **restricted** permission | install + role | `READ_SMS` denied (`APPLY_RESTRICTION`) |
| **AppOps** | system / vendor privacy tooling | `READ_SMS` **allow** |

The SMS provider is enforced against **AppOps**, so the read works and messages forward;
the screen asks `checkSelfPermission`, gets DENIED, and paints the switch **off forever**
— even while SMS is flowing. The app never asks `AppOpsManager`, so it cannot see the
layer that is actually permitting the read. Consequence: **for restricted permissions the
toggle is cosmetic — the authoritative controls are `MESSAGE_PUSH[_id=0]` and `appops`.**

(`READ_CALL_LOG` behaves the same way, so the "Phone" toggle is equally decorative.)

### Using it as a one-way signal channel

Once `MESSAGE_ENABLE=1`, forwarded SMS is a neat, free, immediate way to put information
on the wrist — better than the find-device buzz, because the watch shows *text*:

```sh
termux-sms-send -n <number> "Here be smth msg"
```

Da Fit forwards only **incoming** SMS (newest unread in `content://sms/inbox`), so to
reach the watch you need one to *arrive*. Texting a number that echoes the message back
— an auto-reply service, or your own second line — produces exactly that: the echo lands
in the inbox and the app pushes it. Free where the echo service is free, and practically
instant, so the watch becomes a tiny read-only display: arbitrary text, fired from
Termux.

Each forwarded SMS buzzes the watch **once** (confirmed) — unlike the find-watch command,
which is a fixed three-pulse pattern.

---

## Lessons

1. **A single-row config is addressed by key, not by "the only row".** The app loads
   `_id = 0` specifically. Writing a fresh row with `_id = 1` does nothing and looks
   like the fix failed. Read the `get()`/`load()` call first to learn the key.

2. **A row of zeros is a setting, not an absence.** Missing and present-but-all-zero
   both mean "off". When a feature dies after an app update, suspect that the app
   rewrote its own defaults to zero (Da Fit does exactly this to `MESSAGE_PUSH`).

3. **Force-stop before editing, and expect the app to hold the file.** greenDAO caches
   loaded objects, and the live DB rejects writes while the app runs (`database is
   locked`). `am force-stop`, write, then `am start`.

4. **The app's own GUI edits the same rows.** The notification settings screen writes
   `MESSAGE_PUSH[_id=0]`; the city screen writes `LOCATION_CITY`. So a GUI toggle is
   the "supported" version of the same fix — and when it silently does nothing, the
   row is the place to look.

5. **Check identity per user, and check permissions on the right layer.** Roles
   (`dumpsys role`) are per user — SMS app is QKSMS on user 0, Google Messages on user
   11 — and an app's effective permission can come from `appops`, not the manifest.

6. **When the app's own logs are silent, go to the wire.** Its logging is routed
   through a swappable logger that is off in release. Loading a module into the app's
   process and hooking the outgoing `send([B)` plus the observer's `onChange`/query is
   how the gate above was found — the observer *fired*, the query *never ran*.

7. **Offline lists are regional.** `assets/cncity.txt` (CN-only) is the fallback when
   the network search is dead; a dead search plus a regional offline list equals "no
   city at all" outside that region.

8. **Two permission layers can disagree, and the UI may ask the wrong one.** A settings
   switch drew itself from `checkSelfPermission` (DENIED, because `READ_SMS` is a
   *restricted* permission) while the operation itself was permitted by **AppOps**
   (`allow`). The feature worked; the switch said off. When a toggle contradicts
   behaviour, check *both* — `dumpsys package … | grep granted=` and
   `cmd appops get <pkg> <OP>` — and trust the layer that gates the actual call.

See also [`sensor-data.md`](./sensor-data.md) for what the app stores *from* the watch,
and at what resolution.
