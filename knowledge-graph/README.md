# Knowledge Graph

Structured learnings, concepts, and cross-linked notes — the connective tissue
of the garden.

## Notes

- [The Ramp That Ran Backwards](./the_ramp_that_ran_backwards.md) — a live sound-event
  heatmap that needed theme awareness and an eInk-safe monotonic luminance ramp: why an
  Android user-agent gate left Kiwi's canvas pale on a black page, how
  `prefers-color-scheme` and `color-scheme` replaced the browser sniff, and how a human's
  push for a common-sense scale ("black is zero, white is full, flip it for light mode")
  collapsed two asymmetric ColorBrewer tables into one symmetric thermal ramp reversed by
  `v = 1 - v`. A note on what humans see and bots measure.
- [The Model That Read Its Own Press](./the_model_that_read_its_own_press.md) — asked to
  search for its own reputation, a DeepSeek V4.1 Flash 1214 snapshot fell back from a
  `HTTP 402` websearch tool to Hacker News Algolia, the Hugging Face model card, DeepSeek's
  release note (and its raw `.md` twin), and OpenRouter pricing: MIT weights, 1M context,
  384 routed experts, vendor benchmarks run under the Claude Code harness, 2,375-point HN
  release thread, $0.02/$0.10 per M on OpenRouter, and a 121T-token/week popularity caveat.
  Includes the user's "very good" field verdict from the Apport/input-remapper session
  (~200k cumulative tokens across one visible turn), a disclaimer against self-praise, and
  the recipe for auditing a model's press.
- [The Crash That Arrived Six Days Late](./the_crash_that_arrived_six_days_late.md) —
  a December 28 Apport dialog carried a December 22 crash: why the internal `Date:` beat
  the notification, how udev's coldplug `input-remapper-control --command autoload` hit
  dasbus before `/run/dbus/system_bus_socket` existed while the early-boot guard was dead
  code (`options.command` is a `str`, `Commands.AUTOLOAD` an enum), why upstream #1396
  was five weeks old and still absent from Debian's 2.2.1-1, and how the GNOME 46
  Startup Applications binary was resurrected under `/usr/local` on GNOME 51 with a
  GSettings schema shim and one hard-coded UI file after Ubuntu dropped
  `gnome-startup-applications` for GNOME 49's control-center replacement.
- [The Shader That Would Not End](./the_shader_that_would_not_end.md) — a 2021
  Revision demo ran at ~10 fps on a 15 W 2018 laptop once Wine's builtin
  `d3dcompiler_47` was replaced with Microsoft's native DLL beside the `.exe`:
  a black window plus `Unimplemented swap effect 0x2` led through DXVK's
  `VK_ERROR_DEVICE_LOST`, an i915 `GPU HANG` reset loop, and a lavapipe run that
  timed out on pure CPU — proof the shader itself never terminated. Includes the
  AD 2026 recipe for modern Windows demos under Wine on modest notebooks.
- [The Order That Was Never Row-Major](./the_order_that_was_never_row_major.md) — three models
  tried to stitch one 238-tile newspaper page: one had the mechanism, one built the working
  scraper, two shipped a scrambled page with a confident story about Google having changed the
  format. The tiles were always in 3×3 blocks, the old bash script that got dismissed already
  said so, and the yardstick was a `src` field one request away — plus the two smaller versions
  of the same mistake the author made afterwards (a lossy PDF, then a black page from pasting
  palette tiles into a palette canvas) and the yellow search highlights discovered baked into
  the tiles.
- [Native Binaries Shipped Through npm](./native_npm_binaries.md) — how a JavaScript
  launcher finds a compiled payload, why an unusual platform name breaks it twice, and
  how to extend it without building an emulator that was never needed.
- [PairIP: The Gate Is One Attribute](./pairip_one_attribute.md) — how Play's licensing
  wrapper attaches to an APK, why repointing one manifest attribute disarms it, and the
  AXML/ZIP/signature mechanics that have to be right for the result to install.
- [The Four Gates of an MCP Server](./mcp_migration_gates.md) — why connecting a tool server
  fails in four different ways that all look alike: the code runs, the client knows about it,
  the process can see what it needs, the provider accepts who is calling — and the recipe
  that tests them in the right order.
