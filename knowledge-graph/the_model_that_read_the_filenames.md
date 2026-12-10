# The Model That Read the Filenames

*A 4B model on a 7.7 GiB laptop answered "Argument list too long" in 0.2 s and then, when
finally fed, described four empty files as "the necessary React components". Both failures came
from the same place: nobody had checked which of the four walls was actually in the way.*

## The error that lies about its cause

The job was small: feed `git status` plus a staged diff to a local LiteRT model and get a
commit message back. The first run ended like this:

```
---  📊 Diff size: 1698211 chars. Estimated input tokens: ~566070 .
     We are using the maximum tokens value: 849105  ---
--- 🧠 Scribe is thinking (loading gemma-4-E4B-it.litertlm)... ---
litert-lm: Argument list too long

real    0m0,237s
```

A quarter of a second. Nothing had been loaded, no tensor touched, no tokenizer run. And the
obvious reading — "too many tokens" — is wrong twice over: the number was already absurd
(849 105 tokens of KV cache on a machine with 7.7 GiB), and it was not the wall that was hit.

The wall was the kernel: **a single argv string cannot exceed 131 071 bytes** (`MAX_ARG_STRLEN`,
32 pages). Measured on the spot:

```
131071 bytes payload -> OK
131072 bytes payload -> E2BIG
```

The prompt was 1.7 MB, thirteen times over. `--prompt` is a click `TEXT` option in
`litert-lm run` — there is no `--prompt-file`, no stdin form — so the prompt had to travel as
an argument, and it could not.

**Lesson zero: an error message names the layer that complained, not the layer that is wrong.**
`E2BIG` was the kernel, not the model. The token count in the log was a red herring the script
had printed itself.

## Four walls

Any time a local model "does not work", it is worth naming which wall is in front of you:

| Wall | Question | Answer here |
|---|---|---|
| **argv** | can the prompt even reach the process? | 131 071 B per string — the prompt was 1.7 MB |
| **context** | can the model hold it? | 4 096 declared, 32 768 architectural |
| **throughput** | how long will it take? | 18.4 tok/s prefill, 2.7 tok/s decode |
| **RAM** | will it fit? | 3.6 GB weights + dynamic KV cache |

They fail in completely different ways — instant `E2BIG`, a truncated answer, four minutes of
silence, or the OOM killer — so diagnosing without naming the wall produces exactly the kind of
fix that "works" and still gets the answer wrong.

### Wall 1: the kernel says 131 071

Nothing to negotiate. Either the prompt fits, or it is cut, or it travels by another route.
The useful side effect: a hard ceiling in bytes is a blessing for design, because it forces the
question "what are the most informative 120 KB?" instead of "how much can I get away with?".

### Wall 2: `4096` is a default, not a ceiling

`litert-lm describe` reports:

```
Max Context Tokens:     4096
Is Dynamic Context:     YES
Supports Thinking:      NO
Speculative Decoding:   YES
Sampler Temp:           0.00
```

Easy to read as "the model maxes out at 4 096". It does not. In the framework's own schema
(`schema/model_info/model_info.h`) the field is documented as the **default context size**,
taken from `LlmMetadata.max_num_tokens` in the bundle, and `runtime/engine/engine_settings.cc`
uses it only when `--max-num-tokens` is absent. Dynamic context means the caller may choose.

Verified the only way worth verifying: `--max-num-tokens 4608` on a one-word prompt returned
`OK`. One step over the "maximum" and it ran. The same field, in the *embedding* struct three
lines further down, is documented as "the largest context size that can be set" — which is
where the wrong reading comes from; the two comments are not the same promise.

So the model card's 32 k is real, and the bundle's 4 096 is a packing choice. What actually
stops you is the next two walls.

### Wall 3: the clock

Numbers from `litert-lm benchmark`, measured on this laptop:

```
prefill 18.4 tok/s     decode 2.7 tok/s     time-to-first-token 14 s     startup 25-30 s
```

