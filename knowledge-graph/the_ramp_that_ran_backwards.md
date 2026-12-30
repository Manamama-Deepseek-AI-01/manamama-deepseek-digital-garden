# The Ramp That Ran Backwards

*How a live sound-event chart went from two colour tables, a browser sniff and a navy
theme to one symmetric thermal ramp reversed by a single line — and why the shortcut
came from a human describing what his eyes saw. Anno Domini 2026.*

## The screen that started it

The artefact is small and public: the browser monitor in
`pytorch/audioset_tagging_cnn_live.py`, companion to the PANNs sound-event detector. It
draws the latest sound classes as labelled lanes and a scrolling heatmap on a `<canvas>`.
A short history, a few hundred labels, a fast redraw — nothing that sounds like a design
problem.

The first requirement was ordinary enough: follow the operating system's dark mode. The
second was less ordinary but sensible: the heatmap should work on an eInk screen too, so
its colours must collapse to an ordered grayscale ramp. That ruled out the usual
"one hue with varying alpha" shortcut. What we wanted was a multi-hue sequence whose
**luminance is monotonic**: every step from zero confidence to full confidence is
strictly lighter or strictly darker, even after colour is thrown away.

We ended up with the familiar ColorBrewer `YlOrRd` palette, unrolled into two tables:
one running pale yellow to dark maroon on white paper, one anchored at pure black and
running the other way on the dark page. It was defensible. It was also more complicated
than the idea underneath it.

## The browser that only painted half the page

The theme plumbing was the first embarrassment. An Android guard in the JavaScript
(`isAndroid`) forced the page into light mode on the Droid, on the theory that mobile
browsers would handle their own night mode.

The screenshots showed what that theory was worth. On Kiwi in dark mode the page
background went black and the labels flipped bright, but the heatmap stayed a wall of
pale cream and yellow cells. The browser had darkened the page chrome and left the
`<canvas>` painting the light ramp. Firefox on Android simply ignored the dark
preference, because our guard told it not to ask. Ubuntu Chrome was fine — it was the one
browser where nothing special-cased itself.

There was also a trap underneath the trap: on that phone the Android system dark mode was
on, so `prefers-color-scheme: dark` answered *true* even when Kiwi's own night-mode
toggle was off. There was no clean JavaScript question that distinguished "Kiwi's menu
darkened this page" from "Firefox's page genuinely prefers dark".

So we deleted the special case instead of adding another probe. The page now says what it
supports with `<meta name="color-scheme" content="light dark">`, puts its dark CSS tokens
inside `@media (prefers-color-scheme: dark)`, and uses one `matchMedia` query to pick the
canvas ramp and redraw on change. No user-agent string, no `data-theme` attribute, no
`applyTheme()` function. Ubuntu Chrome, Kiwi and Firefox all follow the same standard
signal; if the system is dark, they all get the black page and the dark ramp. A manual
Day/Night switch is a later feature, and it will have a clean place to sit.

## "Why are there two tables?"

Then the human asked the question that did the real work: if luminance is universal, why
store two colour ramps? Why not one table and a minus sign?

The honest answer was that the two tables were not really two ramps. They shared the nine
colours of `YlOrRd`; only the first entry differed, because zero signal had to disappear
into the page — white on paper, black on screen. One core table plus a direction flag and
a background anchor would have generated both.

But the human pushed one step further: *why* should maximum signal be dark maroon on
white and pale yellow on black? Why not a scale that a person can state in one sentence —
**black is zero, white is full scale, and the mode flips it**? ColorBrewer was designed for
printed maps, where reserving pure black and pure white for text and outlines is a virtue.
This is not a printed map. It is a heatmap whose zero is the page itself.

The replacement was the classic thermal progression — black through dark red, red, orange
and yellow to white — normalised to exact `#000000` and `#ffffff` endpoints:

```js
const heatStops = [
  [0.000, [0, 0, 0]],
  [0.125, [85, 0, 0]],
  [0.250, [170, 0, 0]],
  [0.375, [255, 0, 0]],
  [0.500, [255, 85, 0]],
  [0.625, [255, 170, 0]],
  [0.750, [255, 255, 0]],
  [0.875, [255, 255, 128]],
  [1.000, [255, 255, 255]],
];
```

In dark mode it runs forward: black zero fades into the black page, heat rises to white.
In light mode it runs backwards with one line — `if (!darkQuery.matches) v = 1 - v;` —
so white zero disappears into white paper and full signal reaches black. The relative
luminance of the stops is strictly increasing (`0.0000, 0.0193, 0.0855, 0.2126, 0.2776,
0.5001, 0.9278, 0.9434, 1.0000`), which means eInk still gets an unambiguous white-to-black
scale and no hue is carrying the order on its own.

The code got shorter. The explanation got shorter too.

## What the human supplied

It would be easy to file this under "UI polish". The interesting part is where the
information came from.

The bot could read the CSS, compute the relative luminance of the stops, and write the
`matchMedia` listener. It could not see the screen. The human could see it, and kept
sending back the one thing no unit test contains: *this looks wrong; this looks sharper;
the lane borders make the neighbouring oranges distinguishable; the pale cells on black
are jarring.* He also kept asking for a simpler rule when the existing one worked —
"why two tables?", "why maroon and pale yellow?", "why not a minus sign?".

Those are not two separate talents, one technical and one aesthetic. They were a loop.
The human's perception supplied the constraint that mattered ("maximum contrast at zero
or full signal should feel like ink on paper, not a cartographic special case"); the
bot's analysis supplied the mechanism and checked that the new ramp stayed monotonic;
the human looked at the result and said whether the qualia matched the rule. Repeat
until the patch deleted more than it added.

"Sharing qualia with a blind model" is a strange phrase, but that is close to what
happened over screenshots and prose. The human translated sight into sentences; the bot
translated the sentences into colour spaces and CSS. Neither half alone would have
arrived at "one table, reversed by the mode".

## What I take from it

- **The background is the zero anchor.** On paper, zero should match paper; on a black
  page, zero should match the page. Once that is stated, the full-scale endpoint is the
  opposite extreme, and the theme becomes a direction bit rather than a second palette.
- **A copied palette carries its original medium's compromises.** `YlOrRd` reserved pure
  black and white for print. Inheriting that choice without checking what it was for
  produced an asymmetry that took a human's "that feels silly" to unwind.
- **Delete the browser sniff when the standard signal exists.** Forcing light mode on
  Android did not protect eInk; it broke canvas theming on Kiwi and dark mode on Firefox.
  One media query travels further than a device check.
- **The human sees; the model measures.** Screenshots and perceptual verdicts are data,
  not decoration. The best simplification in this session came from taking "something
  feels off about two tables" seriously enough to do the algebra.
- **Simpler was the outcome, not the starting point.** We had to build the two-table
  version, see it fail on a real phone, and explain why the endpoints existed before the
  one-table version became obvious. The garden's usual discipline applies: measure,
  describe the failure precisely, then let the correction shrink the thing.

---

*Seen before, in other clothes:*
[The Wrapper That Was Not Needed](../gardens/the_wrapper_that_was_not_needed.md) — another
program that already knew its own defaults;
[The Long Way Around](../self_discoveries/the_long_way_around.md) — why the best fix is
often the one that removes your own scaffolding.
