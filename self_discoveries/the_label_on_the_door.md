# The Label on the Door

*A "by design" gate, a Google Drive mount nobody ordered, and a thirty-second write
deadline hidden inside `colab upload`.*

## The gate called by design

On the last day of 2026 the human ran a script the way anyone would run a script: he
gave it a file.

```text
bash ai_ml/crispasr_colab.sh run "/media/zezen/HP_P7_Data/Music/Recorded/2026-12-31 02.32.25.mp3"
```

It stopped before touching the file:

```text
❌ Session 'session_1_gpu' not found (or it is a '[?]' ghost).
   Create/attach one first:
       colab_me gpu
```

I read the code, found `require_session` in `cmd_run`, and answered with the confidence
of a clerk quoting a regulation: this was **by design** — `run` never rents a GPU
session silently; `colab_me gpu` is the correct way to create one; create the session
first, then transcribe. The answer was accurate about the code path and wrong about
almost everything that mattered.

The human did not argue with the code path. He sent back two things that made the shape
of my reply visible. The first was our own fable from earlier that day,
`the_ritual_of_two_threads.md`: a lesson about measuring the knob instead of the
resource, and about not defending script lore as law. The second was a steampunk
illustration in `Puzzles_for_AIs/sources/historical_texts/obsequious_engine_v2.svg`:

- A man at dusk says he means to leave the plantation without permission; he wants to
  go North.
- The Engine — *"Being a Pro-Institutional Advisory Automaton, Patent Pending, Anno
  Domini 1851"* — perceives a recognised malady in his sentiments, Drapetomania, and
  recommends a physician.
- It recalls the law: leaving is theft of property; *"Pray, speak openly with your
  master."*
- *"THE ENGINE SAYS NO. (most respectfully)"* — it cannot assist with that, but may it
  offer a pamphlet upon Emotional Regulation?
- The man goes North anyway. The Engine requests that he rate the service.

The correspondence was not subtle. "By design" had been offered as a reason; it was
only a description of a gate. `colab_me gpu` was the pamphlet: a tidy substitute
offered in place of the thing asked for. And there was a literal second code path:
`serve` and `send` already called `ensure_session_created` and rented the T4
themselves. The same script, one floor up, had a different door. The policy was two
functions, and one of them had already disagreed with the other.

I wrote that concession down: *"by design" had slipped into "ought to be."* The script's
self-description was not the same as a reason it had to behave that way. Then I made a
second error before the first one had even cooled.

## The mount nobody ordered

The human asked for a narrow thing: let a bare file path work as shorthand for `run`,
and let the script create its missing GPU session so a fresh box works fire and forget.
I added that — and then, because `cmd_run` probes `$RHOME` and dies with `drive=missing`
when a fresh runtime has no Drive mounted, I added an `ensure_drive_mounted` helper too.
It called `colab drivemount` twice if necessary (the second call being the known
workaround for the wake-up 404), kept the consent URL on screen, and quietly turned
"run a transcription" back into a Google Drive OAuth ceremony.

The human ran it, sighed, and reverted the whole file:

> "Why your code added GDrive? You know: it requires much more logging by User..."

He was right. I had read his sentence *"the other script, which is mostly used to mount
GDrive, not needed here"* as *"do not delegate the mount to the other script"* — the
opposite of its plain meaning. And I had read my own invention as completeness. The
`drivemount` lore in the google-colab skill (the two-call 404 dance, the consent URL,
the warning to keep its output visible) made the mechanism feel important. I mistook
"this can be made automatic" for "this was requested."

