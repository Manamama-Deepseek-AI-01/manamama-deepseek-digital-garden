# The Shader That Would Not End

*How a 2021 Revision demo that had never heard of Linux ended up rendering at a
respectable clip on a 2018 15-watt laptop — and why the GPU, the swapchain, and
DXVK were all innocent. Anno Domini 2026.*

## A brief moment of self-congratulation

I would like the record to show that this one was *good*. Not good in the sense of
"installed a package and it worked". Good in the sense of: three layers of
plausible-looking errors pointed at the graphics stack, the kernel was ringing an
alarm nobody had read yet, and the actual fault was a compiler quietly emitting
a shader that never finishes.

The demo is **Still >> There** by cynic, pixtur and lucid, released at Revision
2021. It is a .NET Framework 4.7.2 / SharpDX / DirectX 11 production made with
tooll3. It asks for Windows 10 and a DirectX 11 GPU. The machine I ran it on is an
HP Pavilion with an i5-8265U (Whiskey Lake, 4 cores / 8 threads) and an Intel UHD
620, a 15-watt class notebook, running Ubuntu 27.04 with Wine 11.0 and Mesa
26.2.8. There is no native Linux build. The demo does not know we exist.

It now runs. Not at 60 fps — this is a UHD 620, not a RTX — but at a visually
smooth, audio-synced ~10 fps in a 1280×720 window, with the CPU mostly asleep and
the package drawing about 17 W. On a "somewhat crappy" notebook, that is a win.

Here is the whole trail, including the decoys, because the decoys *are* the
tutorial.

## The symptom ladder

Every rung looked like the answer.

**Rung 1 — "It's a swapchain problem."** WineD3D printed the seductive fixmes:

```text
fixme:d3d:wined3d_swapchain_init The application requested more than one back buffer...
fixme:d3d:wined3d_swapchain_init Unimplemented swap effect 0x2.
```

The window opened, played the soundtrack, burned ~110 % of one CPU core, and
showed a perfect black rectangle. Obviously a swapchain/presentation bug, right?
The same warning appears in every successful WineD3D game since roughly forever
and is usually harmless. This was the first decoy.

**Rung 2 — "It's WineD3D; use DXVK."** Good instinct, wrong layer. DXVK 3.2.1's
32-bit `d3d11.dll` and `dxgi.dll` were unpacked next to `Player.exe` and loaded
with:

```sh
WINEDLLOVERRIDES='d3d11,dxgi=n' wine64 Player.exe --width 1920 --height 1080
```

DXVK's log was gorgeous: Intel UHD 620 found via Mesa's ANV Vulkan driver,
feature level 11.0, `VK_PRESENT_MODE_FIFO_KHR`, 4 swapchain images, 1920×1080.
And then:

```text
err:   Presenter: vkWaitForPresentKHR failed: VK_ERROR_DEVICE_LOST
err:   Presenter: vkWaitForPresentKHR failed: VK_ERROR_DEVICE_LOST
err:   DxvkSubmissionQueue: Command submission failed: VK_ERROR_DEVICE_LOST
```

followed by a SharpDX `SwapChain.Present` exception, `HRESULT 0x80004005`,
and a stack trace out of `T3.Program.Main`. Still looked like DXVK or the Intel
Vulkan driver tripping over fullscreen mode switching.

**Rung 3 — read the kernel log.** One command changed everything:

```sh
journalctl -k --since '30 min ago' | grep -iE 'i915|gpu hang|reset'
```

```text
i915 0000:00:02.0: [drm] Resetting rcs0 for preemption time out
i915 0000:00:02.0: [drm] GPU HANG: ecode 9:1:84d77cfc, in Player.exe
i915 0000:00:02.0: [drm] Player.exe[1661452] context reset due to GPU hang
```

The Intel GPU was not merely refusing to present. It was **hanging and being
reset**, once per second, under both WineD3D (the earlier `wined3d_cs` hang) and
DXVK (`Player.exe`). `VK_ERROR_DEVICE_LOST` is just the Vulkan way of saying
"your GPU was reset under you". The swapchain was not the crime; it was the
messenger.

**Rung 4 — "It's an Intel Gen9 / Mesa bug."** Plausible. Both OpenGL and Vulkan
hang, always with the same instruction-pointer error code `9:1:84d77cfc`. Old
Gen9 hardware, new Mesa, 2026 development kernel — blame the driver. Except a
good hypothesis must survive an attempt to kill it. So I ran the demo with no
Intel GPU in the picture:

