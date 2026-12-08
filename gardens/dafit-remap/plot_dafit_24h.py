#!/usr/bin/env python3
"""Plot the last N hours of Da Fit sleep stages and step buckets.

One Plotly figure, several traces, one shared time axis:

  sleep  <- crrepa-db  SLEEP.DETAIL   minute-precise RLE segments
  walk   <- crrepa-db  SPORT.STEPS_CATEGORY   one value per TIME_INTERVAL minutes

Both live in the same SQLite database the app writes
(/data/data/com.crrepa.band.dafit/databases/crrepa-db, owned by the app's uid),
so you normally need root to read it -- see --refresh-live.

Nothing about this night is hard-coded: the window is now-Nh .. now, and every
number in the caption is measured at run time (segment count, boundaries,
whether those boundaries land on whole minutes, sample count and interval,
how many sleep rows exist and how many fall in the window).

Requires: plotly  (pip install plotly)

Examples
--------
  # linear, steps axis
  python3 plot_dafit_24h.py --refresh-live --linear

  # 6-hour look-back, default log steps, keep the cumulative line
  python3 plot_dafit_24h.py --refresh-live --hours 6 --cumulative

  # already-readable copy, custom output
  python3 plot_dafit_24h.py --db /tmp/crrepa-db --out ~/reports/night.html
"""
import argparse
import datetime as dt
import json
import os
import sqlite3
import statistics
import subprocess
import tempfile
from pathlib import Path

import plotly.graph_objects as go

# On-device default; override with --db (or --refresh-live to copy it as root).
LIVE_DB = "/data/data/com.crrepa.band.dafit/databases/crrepa-db"

# Stored sleep codes -> (label, DB column, colour).  These are the app's
# constants (SleepState / CRPSleepInfo); re-verify them after an app update.
STAGE = {
    2: ("Deep",  "DEEP",    "#3b28cc"),
    1: ("Light", "SHALLOW", "#c04bd6"),
    3: ("REM",   "REM",     "#ff7a45"),
    0: ("Awake", "SOBER",   "#f2b705"),
}
LEVEL = {2: 3, 1: 2, 3: 1, 0: 0}  # draw order: Deep, Light, REM, Awake (top..bottom)


def load_sleep(db, start, now):
    """Return [(start, end, code, minutes, row_id)] clipped to the window.

    DETAIL carries only HH:MM, so a segment needs a date.  The first start is
    assigned to the row's DATE, unless its hour is before noon, in which case
    the row is filed under the waking day and the sleep began the day before.
    """
    out = []
    rows = db.execute(
        "select _id, DATE, DETAIL from SLEEP "
        "where DETAIL is not null and DETAIL != ''"
    ).fetchall()
    for row_id, date_ms, detail in rows:
        try:
            segs = json.loads(detail).get("detail") or []
        except (ValueError, AttributeError):
            continue
        if not segs:
            continue
        day = dt.datetime.fromtimestamp(date_ms / 1000).date()
        first = dt.datetime.strptime(segs[0]["start"], "%H:%M")
        base = day if first.hour < 12 else day - dt.timedelta(days=1)
        offset = 0
        for s in segs:
            a = dt.datetime.combine(
                base + dt.timedelta(days=offset),
                dt.datetime.strptime(s["start"], "%H:%M").time())
            b = dt.datetime.combine(
                base + dt.timedelta(days=offset),
                dt.datetime.strptime(s["end"], "%H:%M").time())
            if b <= a:
                b += dt.timedelta(days=1)
            offset = (b.date() - base).days
            if b > start and a < now:
                out.append((a, b, s["type"], s.get("total"), row_id))
    return out


def load_steps(db, start, now):
    """Return ([(t_center, steps)], interval_minutes) inside the window."""
    out, intervals = [], []
    for _id, date_ms, ti, cat in db.execute(
        "select _id, DATE, TIME_INTERVAL, STEPS_CATEGORY from SPORT "
        "where STEPS_CATEGORY is not null"
    ):
        try:
            arr = json.loads(cat)
        except ValueError:
            continue
        if not arr:
            continue
        step_min = ti if ti and ti > 0 else 1  # 0 seen while a day is still syncing
        base = dt.datetime.fromtimestamp(date_ms / 1000).replace(
            hour=0, minute=0, second=0, microsecond=0)
        for i, v in enumerate(arr):
            t = base + dt.timedelta(minutes=step_min * i + step_min / 2)
            if start <= t <= now:
                out.append((t, v))
                intervals.append(step_min)
    out.sort()
    if intervals:
        interval = statistics.median(intervals)
    elif len(out) > 1:
        gaps = [(out[i + 1][0] - out[i][0]).total_seconds() / 60
                for i in range(len(out) - 1)]
        interval = statistics.median(gaps)
    else:
        interval = None
    return out, interval