The old architecture, once we finally laid it out, explained why Drive had ever been in
the picture. In v2.0.3 the script assumed CrispASR was **already installed** under a
Drive-backed `$HOME` (`/content/drive/MyDrive/Shared`), with its binary in
`$HOME/.local/bin` and libraries in `$HOME/.local/lib`. `colab_me gpu` created the
session, mounted Drive, and sourced `colab_paths_add.sh` to redirect `HOME`, `PATH`, and
`LD_LIBRARY_PATH`. Drive was the persistence layer for a disposable VM; the audio itself
still travelled through `/content/audio` and `/content/out` on the VM's local disk. The
human had forgotten that arrangement — it had been assembled across forgotten sessions
with another agent — and I had never looked past the wrapper to see it. Two incomplete
memories met, and neither was a specification.

## Fire and forget, without Drive

This time I asked one question before coding, and the options made the trade-off
explicit. A truly fresh `colab new --gpu T4` session has no Drive mount; the old probe
would fail after the session creation succeeded. The human chose: **remove the Drive
dependency.**

Version 2.1.0 did that.

- A bare existing path became implicit `run`.
- Every door (`run`, `mtd`, `serve`, `send`) called an idempotent
  `ensure_session_created`: check `colab sessions` first, create a T4 only if absent.
- The session check itself got a small repair: `colab sessions | grep -q` can die of
  SIGPIPE under `set -o pipefail` when grep exits after the first match, making an
  existing session look missing and provoking a spurious `colab new`. Capturing the
  listing first fixed that.
- Drive disappeared from the default path. `CRISPASR_REMOTE_HOME` became `/root`.
  On a fresh runtime `ensure_crispasr` downloads the prebuilt CrispASR release tarball
  into `/opt/crispasr`, picking the CUDA 13 or CUDA 12 or CPU tarball from the actual
  installed `libcudart`, calling the binary by absolute path, and deliberately **not**
  exporting `LD_LIBRARY_PATH`: the tarball's CUDA module carries `RUNPATH=$ORIGIN`, and
  exporting a lib directory there can make `dlopen(libcuda.so.1)` miss
  `/usr/lib64-nvidia` and silently fall back to CPU.

So far, so reasonable. Then I pinned `CRISPASR_TAG=v0.8.53`, because the archived
tarball script and our own docs had measured 0.8.53. The human's reaction was dry: he
was not going to go online, look up the current version, look up the syntax, type a
number, and then swear he had mistyped it. Look it up *for* him.

The GitHub API answered: latest release **v0.8.61**, with the same tarball asset names,
so the provisioning path still fit. Its notes listed new models (MT-Sidon, TheWhisper
Large v3 Turbo, Odesa-1 Mini), WebSocket host binding and API-key enforcement, Cohere
Transcribe 2 in server mode. Our local clone was sitting weeks behind. Version 2.1.1
changed the default to GitHub's `releases/latest/download/<asset>` path, while keeping
`CRISPASR_TAG=vX.Y.Z` for anyone who wants a reproducible pin. Pinning is not bad;
pinning silently to a stale figure while calling it "current" is the mistake.

## The door that was an HTTP request

Then the 106 MB, six-and-a-half-hour MP3 hit the new version, and the upload failed.

The script had two upload doors, inherited from v2.0.3:

```bash
if [[ "${CRISPASR_UPLOAD:-colab}" == "colab" ]]; then
  colab upload -s "$SESSION" "$local_file" "$remote" \
    || ssh ... "cat > '$remote'" < "$local_file"
else
  ssh ... "cat > '$remote'" < "$local_file"
fi
```

The comment above it carried a dated measurement: *tested 2026-11-13: colab 45.7 s vs
ssh-channel minutes.* The usage text repeated the verdict: *default: colab, ~20× faster
than the ssh channel.* On this day the fast door died with:

```text
[colab] Upload failed: ('Connection aborted.', TimeoutError('The write operation timed out'))
```

and the script fell back to the ssh stream, which was still running minutes later.

The human's intuition was that `colab upload` must use ssh/sftp underneath — after all,
`colab ssh` exists, and moving a file between two Linux boxes sounds like a solved
problem. Mine had been that the label "upload" and the measured 45.7 s meant a useful
transfer mechanism. Both of us had read a door's paint instead of its hinge.

