# The Operator's Card for a Local Model

*One screen to keep next to `litert-lm`: what to measure, what to send, what to expect.
The long version is [The Model That Read the Filenames](../knowledge-graph/the_model_that_read_the_filenames.md).*

## Before the first run

```bash
litert-lm describe "$MODEL"      # context default, vision budget, thinking, sampler temp
litert-lm benchmark              # prefill / decode / startup on THIS machine
getconf ARG_MAX                  # and a 131072-byte string: 131071 OK, 131072 E2BIG
```

Three facts that are per-bundle and per-machine, never per-model-name:

| Fact | Where it comes from | Why it matters |
|---|---|---|
| context default | `describe` → `Max Context Tokens` | a default, not a ceiling; the bundle decides |
| prefill / decode rate | `benchmark` | turns any prompt into a predicted wait |
| argv ceiling | kernel `MAX_ARG_STRLEN` | the prompt may never arrive at all |

## The clock

```
T ≈ startup_s + prompt_tokens / prefill_tps + output_tokens / decode_tps
```

Typical laptop figures measured here — Gemma 4 E4B, CPU, 2c/4t:
**25 s + 18.4 tok/s prefill + 2.7 tok/s decode**, KV capacity ≈ `prompt/3 + 768`
rounded up to 1024. 3 000 prompt tokens is three minutes; budget accordingly, not by hope.

## What to send

1. **Index first** — file list and per-file counts, complete and cheap.
2. **Sample second** — biggest change first, fair share per file, head + tail, on line
   boundaries. Squeeze per-file boilerplate into one `### path` line.
3. **No binaries.** `--numstat` prints `-`; trust it, then probe the index for text hiding
   behind a binary rename (`git show :path | head -c 4096`, count NULs).
4. **Say what is missing** — truncation markers, "not quoted", over-budget names.

## What to tell the model

- A rename with 0 changes is unchanged content, not new content.
- A rename is a replacement: name what it replaced.
- `| 0` means an empty file — placeholders, not "the necessary components".
- Use only listed paths; never invent a name.
- With a truncated diff, claim only what the quoted part supports.

## Before you believe the answer

**The model's confidence is uniform; its evidence is not.** Walk the output against the
prompt: every claim with no input behind it is an invention, not a mistake.

## When iterating

Stub the CLI (`litert-lm` on `PATH` that dumps `--prompt` to a file), keep fixture repos
with binaries, renames, spaces and empty files, and test the *prompt* in under a second.
Spend the four minutes only on the final call.