def build(args):
    now = dt.datetime.now()
    start = now - dt.timedelta(hours=args.hours)

    db_path = args.db
    if args.refresh_live:
        tmp = Path(tempfile.mkstemp(prefix="crrepa-db.", dir=tempfile.gettempdir())[1])
        subprocess.check_call([
            "sudo", "sh", "-c",
            f"cp -f {args.db} {tmp} && chown {os.getuid()}:{os.getgid()} {tmp}"])
        db_path = tmp

    try:
        db = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
        db.execute("select 1 from SLEEP limit 1")
    except sqlite3.Error as e:
        raise SystemExit(
            f"cannot read {db_path}: {e}\n"
            "The live DB belongs to the app's uid. Re-run with --refresh-live "
            "(needs root), or copy it out first and pass --db <copy>.")

    sleep = load_sleep(db, start, now)
    steps, interval = load_steps(db, start, now)
    rows_total = db.execute(
        "select count(*) from SLEEP where DETAIL is not null and DETAIL != ''"
    ).fetchone()[0]
    rows_in_window = len({r for *_, r in sleep})

    # ---- derived facts for the caption (never hard-coded)
    boundaries = sorted({a for a, *_ in sleep} | {b for _, b, *_ in sleep})
    whole_minute = all(x.second == 0 and x.microsecond == 0 for x in boundaries)

    fig = go.Figure()

    # -------------------------------------------------------------- walk lines
    sx = [t for t, _ in steps]
    sy = [v for _, v in steps]

    if args.steps_scale == "log":
        # 0 is not representable on a log axis: drop those samples so the line
        # breaks instead of faking a value.
        plot_y = [v if v > 0 else None for v in sy]
        fill = None
    else:
        plot_y = sy
        fill = "tozeroy"

    fig.add_trace(go.Scatter(
        x=sx, y=plot_y, mode="lines+markers", name="walk — steps / bucket",
        line=dict(color="#2e9e5b", width=2), marker=dict(size=6),
        fill=fill, fillcolor="rgba(46,158,91,.14)",
        hovertemplate="%{x|%a %H:%M}<br>%{y} steps"
                      "<extra>per sample</extra>"))

    if args.cumulative and args.steps_scale != "log":
        run, cum = 0, []
        for v in sy:
            run += v
            cum.append(run)
        fig.add_trace(go.Scatter(
            x=sx, y=cum, mode="lines", name="walk — cumulative",
            line=dict(color="#1f6f43", width=1.6, dash="dot"),
            hovertemplate="%{x|%a %H:%M}<br>%{y} steps so far<extra></extra>"))
    elif args.cumulative:
        print("note: --cumulative ignored on a log steps axis")

    # ------------------------------------------------------------- sleep lines
    for code in (2, 1, 3, 0):  # Deep, Light, REM, Awake
        label, column, colour = STAGE[code]
        xs, ys = [], []
        for a, b, t, minutes, _id in sleep:
            if t != code:
                continue
            xs += [a, b, None]
            ys += [LEVEL[code], LEVEL[code], None]
        if not xs:
            continue
        fig.add_trace(go.Scatter(
            x=xs, y=ys, mode="lines",
            name=f"sleep — {label} ({code}→{column})",
            line=dict(color=colour, width=8, shape="hv"), yaxis="y2",
            hovertemplate="%{x|%a %H:%M}<br>" + label
                          + "<extra>sleep stage</extra>"))

    if boundaries:
        edge_y = {a: LEVEL[t] for a, b, t, m, i in sleep}
        edge_y.update({b: LEVEL[t] for a, b, t, m, i in sleep})
        fig.add_trace(go.Scatter(
            x=sorted(edge_y), y=[edge_y[e] for e in sorted(edge_y)],
            mode="markers", name="sleep segment boundaries",
            marker=dict(color="rgba(25,25,25,.55)", size=6,
                        symbol="line-ns-open", line=dict(width=2)),
            yaxis="y2",
            hovertemplate="%{x|%a %H:%M}<extra>stored boundary</extra>"))

    # ------------------------------------------------------------------ layout
    fig.update_layout(
        template="plotly_white",
        height=720,
        margin=dict(l=64, r=64, t=96, b=78),
        title=dict(text="<b>Da Fit — sleep vs walk</b>", x=0.02, xanchor="left",
                   font=dict(size=16)),
        legend=dict(orientation="h", yanchor="bottom", y=1.0, x=0.0,
                    font=dict(size=9), bgcolor="rgba(255,255,255,.65)"),
        hovermode="closest",
        font=dict(family="DejaVu Sans, Roboto, sans-serif", size=11),
    )
    # update_yaxes() would hit BOTH y-axes, so set the two axes explicitly.
    fig.update_layout(
        yaxis=dict(
            title_text="steps per sample",
            type="log" if args.steps_scale == "log" else "linear",
            rangemode=None if args.steps_scale == "log" else "tozero",
            showgrid=True, gridcolor="rgba(0,0,0,.07)"),
        yaxis2=dict(
            title_text="sleep stage", overlaying="y", side="right",
            range=[-0.6, 3.6], tickmode="array",
            tickvals=[0, 1, 2, 3], ticktext=["Awake", "REM", "Light", "Deep"],
            showgrid=False))

    fig.update_xaxes(
        range=[start, now], tickformat="%H:%M", ticklabelmode="period",
        dtick=3600000, showgrid=True, gridcolor="rgba(0,0,0,.07)",
        title_text=f"{start:%a %d %b %H:%M}  →  {now:%a %d %b %H:%M}")

    # ---- caption, assembled from what was actually measured
    bits = [f"sleep: {len(sleep)} segments / {len(boundaries)} boundaries"]
    bits.append("all on whole minutes (1-min clock)" if whole_minute
                else "NOT all on whole minutes")
    if interval:
        bits.append(f"walk: {len(steps)} samples, 1 per {interval:g} min")
    else:
        bits.append("walk: no samples in window")
    bits.append(f"{rows_total} sleep rows stored, {rows_in_window} in this window")
    if args.steps_scale == "log":
        bits.append("log steps axis: zero buckets omitted")
    fig.add_annotation(
        xref="paper", yref="paper", x=0.0, y=-0.115, xanchor="left",
        yanchor="top", showarrow=False, align="left",
        font=dict(size=9.5, color="#555"),
        text=f"{start:%a %d %b %H:%M} → {now:%a %d %b %H:%M} · " + " · ".join(bits))

    return fig, {
        "sleep_segments": len(sleep),
        "boundaries": len(boundaries),
        "whole_minute": whole_minute,
        "walk_samples": len(steps),
        "interval": interval,
        "rows_total": rows_total,
        "rows_in_window": rows_in_window,
        "window": (start, now),
    }