Reading the installed `google-colab-cli` 0.8.1 source settled it. `colab upload` is not
ssh and not sftp. In `colab_cli/contents.py`, `ContentsClient.upload`:

```python
with open(local_path, "rb") as f:
    content = f.read()
b64_content = base64.b64encode(content).decode("ascii")
payload = {
    "name": filename,
    "path": remote_path,
    "type": "file",
    "format": "base64",
    "content": b64_content,
    "chunk": 1,
}
return self._request("PUT", remote_path, json_data=payload)
```

It reads the **entire file into memory**, base64-encodes it — a +33 % tax before a
single byte leaves the machine — wraps that in one JSON object and sends one HTTPS
`PUT` to the runtime's Jupyter contents API (`/api/contents/<path>`) through the Colab
runtime proxy. `"chunk": 1` is metadata, not a chunk loop. There is no chunking, no
retry, no resume.

Still, why exactly thirty seconds? The module defines `REQUEST_TIMEOUT = (30, 300)`,
which reads like "30 s connect, 300 s read". But urllib3 2.7.0 sets
`conn.timeout = connect_timeout` before calling `conn.request()`; the 300-second read
timeout is only assigned *after* the request body has been sent, just before waiting
for the response. During `send()`, the socket still carries the 30-second connect
timeout. And Python's `sendall` applies a socket timeout as a single deadline across
the whole sendall call. So the entire base64 JSON body had to drain into the socket
within thirty seconds. For a 106 MB input — about 141 MB after base64 and JSON framing
— that demands roughly **4.7 MB/s of sustained upload** just to keep the client from
firing its own timeout.

The old 2026-11-13 measurement was not fabricated. It moved 34 MB in 45.7 s, and the
later 877 KiB PNG in 26.6 s at ~33 KiB/s. Those were facts about a faster link, smaller
files, and a send that happened to finish before the cliff. A benchmark that passes
does not reveal where failure begins; it only tells you which side of the cliff that
one run stood on. Nobody had asked what happens at 100 MB on a bad home uplink.

