# What Da Fit stores, and at what resolution

*Measured on Da Fit `v2.8.4-186` (versionCode 15983) on the same phone the remap module
runs on. Everything below comes from the live database and the APK's bytecode, not from
the vendor's marketing — which, for a sleep chart, is the only honest source.*

The watch's buttons are the fun part of this project; this page is the other half of
owning a closed-source wearable: **knowing what it keeps, and what it throws away.**

## The database

```
/data/data/com.crrepa.band.dafit/databases/crrepa-db      # SQLite, greenDAO, no extension
```

Readable only as root. Copy it before querying — the app rewrites rows on every sync, and
a copy keeps both sides honest:

```sh
sudo cp /data/data/com.crrepa.band.dafit/databases/crrepa-db /tmp/crrepa-db
sudo chown "$(id -u):$(id -g)" /tmp/crrepa-db
sqlite3 /tmp/crrepa-db 'select * from SLEEP order by DATE;'
```

The schema is whatever the installed version ships; do not trust an old dump. The sleep
side is one table (naps get a second, `SLEEP_NAP`, keyed by JSON):

```sql
CREATE TABLE "SLEEP" (
  "_id"       INTEGER PRIMARY KEY,
  "DEEP"      INTEGER,      -- minutes, redundant: sum of DETAIL type 2
  "SHALLOW"   INTEGER,      -- minutes, redundant: sum of DETAIL type 1
  "SOBER"     INTEGER,      -- minutes, redundant: sum of DETAIL type 0
  "REM"       INTEGER,      -- minutes, redundant: sum of DETAIL type 3
  "DETAIL"    TEXT,         -- JSON: the actual timeline
  "COMPLETION" REAL,        -- asleep minutes / recommended sleep minutes
  "DATE"      INTEGER NOT NULL   -- epoch ms; the day the record is filed under
);
```

`DATE` is the *waking* day, not the start of sleep. One row per night.

## `DETAIL` is a minute-resolution timeline, run-length encoded

Example (values invented — the point is the shape):

```json
{"detail":[
  {"start":"23:52","end":"00:34","total":42,"type":1},
  {"start":"00:34","end":"01:07","total":33,"type":2},
  {"start":"01:07","end":"01:19","total":12,"type":3},
  {"start":"01:19","end":"01:31","total":12,"type":0}
]}
```

Three properties matter:

- **Resolution is one minute.** `start`/`end` are `HH:MM`, `total` is whole minutes.
  There is no seconds field anywhere, at any layer — see "From packet to row" below.
- **It is segments, not samples.** A night is a handful of rows (a dozen or so), each a
  run of one state. That is a run-length encoding of a per-minute series: cheap to store,
  and lossless *at minute granularity*.
- **The four integer columns are derived.** They are the per-type sums of `DETAIL`,
  which makes them a cache for list views, not independent data. `COMPLETION` is
  `(deep + shallow + rem) / (recommended sleep minutes)`, and the app's recommended
  value defaults to 480, so `COMPLETION × 480` recovers the night's sleep length.

Because of that redundancy, a re-sync that rewrites `DETAIL` without refreshing the
columns (or the reverse) can leave a row that contradicts itself. When the two disagree,
`DETAIL` is the truth: it is what the chart is drawn from.

## Four states, not three

The stage code is a small integer, mapped by constants in the APK:

| code | constant (`SleepState` / `CRPSleepInfo`) | DB column | in the UI |
|---|---|---|---|
| 0 | `SLEEP_STATE_AWAKE` / `SLEEP_STATE_SOBER` | `SOBER` | Awake |
| 1 | `SLEEP_STATE_LIGHT` | `SHALLOW` | Light Sleep |
| 2 | `SLEEP_STATE_RESTFUL` | `DEEP` | Deep Sleep |
| 3 | `SLEEP_STATE_REM` | `REM` | Rapid Eye Movement |

The names are worth reading twice: what the UI calls **Deep** is `RESTFUL` in the code,
and what it calls **Awake** is `SOBER` (`AWAKE` is the enum name on the drawing side).
Nothing in the app uses the word "deep" above the database.

In practice most nights contain only codes 1, 2 and 3 — the watch usually ends the record
when sleep ends rather than appending an awake run. Awake segments do appear (code 0), so
a chart that shows only three colours is data, not a bug; but a schema that claims three
levels would be wrong.

## From packet to row

Two parsers in `classes2.dex` (`ca.z → b([B)` and `c([B, Z)`) decode the band's sleep
packets; the app then converts the result into a `SLEEP` row (`z6.a → c(CRPSleepInfo)`).

- Record sizes differ by firmware: **3 bytes** (`state, hour%24, minute`) or a **packed
  2-byte** word with a **4-bit state in the low nibble** and two 6-bit fields for hour
  and minute.
- Both formats are *end-time* records: each entry carries the end of a segment, and the
  start is the previous entry's end. That is exactly the `DETAIL` shape, and why the
  timeline tiles without gaps.
- The state value goes through a **four-way switch** (0–3) that accumulates `sober`,
  `light`, `restful` and `rem` minutes and appends the segment. Codes outside 0–3 are
  carried into `DETAIL` but never counted — a useful detail if a future firmware invents
  a fifth state.

So the app is not classifying anything on the phone: the watch's firmware decides the
state and sends a segment at minute resolution. The phone stores what it is told.

## What is *not* stored

This is the part that answers the most common question about cheap sleep trackers:

- **No raw accelerometer or "hand movement" samples.** The database has no table and no
  column for them. There is no `SLEEP_ACTION`, no movement array, nothing to re-analyse.
- The SDK *does* expose a movement stream — `CRPSleepActionInfo` is one hour byte plus
  **60 action bytes, one per minute**, a classic actigraphy feed. In this app version
  **nothing implements `CRPSleepActionChangeListener`**: the stream is parsed and dropped.
- The firmware's movement → stage classification happens on the watch, and it is not
  reversible from the phone's DB. If you want raw actigraphy, the vendor app is the wrong
  client for that watch.

Consequence for anyone building on this: the stored series is a *conclusion*, not
evidence. You can re-draw it, re-total it, and compare nights; you cannot re-classify it,
and you should not present it as if it were measured motion.

## Practical notes

- **The app's "total sleep" excludes awake.** `CRPSleepInfo.getTotalTime()` is
  `restful + light + rem`; awake minutes are tracked separately in `SOBER`. The headline
  number is asleep-time, not time-in-bed.
- **The local DB is not the archive.** Rows appear and disappear with syncs and the
  vendor's server retains more history than the phone does. Do not treat a missing row as
  a missing night.
- **Class names are obfuscated** (`ca.z`, `z6.a`, `j0.*`). They change between releases;
  the *formats* and the constants above are the stable part. Re-verify after an update.
- **`SLEEP_NAP` is separate.** Daytime naps land there as JSON, not in `SLEEP`, and are
  not included in the nightly totals.

## Why this lives next to the remap module

The module exists because the watch's data path is the app's data path: one closed-source
process owns both the BLE link and the database. Understanding the second half — the
schema, the minute clock, the four states, the discarded movement stream — is what turns
"a watch that shows a sleep chart" into "a sensor with a documented interface". The
buttons were a hook; this is the same hook, read the other way.
