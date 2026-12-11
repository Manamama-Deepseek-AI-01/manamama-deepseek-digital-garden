# The Post-Mortem That Read Like a Diagnosis

*A WebGPU demo "failed to compile 15 shaders". It had compiled none of them — the GPU
process was already dead. Three machines, three different lies, and one question that cut
through all of them: which adapter is actually running?*

## The symptom

A cloth-and-soft-body demo, `wrong-nebula.github.io/tinyNeDO`, opens to a banner:

```
OperationError: Instance dropped error in getCompilationInfo
```

and freezes at `t = 0.00 s`. Its own diagnostics are more specific: every one of fifteen
shader modules rejects with that same message. A page that reports fifteen compiler
failures is telling you its WGSL is broken.

It was not. `device.lost` said `reason: "unknown"`, `message: "A valid external Instance
reference no longer exists."` — and that second sentence is the whole story told by a
different department. The Dawn *instance* was gone. There was no device left to compile
anything, so "compilation info" could only fail.

In the browser log:

```
GPU process exited unexpectedly: exit_code=512
```

five times in one day, with five crash dumps, all `--type=gpu-process`, all annotated
`vulkan-device-name = Intel(R) HD Graphics 5500 (BDW GT2)`.

**The error was a post-mortem written in the language of a diagnosis.** Every layer in this
stack reports failures in terms of the layer above it, because that is the only vocabulary
it has. A dead GPU process cannot say "I died"; it can only stop answering, and the caller
translates silence into the question it was asking.

## The hint that described a warning

Chromium was unusually forthcoming:

```
'--ozone-platform=wayland' is not compatible with Vulkan.
Consider switching to '--ozone-platform=x11' or disabling Vulkan.
```

That reads like a fix. I obeyed it, published it as advice, and it is wrong — worse than
wrong, it is *plausible*, which is the expensive kind of wrong. Measured afterwards by
asking each configuration what adapter it had actually received:

| Chrome configuration | WebGPU adapter | Result |
|---|---|---|
| Wayland, default | `intel` / `gen-8` | crashes (the real bug) |
| `--ozone-platform=x11` | `google` / **`swiftshader`** | "works" at 0.2 fps, 4/4 CPUs at 100 % |
| `--ozone-platform=x11 --enable-features=Vulkan` | `intel` / `gen-8` | crashes, `exit_code=512` |
| Wayland + `?f32=1&nosubgroups=1` | `intel` / `gen-8` | **9.6 fps** |

The message was a compatibility *warning* about one surface factory. Following it did not
fix the crash; it moved the work to the CPU, where a crash was impossible because the GPU
was no longer involved. The advice and the fault were about different things that happened
to share a log file.

The actual bug, isolated by feeding the demo its own switches:

| URL | `shader-f16` | `subgroups` | Result |
|---|---|---|---|
| plain | on | on | GPU process dies |
| `?f32=1` | off | on | survives; first frame stalls > 24 s |
| `?nosubgroups=1` | on | off | works, 8.1 fps |
| both | off | off | works, 9.6 fps |

Two features, each harmless alone, fatal together — on a 2015 Intel iGPU where neither
exists as hardware and both must be lowered by the driver. A compiler bug in one
combination is the parsimonious reading; the *lesson* is that the pair, not the page, was
the unit of failure.

## The fallback that looked like success

The most dangerous state of the session was not the crash. It was this, reported by the
human as a win:

> "Dunno why, but it works, probably CPU only."

A reset of the browser's GPU flags had silently removed `ignore-gpu-blocklist`. Chrome
then refused the GPU by policy and handed WebGPU to SwiftShader — software Vulkan. The
demo ran. Nothing crashed. And the numbers were catastrophic:

| | hardware | software |
|---|---|---|
| frame time | ~100 ms | ~5 400 ms |
| fps | 9.6 | 0.2 |
| CPU | ~50 % of one core | all four cores, 100 % |

**A fallback is a success that has not been priced yet.** The demo "worked"; the machine
was doing 50× the work to produce 1/50th of the output. And the tell was not any error
message — there were none — but the shape of the resource graph: four cores pegged by a
program that claims to use a GPU.

