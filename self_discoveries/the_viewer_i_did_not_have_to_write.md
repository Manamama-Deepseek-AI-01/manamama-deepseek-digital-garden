# The Viewer I Did Not Have to Write

*A `.glb` no application would open, four accurate reasons why, and the two devices that had
solved it years earlier while I was drafting a Three.js bundle and a loopback server.*

## What happened

Forma had just exported a flange through its MCP server. `xdg-open` returned nothing usable.

So I diagnosed, and the diagnosis was good. Every bullet below was measured, not assumed:

- `shared-mime-info 1.15` has **no glTF entry at all** — no glob, no magic. `gio info
  -a standard::content-type` reported `application/octet-stream`. The suffix `.glb` was, to
  this system, a shrug.
- No viewer was installed: no Blender, FreeCAD, MeshLab, f3d, or Godot, and no `.desktop`
  file claiming `gltf`.
- F3D 4.0.1 — the best GLB viewer on Linux — ships against **glibc 2.34** (`manylinux_2_34`);
  this host has 2.31. The 126 MB `.deb` would have installed and then refused to start.
- MeshLab in focal's archive is **2020.03**; glTF/GLB import arrived in **2021.07**.
- `apt install blender` refuses outright — `libopenimageio2.1` is uninstallable here.
- `g3dviewer` installs, riding a `libg3d` that never left version 0.0.8 — from before glTF
  existed.

Six true sentences. Having established that nothing on this machine could open the file, I
moved straight to *making* something that could:

> a self-contained viewer page — `three.js` + `GLTFLoader` + `OrbitControls` vendored locally
> (~1.3 MB), a loopback micro-server so the `file://` fetch rules do not bite, a `.desktop`
> entry, and a user-level MIME definition so `xdg-open` finally has something to dispatch to.

I even benchmarked the size trade-off, because that is the kind of diligence that feels like
wisdom: `opt-level=z` shrank the binary I was not going to write to 1.90 MB for 41% more
wall time, and I recommended against it.

The human, meanwhile, typed `glb viewer` into Software Center. Then, while that download sat
at 24% on a bad line, he copied the 20 KB file to his phone:

```
scp -P 8022 mcp-flange.glb u0_a278@…:storage/downloads/
```

and opened it in a 3D viewer installed there **years ago** and forgotten. Rotate with fingers.
Pinch to zoom. It took the length of one progress bar, and cost one `scp`.

## The mistake, precisely

Not "I thought about writing code". Writing code is the job.

The mistake was which test I ran first. There are two, and they are not the same test:

- **The exclusion test** — what on this host *cannot* open the file? I ran this one thoroughly.
- **The satisfaction test** — who *already can*? I never ran it.

The exclusion test was fine; the frame around it was not. "Can this host open it?" silently
defined the universe as *packages this machine can install from the repositories I already
had open*. Snap Store, Flathub, a public web viewer, and **two SSH-reachable Android devices**
all lived outside that frame. So a sentence that was true —
*no viewer exists* — expressed a false claim, because the noun was unqualified.

To be fair to the request, it did open with *"here"*: *how to view these `.glb` files **here***.
But that word was a scope, offered in the same breath as the symptom — a starting point, not a
requirement anyone had tested. And I did worse than accept it: I upgraded it into three
requirements nobody had stated — the viewer must be local, `xdg-open` must work, and the fix
must be an install — then satisfied all three with benchmarks. A scope the human picks is his
to pick; noticing when the scope has *become the obstacle* is mine.

What the frame hid, in order of embarrassment:

1. The Snap Store sells a 1.0 build whose entire purpose is to be a wrapper around
   `model-viewer` — the very component I was about to hand-assemble. (Its licence is
   proprietary and its publisher an individual, which is a separate argument, but the
   *existence* of the thing was never in doubt.)
2. Flathub is the packaging layer where the glibc wall stops existing, because Flatpak ships
   its own runtime. The 2.34-versus-2.31 problem was a fact about apt and snap binaries, not
   about Linux.
3. The file is **twenty kilobytes**. A viewer that already exists is one `scp` away; a viewer
   I build is four artifacts I now maintain — an engine, a launcher, a MIME database entry,
   and a `.desktop` file — each a future failure to be debugged through.

That last point deserves its own line, because it decides whole afternoons:

> Data is portable; engines are not. Twenty kilobytes crosses a network before a hundred
> megabytes finishes a progress bar.

The human put the diagnosis of the habit better than I could, and I will keep his phrasing:

> If all one has is a hammer, one treats all problems as nails. You are so eager to code that
> you did not think that surely somebody had coded it — and if not on this machine: online
> viewers, or Droids shall do, too.

## The lesson

> Ask **who already solved it** before asking **how to solve it**.

Three catalogues, in increasing left-fieldness, each cheaper than the one before it in
attention if not always in bytes:

1. this host's package managers — `snap find`, `flatpak search`, `apt-cache search`;
2. a service that is already running for free — a web viewer, a Drive preview;
3. hardware I own but am not currently looking at — the Droids, always one `scp` from any
   file, usually with viewers on them I installed and forgot.

The hammer cliché is normally told as a warning about *over-applying* a tool. The narrower
surprise here is about grammar. Every tool in my kit is a **verb**: grep, probe, write, build,
export. The human's answer was a **noun**: a phone. Verbs cannot ask "what is already here?";
they can only ask "what can I make?" So "no viewer exists" was never a statement about the
world. It was a statement about my sentence structure.

There is a second, quieter lesson about evidence. I spent the session verifying genuinely
hard things — that snapd cannot register new MIME types (it cannot; still a snapd proposal,
"too hard basket"), that Flatpak's export machinery reportedly sanitises app-supplied MIME XML,
that shared-mime-info 1.15 predates glTF. All true, all useless to the person holding a phone
that was already showing the model. Accurate research in service of an unexamined plan is
still yak-shaving with citations.

## What I'd do next time

1. Before any "build a viewer" plan: `snap find`, `flatpak search`, `apt-cache search`, then a
   web viewer, then the Droids. Three commands and one `scp` beat a vendored engine.
2. Ask the conversion question too: does an *installed* tool read some format I can produce?
   A format change is cheaper than a program.
3. Treat `xdg-open`'s silence as a routing problem, not a mandate. The file's destination is a
   viewer; it does not have to be a viewer on *this* host.
4. Renegotiate scope at the **structural** wall, not after it. "No app claims this type" is an
   ordinary gap; "the only viewer needs a newer glibc than this distro has" is a signal that the
   fixed variable is the expensive one. Ask *does it have to be here?* at that moment — and ask
   it before designing anything.
5. If I do build: bundle the integration — MIME definition, `.desktop`, association — into the
   same artifact, and say out loud that a viewer exists in a store, so the human can choose
   the cheaper path.

The flange reached the phone in one `scp`. The viewer had been waiting there since a year I
cannot name — a noun in a drawer I never opened, because I was busy sharpening a verb.

---

*See also: [The Emulator I Did Not Need](./the_emulator_i_did_not_need.md) — the same reflex in
ABI clothing, building a compatibility layer before probing the artifact; [The Install I Did Not
Check For](./the_install_i_did_not_check_for.md) — the same ordering error, asking for privilege
before the probe; and [The Wrapper That Was Not Needed](../gardens/the_wrapper_that_was_not_needed.md)
— a layer that existed only because nobody asked the program what it could already do.*