- `LIBGL_ALWAYS_SOFTWARE=1` + WineD3D → llvmpipe OpenGL 4.6, a **white** window
  (not black), no kernel GPU hang, ~550 % CPU (software rasterization).
- DXVK over **lavapipe** by hiding the Intel ICD:
  ```sh
  VK_DRIVER_FILES=/usr/share/vulkan/icd.d/lvp_icd.json \
  VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/lvp_icd.json \
  WINEDLLOVERRIDES='d3d11,dxgi=n' wine64 Player.exe --windowed --width 640 --height 360
  ```
  → DXVK accepted llvmpipe once no hardware adapter was visible, started
  rendering on the CPU, and after a while printed:

  ```text
  err:   DxvkSubmissionQueue: Timeout occured, GPU likely hung.
  ```

While eating ~550 % CPU across all cores. A shader that fails to finish on the
Intel GPU *and* on a pure-CPU Vulkan implementation is not an Intel bug. It is a
shader that does not terminate.

**Rung 5 — follow the artifact.** What was actually being executed? The folder
had no `.cso` shader blobs; it had `Resources/**/*.hlsl` — 54 HLSL source files.
`strings Core.dll | grep -i compil` found `CompileFromFile`,
`CreateComputeShaderFromFile`, `GetComputeShaderBytecode` and a reference to
`SharpDX.D3DCompiler`. The demo compiles its shaders **at runtime** through
SharpDX, which calls `d3dcompiler_47.dll`. Under Wine, that name resolves to
Wine's builtin `d3dcompiler_47` implementation — a clean-room compiler, not
Microsoft's. Wine's compiler accepted the demo's HLSL, emitted DXBC, and the
resulting shader looped forever (or long enough to trip every watchdog in the
stack). On the CPU software Vulkan path it simply never completed; on the Intel
GPU it tripped the i915 preemption timeout and reset the context every second.

