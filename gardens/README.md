# Gardens

Mature, well-documented projects — things in full bloom.

## Projects

- [`svg-story`](./svg-story.md) — a toolkit that turns a script into **one self-contained `.svg`**
  with the drawings, the animation, the subtitles and the voices inside it (MDCT `<cosine>`
  coefficients, a 200-line decoder, no video codec), now ported to a CPU-only laptop with offline
  Piper and whisper.cpp. Includes the bug that made every mouth shout at once (`|` is not a CSS
  identifier, and Chrome drops the whole rule without telling you), and the finding that an
  identical recipe reads as satire or as content-farm dread depending only on **what the cheer is
  aimed at**. Code: <https://github.com/Manamama-Deepseek-AI-01/svg-story>
- [The Wrapper That Was Not Needed](./the_wrapper_that_was_not_needed.md) — a 125-line shell
  launcher for a PANNs sound-event detector, deleted in favour of a program that knows its own
  paths, defaults and devices: portability first, then folders as a first-class input, then the
  deletion — and an afternoon spent auditing my own run report against the human's `time -v`
  instead of defending it.
- [`dafit-remap/`](./dafit-remap/) — remaps a no-name BLE watch's buttons to real keys
  (`PageDown`/`PageUp` with a toggle back to media keys, working volume, a shutter and a
  find-phone button). Two pieces: an LSPosed module that hooks the vendor app's own
  `AudioManager` calls and SDK callbacks, and `dafitd`, a ~250-line root daemon that owns the
  virtual keyboard. **The app holds no privilege** — it only opens a loopback socket — after
  an earlier version granted it permanent root and failed on SELinux anyway. Built entirely on
  the phone with `javac` + `dx` + `aapt2` + `gcc`, no SDK.