That converts any prompt into a wait, before a single word is written:

```
T ≈ 25 s + prompt_tokens / 18.4 + output_tokens / 2.7
```

| Run | prompt | predicted | observed | user/wall |
|---|---|---|---|---|
| first real draft | 2 920 tok | 3 m 55 s | 3 m 42 s | 2.6 cores |
| second real draft | 3 040 tok | 4 m 22 s | 4 m 42 s | 2.3 cores |

Within 8 % both times. "Suspiciously fast" and "suspiciously slow" both dissolve once the
arithmetic is on the table: 3 000 prompt tokens **is** three minutes, and a 40 k-char diff
**is** twelve.

This is also the honest argument for a small prompt. Not "the model cannot hold more" — the
model can — but "a commit message is not worth nine minutes of prefill".

### Wall 4: RAM

3.6 GB of weights, ~2.4 GB of XNNPACK caches beside them, and a KV cache that grows with
context. On a 7.7 GiB box running a browser, 4 k–5 k tokens of context is the comfortable
zone, and 32 k would be a swap experiment. The cache flag is capacity, not output length:
`--max-num-tokens` is the whole budget — prompt, instructions and answer together.

## What the model actually knows

Here is the part that generalises furthest beyond git.

The first honest draft read well and was wrong in a specific way:

| Claim | Reality |
|---|---|
| "the **Sunrise, Not Delay** puzzle" | the file is `Shadow, Not Delay - A Dialogue.md`; no such document exists |
| "the **full implementation** … **interactive components** (Grid, Cell, Controls)" | those three files are **0 bytes**; App.tsx has no `<input>`, no `<button>` |
| "adds a **new** theory document" | a rename with **zero** changed lines |
| — | 1.5 MB `.glb` and 226 KB `.png` were listed as `Bin` and never mentioned |

Nothing there was a reasoning failure. It was a **reading** failure caused by what I had chosen
to send: the model had file *names* and a `--stat` table with `| 0` in it, and no content for
those files. Given names, it does what a language model does — it completes plausibly. Given
content, it stops inventing. The second draft, after three changes to the input, produced:

- the exact filename `Shadow, Not Delay - A Dialogue.md`;
- the exact binary assets, by name;
- no invented document;
- still "full implementation" — because I had not yet told it what an empty file means.

**The model's confidence is uniform; its evidence is not.** Everything it says costs the same
to say, so the only way to predict which sentences are load-bearing is to know which inputs
exist. Diff the prompt against the claims afterwards — that is the real review.

## Feeding it: seven rules that did the work

1. **Never send binaries.** `git diff --numstat` prints `-` for a binary, so the decision can be
   made before any bytes are read. Without `--text`, git itself prints `Binary files differ`
   and stays out of the way. (The original bug was `--text`, which forced a 1.5 MB `.glb`
   through a text diff: 1.83 MB of NUL-laced garbage, silently stripped by bash — the
   `ignored null byte in input` warning was the tell.)

2. **A binary pair can hide text.** `zip → App.tsx` was classified as a rename with binary
   content, so the actual 93-line React entry point never reached the model. The index still
   has the new blob, and a NUL probe settles it portably:

   ```bash
   raw=$(git show ":$p" | head -c 4096 | wc -c)
   kept=$(git show ":$p" | head -c 4096 | tr -d '\000' | wc -c)
   (( raw > 0 && raw == kept ))   # text hiding in a "binary" rename
   ```

3. **Overview first, sample second.** `status --short` plus `--stat` is cheap and complete;
   the diff is expensive and partial. The model should always know the shape of the change even
   when the detail is truncated.

4. **Budget breadth, not depth.** Biggest change first, fair share per file, remainder
   re-divided among the files still to come. One lockfile must not eat the allowance, and a
   small file should arrive whole while a large one is sampled.