- [Who Owns the Quota](./who_owns_the_quota.md) — why an API can be enabled in one project and
  still be refused by another: the credential names the project, three walls mask each other,
  and "this app is blocked" is a fact about the caller, not the account.
- [The Alarm That Was Silently Dropped](./vendor_alarm_firewall.md) — a vendor ROM that
  filters `AlarmManager` against a static allowlist, why the app still logs success, why the
  Doze whitelist and the vendor's own "app freeze" UI are decoys, and the broadcast receiver
  that un-restricts a package.
- [One Stray Config File](./one_stray_config_file.md) — a project-scope config silently shadowed
  the global one, so a working server looked broken: name the binary rather than the package,
  read an empty log as a fact about the parent, and audit "which config won?" at step zero.
- [A Passport Is Not a Deed](./provenance_is_not_permission.md) — a disabled Play Store made
  five paid-for-nothing apps declare themselves stolen: why provenance, integrity and
  entitlement are three questions answered as one, why the guard was only ever a name in the
  manifest, and what the phone's memory of an uninstalled app says about identity.
- [The Kill That Named Itself](./the_kill_that_named_itself.md) — a vendor ROM killed one app
  roughly hourly for three days and reported a reason that was a lie: why the log is a
  five-minute memory, why the exit store outlives it, what `o-kill:6` is a receipt for, and
  the single GUI toggle that ended it — verified with a 3.9 GB load experiment rather than
  with silence.
- [The Prompt That Kept Its Receipts](./the_prompt_that_kept_its_receipts.md) — a harness
  announced "Instructions updated: core/codemode, core/mcp-guidance" and nothing had been
  edited: how a system prompt becomes content-addressed layers in three SQLite tables, and
  why "updated" can mean the world changed rather than the human did.
- [The Name That Was Not a Promise](./the_name_that_was_not_a_promise.md) — a frozen
  `whisper-cli` refused to load after ffmpeg was upgraded under it, and "the libraries are
  newer, that shouldn't matter" turned out to be three different promises: a dropped name, a
  changed soname, and a symbol renamed while the soname stayed the same — why the last one
  is unfixable by any link trick, and the reversible patches that bridged it anyway.
- [The Button That Was Never a Key](./the_button_that_was_never_a_key.md) — a watch whose
  buttons never reach the kernel, three probes that prove it (no input node, no `getevent`
  lines, no HID service in the cached SDP), and the on-phone recipe that follows: hook the
  `AudioManager` call inside the vendor app, inject the replacement as a real key through
  root, and build the LSPosed module with `javac`/`dx`/`aapt2` because there is no SDK.
- [The Model That Read the Filenames](./the_model_that_read_the_filenames.md) — a 4B LiteRT
  model answered "Argument list too long" in 0.2 s and then described four empty files as its
  "necessary React components": the four walls that actually bound a local model (131 071-byte
  argv, a 4096 default mistaken for a ceiling, 18.4 tok/s prefill, 3.6 GB of weights), the
  timing formula that predicts a run within 8 %, why a model's confidence is uniform while its
  evidence is not, and the seven feeding rules — no binaries, rescue text hidden behind a
  binary rename, overview before sample, squeeze the per-file boilerplate, cut head and tail,
  and write down the reading conventions a human applies without thinking.
- [The Post-Mortem That Read Like a Diagnosis](./the_post_mortem_that_read_like_a_diagnosis.md) —
  a WebGPU demo reported fifteen failed shader compiles when the GPU process was already dead:
  why every layer rewrites a failure into its caller's vocabulary, why the browser's own
  suggested `--ozone-platform=x11` switch merely moved the work to a software Vulkan fallback
  (0.2 fps, four cores pegged) instead of fixing anything, the four-row matrix that isolated
  `shader-f16` + `subgroups` as the fatal *pair*, the Apple user whose banner was WebKit's
  WGSL→Metal translator miscompiling an `atomicMax` it had lowered into a compare-exchange
  loop, and the one-line adapter probe that ends every argument in this class.