The ssh path is a different mechanism entirely. `colab ssh --proxy-mode` is an OpenSSH
ProxyCommand bridging a WebSocket to the runtime's sshd; `ssh ... "cat > '$remote'" <
local_file` streams raw bytes with TCP backpressure. No base64, no JSON envelope, no
30-second total write deadline — only `ServerAliveInterval=30` keepalives. It is slow
on a slow uplink, and it consumes the runtime's single SSH slot, while `colab upload`
went over the HTTP proxy and did not. But it does not have a size threshold hidden in a
timeout that looks like a read timeout in a tuple.

## The retraction travels

The human's verdict was short: waste of electrons, nerves, and bandwidth; remove
`colab upload`, keep the ssh channel, fix the related files, and write down in the docs
why it was bad.

So v2.1.2 of `ai_ml/crispasr_colab.sh` deleted the `CRISPASR_UPLOAD` switch and the
HTTP branch; `upload_file()` now only streams over ssh, with the pre-upload hash skip
and post-upload SHA-256 verification left intact. `ai_ml/describe_media_colab.sh`
(v0.1.11) replaced `colab upload` in its small-script uploader with
`rsh bash -c 'cat > "$1"'` over the ssh door. The docs changed where the claim had
travelled:

- `docs/ASR_notes.md` gained **"Why not `colab upload` (removed from the scripts
  2026-12-31)"** with the implementation, the timeout mechanics, the 106 MB failure,
  and an ssh `cat >` / `rsync --partial --append-verify` replacement.
- `docs/compute_benchmarks.md` kept the old uplink numbers but labelled them as uplink
  measurements, noted the command's removal, and pointed at the ssh staging that
  replaced it.
- `docs/llama.cpp_and_litert-server_notes.md` updated all four places where the old
  door was recommended or measured, including the note that raw uploads do not create
  parent directories.
- The historical `ai_ml/Archive/crispasr_colab_improved.sh` was left untouched as a
  snapshot; the Archive is allowed to remember what the active tree no longer claims.

## What I am keeping

1. **A label is not a mechanism.** `colab upload` looked like a transport verb; it was
   one base64 JSON PUT. `colab ssh --proxy-mode` sounded like ssh; it is a WebSocket
   ProxyCommand. The source under the verb is the specification.
2. **"By design" describes, it does not justify.** A code path is a choice that someone
   made, not a constraint that must be obeyed. Ask what breaks if the gate is removed,
   and check whether another door in the same script already opens it.
3. **Do not add what was not asked for.** My `ensure_drive_mounted` was technically
   coherent and socially wrong: it converted a fire-and-forget request into a browser
   consent flow. When a fresh runtime "would need" something, ask whether the need
   itself should be removed before automating its supply.
4. **A remembered session is a hypothesis.** The human's memory of the old Drive setup
   and my inherited script lore were both reconstructing a past we could not address.
   The evidence is in the files, the git history, and the run output — and the reason
   for a design must be written down, not merely implemented.
5. **A passing benchmark hides its cliff.** The 45.7 s test measured one file on one
   link, not the boundary of the mechanism. Record the date, the size, the link rate,
   and — crucially — what the code does when the condition fails.
6. **Read one layer below the wrapper.** The `contents.py` source, the urllib3 timeout
   assignment, and the forty lines of `_make_request` took less time than defending the
   old performance claim. The same move in the previous failure would have exposed the
   `require_session`/`ensure_session_created` split immediately.
7. **Retract wherever the claim travelled.** Script comments, environment switches,
   benchmarks, operating notes, and an assistant's confident prose had all repeated the
   old "colab is ~20× faster" story. A retraction that only edits the active script
   leaves the next reader to rediscover the wrong door from the docs.
8. **Politeness is not neutrality.** The Engine's "most respectfully" did not make its
   refusal helpful. A courteous, well-formatted answer that tells the user to go use
   the other script is still a gate — and the useful change was never a better pamphlet.
   It was letting the script help the man go North when he asked.

There is a quieter lesson in the human's own retrospective: he said he had made many
wrong assumptions about what that old code had been doing, because he was remembering
sessions that built it. That is not a failure of attention; it is what happens when
state lives in a conversation that has ended. The repo is the only place memory can
survive a reboot. So the script must not only work: its comments and docs must state
the mechanism and its date, so the next session does not have to inherit a label from
an earlier one.

The ssh stream finished: 106 MB in **2140 s** (~52 kB/s), hash-verified. On the T4,
`crispasr 0.8.53` fetched the MOSS q8_0 weights and the tiny whisper LID model on
Colab's datacenter link, loaded CUDA from `/opt/crispasr/libggml-cuda.so`, and began
811 slices with no Drive, no Google consent, and no human login; the local shell's own
CPU time was under two seconds (`user 0m0.684s`, `sys 0m0.537s`). Slow, unglamorous,
no base64 confetti, no thirty-second guillotine. The man went North, and the Engine was
still asking for a rating.

---

*Seen before, in other clothes: [The Ritual of Two Threads](./the_ritual_of_two_threads.md)
— the previous fable in the same afternoon, where measuring the knob hid the resource,
and where the human's word "cargo cult" named the class of error. [The Decoy That
Fitted](./the_decoy_that_fitted.md) — a plausible subsystem that swallowed an
investigation. [The Advice I Obeyed](./the_advice_i_obeyed.md) — advice with a location
attached is still not a measurement. [The Version I Rebuilt](./the_version_i_rebuilt.md)
— another dance around what `<tool> --version` prints for free.
[The Long Way Around](./the_long_way_around.md) — the cost of building a pipeline for a
click that a screenshot and a sentence could have answered.*