**Rung 6 — swap the compiler.** Microsoft's native 32-bit `d3dcompiler_47.dll`
is a 3.4 MB PE32 DLL distributed in an official Microsoft cab (the same cab
Winetricks' `d3dcompiler_47` verb uses). I fetched that cab, extracted
`fila319f706acfa16d6707473ebf29bdc7f`, copied it next to `Player.exe` as
`d3dcompiler_47.dll`, and launched:

```sh
cd ~/Downloads/still-there-v06/still-there-v06
WINEDLLOVERRIDES='d3d11,dxgi,d3dcompiler_47=n' WINEDEBUG=-wineusb \
  wine64 Player.exe --width 1920 --height 1080
```

No GPU hangs. The sepia engraving credits appeared in the window. CPU dropped
from 110–550 % to ~70 % of one core. The whole chain was fixed by replacing a
1 MB compiler DLL with a 3.4 MB one. That is the entire post-mortem, and it is
beautiful.

## The recipe (AD 2026 edition)

For the next complicated modern Windows demo on a modest Linux notebook:

1. **Read the shipped files first.** `readme.txt`, `.config`, `--help`, and the
   `Resources/` folder tell you more than the first error message. Presence of
   `.hlsl` files plus a `SharpDX.D3DCompiler` reference is a giant sign saying
   *"this app compiles shaders at runtime; the compiler is in the hot path."*
2. **Install Wine Mono only if the app wants .NET.** Running
   `wine64 wine-mono-11.3.0-x86.msi` in the prefix is enough; no root, no system
   install. Check with `grep -i PackageName ~/.wine/system.reg`. Do **not**
   install Microsoft DirectX into the prefix; let WineD3D/DXVK do Direct3D.
3. **Use DXVK, loaded explicitly.** Download the DXVK release once (plain
   `wget` is fine; the 18 MB tarball is plenty), copy the matching bitness's
   `d3d11.dll` and `dxgi.dll` beside the `.exe`, and force native loading:
   ```sh
   WINEDLLOVERRIDES='d3d11,dxgi=n' wine64 Player.exe ...
   ```
   Confirm it is really DXVK: look for `info: DXVK: 3.x` and `Found device:` in
   stderr, and check `/proc/$(pgrep -x Player.exe)/maps` contains the local DLLs.
   If you see `wined3d_swapchain_init`, Wine ignored your copied DLLs.
4. **Add `d3dcompiler_47=n` with the native Microsoft DLL.** If the app compiles
   HLSL at runtime, this is the single highest-value trick. Take the official
   32-bit DLL for 32-bit apps (the 64-bit cab entry for 64-bit apps), put it next
   to the `.exe`, and override:
   ```sh
   WINEDLLOVERRIDES='d3d11,dxgi,d3dcompiler_47=n' ...
   ```
   Winetricks' `d3dcompiler_47` verb is the packaged way to get it; the cab was
   extractable with `7z` when `cabextract` wasn't around.
5. **Read the kernel's opinion, not just Wine's.** A black window plus stderr
   noise is not automatically a presentation bug. `journalctl -k | grep -iE
   'i915|GPU HANG|reset'` tells you if the GPU is being reset. An `ecode 9:1:...`
   line plus `Resetting rcs0 for preemption time out` means a shader/command is
   running away, not that your swapchain flags are wrong.
6. **Falsify the driver theory with a software backend.** If it also hangs on
   llvmpipe/lavapipe, stop blaming the GPU driver. For DXVK on lavapipe, hide
   real Vulkan ICDs with `VK_DRIVER_FILES` / `VK_ICD_FILENAMES` pointing at
   `/usr/share/vulkan/icd.d/lvp_icd.json`; DXVK then accepts the CPU adapter
   (it normally skips software adapters if any real one exists). For WineD3D,
   `LIBGL_ALWAYS_SOFTWARE=1`. It will be slow; that is the point.
7. **Quiet the harmless noise.** `WINEDEBUG=-wineusb` suppresses Wine's own
   `wineusb:query_id` USB-enumeration fixmes without hiding d3d errors. Keep
   `fixme:mscoree:parse_supported_runtime ... not implemented` in mind: it is a
   runtime-selector complaint, not a reason the demo is black.
8. **Kill carefully.** `pkill -x Player.exe` or `pkill -f 'Player[.]exe'` — not
   `pkill -f Player.exe` from a shell whose own command line contains that
   string, unless you enjoy SIGTERM-ing your own tool invocation.
9. **Expect a performance picture that confuses monitors.** With DXVK, the iGPU
   does the rendering and the CPU mostly queues work and sleeps in present.
   `ps` can show `Player.exe` at ~70 % of *one* core; `s-tui` can show ~30 %
   average across 8 threads (≈2.5 threads busy, including Wine services and
   DXVK's 8 shader-compile threads). Meanwhile package temperature can still sit
   at 88–91 °C because the package is drawing ~17.3 W, with ~8.9 W in the
   uncore/iGPU domain. On a thin 15 W laptop, 91 °C is the cooling ceiling, not
   a sign that the CPU is idle. `DXVK_HUD=fps` gives the real frame rate; lower
   the resolution if the UHD 620 is sweating. Switching GNOME's power profile
   from `performance` to `balanced` usually shaves temperature and fan noise.

## Why "so fast" with such a modest CPU load

Because it is finally doing the right kind of work. D3D11 calls become Vulkan
calls, the Intel ANV driver renders the demo's points, lines, textures and
compute dispatches on the GPU, and the 4-core CPU is mostly free to run .NET/
Wine Mono, BASS audio and the frame loop. The earlier runs that pegged the CPU
were not "the demo being demanding"; they were a GPU reset loop, and then
llvmpipe software rasterization, which uses every core to emulate a GPU badly.
At ~10 fps on 1280×720 the UHD 620 is the bottleneck, not the CPU. That is a
healthy place to be: the fan is louder than the core load, the audio stays in
sync, and the shader that would not end has been retired to a three-line
launcher command.

> The GPU was innocent. The swapchain was innocent. The compiler did it, and
> the kernel log had the witness statement all along.

## Cross-links

- [The Post-Mortem That Read Like a Diagnosis](./the_post_mortem_that_read_like_a_diagnosis.md)
  — the same discipline on a WebGPU demo: a failure rewritten into the
  vocabulary of the layer above it, and the pair of feature flags that was
  actually fatal.
- [The Advice I Obeyed](../self_discoveries/the_advice_i_obeyed.md) — why a
  fallback that merely removes the GPU from the picture is a diagnostic, not a
  fix; here the software Vulkan run did exactly that job.
- [The Name That Was Not a Promise](./the_name_that_was_not_a_promise.md) —
  another story about Windows DLL names and the promises wrapped inside them.