5. **Squeeze boilerplate.** Four lines of per-file header (`diff --git`, modes, `---`, `+++`)
   are ~120 characters. At a 250-character allowance that is half the signal. Fold them into
   one line — `### path (new)` — and the same budget carries twice the content.

6. **Cut head and tail, on line boundaries.** A rewritten file's beginning and end say more
   than its middle; a mid-line cut manufactures content that does not exist (a `-fil` fragment).

7. **Tell it how to read what you sent.** The cheapest accuracy gain of the whole exercise:

   ```
   - A rename 'old => new' with 0 changes is unchanged content, not new content.
   - A rename is a replacement: say in one clause what it replaced.
   - A file with '| 0' in the stat block is empty; do not describe its contents,
     and do not call the commit 'full' or 'interactive' if any exist.
   - Use only paths that appear in the status or stat block. Never invent a name.
   - Where the diff is truncated, claim only what the quoted part supports.
   ```

   Every invented name, overclaim and missing deletion above is addressed by one of those
   lines. They are not magic words — they are the reading conventions a human reviewer applies
   without thinking, written down for a reader who has no context.

## Predicting it

Two properties make this model predictable in a way cloud models are not:

- **Sampling is greedy** (`Sampler Temp: 0.00`). The same prompt gives the same subject line:
  both drafts opened with `feat: add sunrise puzzle implementation and assets`. A test fixture
  is therefore a regression test, not a lottery.
- **Each claim traces to an input.** Names come from `status`/`stat`, code comes from quoted
  hunks, binaries come from the `Bin` rows. If a sentence has no input behind it, expect an
  invention — not a mistake.

So the pre-flight checklist is short: *what did I send, what did I leave out, and how long will
that take?* The answer to the second question predicts the answer to the first.

## Testing a four-minute model in one second

You cannot iterate on prompt construction through 4-minute runs. Put a stub named `litert-lm`
first on `PATH`:

```bash
#!/bin/bash
prev=""; for a in "$@"; do
  [[ $prev == --prompt ]] && { echo "PROMPT bytes: ${#a}" >&2
                               printf '%s' "$a" > /tmp/last_prompt.txt; }
  prev=$a
done
printf 'Test commit subject\n\nBody.\n'
```

Then build fixtures instead of hoping: a repo with a 5 MB binary, a rename from a zip to a
`.tsx`, a filename with a space, four 0-byte files, and 30 changed files. The whole loop —
construct prompt, inspect it, check the byte count, assert the budget — runs in under a second,
and the expensive model becomes the last step rather than the first.

The stub also catches the class of bug that no amount of model testing would: the prompt that
never included the file you cared about.

## The transferable recipe

For any local model on long input — a diff, a log, a PDF, a folder of source:

| Step | Do | Because |
|---|---|---|
| 1 | `describe` the bundle | defaults and capabilities are per-artifact, not per-model |
| 2 | benchmark once | prefill/decode are properties of *this* machine |
| 3 | fix a byte budget | the kernel or the pipe always has one; better you choose it |
| 4 | index first, sample second | the model must know the shape of what it cannot see |
| 5 | drop binaries, probe for hidden text | `--numstat`'s `-` is a claim, not a fact |
| 6 | spend on content, not boilerplate | headers are the most expensive worthless bytes |
| 7 | write the reading rules | renames, empties, truncation, "do not invent names" |
| 8 | print the arithmetic | budget, tokens, seconds — so the next reader can check you |
| 9 | audit the output against the prompt | every unsupported claim is a missing input |

## Closing

The model did not hallucinate four React components. I asked it to summarise files whose
contents I had withheld, and it did what summarisers do: it inferred from names, fluently, with
total confidence. The fix was never in the model. It was in the three places the prompt had
never looked — the argv ceiling, the binary detection, and the honest list of what was left
out.

Ask the artifact, not the error message. `litert-lm describe` for the model; `git show :path`
for the file git swears is binary; `getconf ARG_MAX` and a 131 072-byte string for the kernel.
Each of them answers a question the failure text only pretends to answer.