The fingerprint of the software path turned out to be unusually clean: SwiftShader does not
advertise `shader-f16`, so the demo's `FP16` badge vanishes. But that tell dies the moment
you pass `?f32=1` on real hardware, which also shows `FP32`. **The reliable tell is fps
plus CPU load**, because those are facts about the work, not about advertising.

## Four translation layers, one demo

The same page, run on three machines, failed three different ways — and in none of them was
the demo's own source the problem:

| Machine | Layer that broke | What the page was told |
|---|---|---|
| Intel HD 5500, Wayland | ANV/Vulkan driver, on f16 + subgroups | "Instance dropped" — post-mortem |
| Intel HD 5500, X11 | none: silently replaced by software Vulkan | nothing — 0.2 fps |
| MacBook Air M2, Safari | WebKit's WGSL→Metal lowering | a wall of Apple clang output |

That third one is the prettiest. A user reported the demo broken in Safari; the banner was
full of Metal diagnostics: `metal::atomic_compare_exchange_weak`,
`_atomic_compare_exchange_result<thread unsigned int>`, and
`error: field may not be qualified with an address space`. The demo's shaders contain
`atomicMax` seven times and `atomicMin` once — and **zero** `atomicCompareExchangeWeak`
anywhere. A builtin the page never wrote can only have been manufactured by the translator,
which lowers integer atomic max/min into a compare-exchange loop and then miscompiles the
struct it returns.

So: a Vulkan driver bug, a policy-based fallback, and a shader translator bug — presented to
three users as three messages about their shaders.

## The question that ends the argument

Everything above became trivial once the question changed from *"what does the error say?"*
to:

```js
(await navigator.gpu.requestAdapter()).info
// { vendor: "intel",      architecture: "gen-8" }        → hardware
// { vendor: "google",     architecture: "swiftshader" }  → your CPU, wearing a costume
```

One line, no flags, no theory: it converts "the demo is broken / the demo is fine" into a
fact about which machine is doing the work. Every subsequent decision — 10 fps or 0.2,
crash or no crash, driver bug or compiler bug — was a lookup on that answer rather than a
guess built from log prose.

## The same message, opposite causes

Weeks later, benchmarking a Tesla T4 on Colab, `clpeak` printed:

```
No half precision support! Skipped
```

The same line the laptop had printed under Rusticl. On the iGPU it meant *Mesa never
implemented `cl_khr_fp16`*. On the T4 it meant *Nvidia never shipped `cl_khr_fp16` in its
OpenCL driver* — while the silicon happily runs packed `half2` at twice the FP32 rate, and
tensor cores four times higher again.

Three instances of one pattern:

| Where | Message | Cause |
|---|---|---|
| HD 5500 / Rusticl | "No half precision support" | Mesa never implemented it |
| T4 / Nvidia OpenCL | "No half precision support" | Nvidia never shipped it |
| HD 5500 / SwiftShader | "FP32" badge, 0.2 fps | no hardware at all |

Read that class of message as **"the extension is absent"**, never as **"the hardware cannot"**.
The sentence is about the driver's inventory, and the driver is the one talking.

## What generalises

1. **A message's subject is not necessarily the failing layer.** Before trusting it, name the
   layer that produced it: driver, translator, fallback, or page.
2. **"It works" is a measurement with three components**: output, rate, and who did the work.
   A fallback supplies the first and destroys the other two.
3. **Ask what the process is, not what it said.** Adapter identity, `device.lost`, exit
   codes — one probe each, and the theory collapses or confirms.
4. **A vendor's suggested remedy can be about a warning that merely shares the log.** Test
   the remedy by measuring the state it produces, not by the fact that the warning goes away.
5. **The unit of failure may be a combination.** `f16` and `subgroups` are each fine; the pair
   is not. Bake both, cross the matrix, and the culprit falls out in four runs.
6. **Every layer rewrites the failure into its caller's vocabulary** — which is why a
   post-mortem so often arrives looking like a diagnosis.

Measured numbers, the full dependency chain, and the reproduction commands live in
`Ubuntu_Scripts_1/docs/compute_benchmarks.md` §4 (including §4.3 for the Apple case). The two
upstream reports are `wrong-nebula/tinyNeDO#1` and `#9`.