def main():
    p = argparse.ArgumentParser(description=__doc__,
                                formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--db", default=LIVE_DB, help="path to crrepa-db")
    p.add_argument("--refresh-live", action="store_true",
                   help="copy the live DB as root (sudo) before reading")
    p.add_argument("--hours", type=float, default=24,
                   help="look-back window in hours (default 24)")
    p.add_argument("--out", default=str(Path.home() / "reports" / "dafit-24h.html"))
    p.add_argument("--steps-scale", choices=["log", "linear"], default="log",
                   help="steps axis scale (default log: keeps small in-sleep "
                        "movement visible next to walking spikes)")
    p.add_argument("--cumulative", action="store_true",
                   help="add a cumulative-steps line (linear axis only)")
    args = p.parse_args()

    fig, stats = build(args)
    out = Path(os.path.expanduser(args.out))
    out.parent.mkdir(parents=True, exist_ok=True)
    fig.write_html(out, include_plotlyjs=True, full_html=True,
                   config={"displaylogo": False, "scrollZoom": True})

    lo, hi = stats["window"]
    print(f"wrote {out} ({out.stat().st_size / 1e6:.2f} MB)")
    print(f"window: {lo:%Y-%m-%d %H:%M:%S} -> {hi:%Y-%m-%d %H:%M:%S}")
    print(f"sleep segments: {stats['sleep_segments']}  "
          f"boundaries: {stats['boundaries']}  "
          f"all-whole-minutes: {stats['whole_minute']}")
    print(f"walk samples: {stats['walk_samples']}  "
          f"interval: {stats['interval']} min  "
          f"sleep rows: {stats['rows_total']} "
          f"({stats['rows_in_window']} in window)")


if __name__ == "__main__":
    main()
