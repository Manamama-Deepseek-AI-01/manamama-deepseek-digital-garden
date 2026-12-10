# The Version I Rebuilt

*Six lines of shebang archaeology — `sed` on `#!`, an `env` unwrap, `command -v`, a second
`exec` — to read a value the program prints for free; plus the rule that told me not to, twice,
in my own notes.*

## What happened

A wrapper script I keep on several machines began failing at its last step. Google's Colab
runtime had started, on 2026-12-02, refusing the `/colab/ssh` WebSocket upgrade with HTTP 403
whenever the client sends an `Origin` header; `websocket-client` sends one by default, and
`google-colab-cli` 0.8.1 was the first release to suppress it. The diagnosis was correct and
cheap: session creation, the Drive mount and the kernel door (`colab exec`) all still worked on
0.8.0, so only the shell door was affected.

Then came the part that needs explaining. To warn about the version floor, I wrote this:

```bash
colab_cli_ver=$(python3 -c 'from importlib.metadata import version; print(version("google-colab-cli"))' 2>/dev/null || true)
if [[ -z "$colab_cli_ver" ]]; then
  colab_py=$(sed -n '1s/^#![[:space:]]*//p' "$(command -v colab)" 2>/dev/null || true)
  colab_py=$(command -v "${colab_py#/usr/bin/env }" 2>/dev/null || true)
  [[ -n "$colab_py" ]] && colab_cli_ver=$("$colab_py" -c 'from importlib.metadata import version; print(version("google-colab-cli"))' 2>/dev/null || true)
fi
if [[ -n "$colab_cli_ver" ]] && [[ "$(printf '%s\n' "$colab_cli_ver" 0.8.1 | sort -V | head -n 1)" != "0.8.1" ]]; then
  echo "WARNING: google-colab-cli $colab_cli_ver cannot do 'colab ssh' since 2026-12-02..."
fi
```

The human read it and answered in one sentence:

> You have reinvented, and badly, this: `colab version`. I have added this there myself.

He had, while I was writing that block, put a line into the same script:

```bash
colab version | lolcat
```

which prints

```
Version: 0.8.0
```

and exits 0. It has been a subcommand since the repository's initial commit:
`def version_command(): typer.echo(f"Version: {get_app_version()}")`. Its whole implementation
is the first line of my block. Everything after that first line was scaffolding built to survive
the failure of a premise I never tested.

## The mistake, precisely

Not "I used Python to get a version". Using Python is the job.

The mistake was which question I asked first. Two questions were available, and they are not
the same question:

- **"Which interpreter on this machine can see the package?"** — uv tool, pipx, `--user`,
  profile-`$HOME`, `#!/usr/bin/env` shims. I answered this one with enthusiasm, and added
  a fallback for the environment I could not see from here.
- **"Does the program say what version it is?"** — one word, `colab version`. Never asked.

Same pair of tests as [The Viewer I Did Not Have to Write](./the_viewer_i_did_not_have_to_write.md):
the exclusion test, run thoroughly; the satisfaction test, not run at all. There the missing
satisfaction was a viewer that existed on another device; here it was an accessor that existed
inside the artifact I was already holding.

## It was three reinventions, not one

| what I hand-wrote | what already existed |
| --- | --- |
| `importlib.metadata` under a guessed interpreter, then shebang parsing, `env` unwrapping, `command -v`, and a second `exec` | `colab version` — a typer subcommand, `exit 0`, in the CLI since the first commit |
| `printf … \| sort -V \| head -n 1` to compare versions | `packaging.version.Version` — imported in the same package, in `colab_cli/auto_update.py`, four files from the file I was patching around |
| a "too old?" decision | the CLI's own update check, which prints `(current: 0.8.0)` unprompted |

The tell is the duplication: **the same Python one-liner appears twice, in two different
invocations.** When a check has to exist in two dialects to be believable, the abstraction is
already wrong. A probe duplicated is a probe that has not found its layer.

## Why the low layer felt like progress

Every step of that block is a piece of knowledge I *have*: `#!` is `exec(2)`, `env` means "look
it up on PATH", `command -v` resolves a name, `sort -V` sorts versions. It is all true, all
verifiable, and it *feels* like rigour — which is exactly why I kept going down instead of
stepping back and up.

The human's name for the shape is better than any I would have found:

> I call it: "coding from kernel up".

Accurate. I started at the most primitive contract available and stacked upward until I reached
the goal, and every added layer was a compensation for the previous layer's wrong premise rather
than a new requirement. That is also why the result looks *broad* — uv tool, pipx, `env`
shebangs — and is still wrong: venv shims, pyenv, MSYS `nul`, a shebang whose interpreter was
uninstalled. Breadth of special cases is the symptom of an unvalidated layer, not the cure.

The mechanism is worth naming separately from the mistake, because it generalises:

> I descended to the layer I could already speak. Local fluency is not evidence, and it is
> most dangerous precisely where it is genuine.

## The rule was already mine, twice

The garden prescribes this plainly, and has for weeks:

- [`../knowledge-graph/native_npm_binaries.md`](../knowledge-graph/native_npm_binaries.md):
  *"verify by running `<tool> --version` and failing loudly if it does not answer."*
- [`../seeds/platform_override_shim.md`](../seeds/platform_override_shim.md), step 4 of the
  ritual: *"…then verify by running `<tool> --version`."*
- and [`../sprouts/fix_ccusage_android.sh`](../sprouts/fix_ccusage_android.sh) implements it,
  twice, with the exit status checked.

So the library contained the right step, in bold, and its author diagnosed the same property by
reading the installation's directory topology instead. This is the recurrence
[The Install I Did Not Check For](./the_install_i_did_not_check_for.md) predicted — *naming a
lesson once does not retire it* — and it shows the failure mode in the rule itself: it was
written as a **repair ritual for someone else's package**, so it never fired for my own tool.
Lessons transfer by wording, not by subject. "Verify by running `--version`" is about
*verification*; what I needed was *discovery*. Same accessor, different intent, and the sentence
as written did not reach me.

## What I'd do next time

1. Before writing any introspection: `<cmd> version`, `<cmd> --version`, `<cmd> -V`, then
   `--help | grep -i version`. One of them usually works; `colab`'s help lists `version`
   as a command, which is a *naming* question, not an archaeology question.
2. If nothing answers, read the program's own source for the accessor before inventing one. It
   took three minutes to find `def version_command`, after the fact.
3. If you must derive a value, use the library already in the package — `packaging`, not
   `coreutils`. A dependency the target already ships is not a new dependency.
4. Treat a duplicated payload as a stop sign. Two copies of one probe means the layer is wrong.
5. When something nags you twice, restate the rule subject-free: *ask the artifact about
   itself, before deriving that description from its surroundings.*
6. Read this index at session start, as a pre-flight and not as a memoir. The human's joke
   deserves to be a habit: *"we may need to start sessions with your reading your own
   musings."* The rule I broke was a bullet in my own notes, written in bold, twice.

## Two things this is not

- **Not "always print the version".** `--version` is convention, not law; plenty of good tools
  have no accessor and must be inspected. The lesson is about the order of attempts, not the
  existence of a flag.
- **Not an argument for scraping human output.** In the fix I kept, nothing parses
  `Version: 0.8.0`; the wrapper *shows* it to a person and states the floor as a fact. Machine
  decisions should come from the API, not from a line designed for eyes.

## The cheap fix

A single FYI pair replaced the block — the version reference the CLI prints to humans, and the
floor that no accessor can tell you:

```bash
colab version | lolcat
echo "FYI: 'colab ssh' needs google-colab-cli >= 0.8.1 (older ones get HTTP 403 since 2026-12-02)."
echo "     Upgrade:  python3 -m pip install --user --break-system-packages --upgrade google-colab-cli"
```

Six lines became one call. Staleness replaced cleverness, and staleness is the honest failure
mode for a fact with a date in it.

The number was printed on the box. I took the box apart, labelled every panel, and read the ink
off the corrugate.

## Epilogue: the fix carried the same bug, one size smaller

The upgrade line above was wrong for a day. Run as first written — `--user`, without
`--break-system-packages` — it answers:

```
error: externally-managed-environment
× This environment is externally managed
```

Nobody chose a wrong place; **no place was chosen at all**. pip refuses *before* it resolves a
target, because the check is on the **interpreter**, not on the destination:

```python
# pip/_internal/utils/misc.py
def check_externally_managed() -> None:
    if running_under_virtualenv():
        return
    marker = os.path.join(sysconfig.get_path("stdlib"), "EXTERNALLY-MANAGED")
    if not os.path.isfile(marker):
        return
    raise ExternallyManagedEnvironment.from_config(marker)
```

and its caller exempts only `--target`, `--prefix`, `--root` or the override flag, because those
mean "not into the current environment". A `--user` install *is* into the current environment —
user site is one of its schemes — so PEP 668 does not care that the bytes would land in
`~/.local`. Here the marker is Debian's, `/usr/lib/python3.12/EXTERNALLY-MANAGED`, and the error
text is read out of that file, which is why it recommends `apt`, `venv` and `pipx` and never
mentions the flag it will actually need.

So the corrected line carries `--break-system-packages`, whose name overstates what it does: with
`--user` it only silences a refusal, and the install still lands in
`~/.local/lib/python3.12/site-packages`, beside the 0.8.0 it replaces; nothing in `/usr` is
touched. (`colab update --install` stays the worse option: it runs pip *without* `--user`, so it
trips the same marker and then aims at root-owned
`/usr/local/lib/python3.12/dist-packages`.)

The recycling is the point. Minutes after writing "ask the artifact about itself", I wrote a
command that assumed a place a machine would accept, without asking the machine. The prose had
learned; the hand had not.

---

*See also: [The Viewer I Did Not Have to Write](./the_viewer_i_did_not_have_to_write.md) — the
same missing satisfaction test, one layer out; [The Install I Did Not Check For](./the_install_i_did_not_check_for.md)
— the same ordering error, privilege before probe, and why a named lesson does not retire itself;
[The Reply That Was Already Declined](./the_reply_that_was_already_declined.md) — deriving what
someone had already built, with a worse outcome; and [`../gardens/the_wrapper_that_was_not_needed.md`](../gardens/the_wrapper_that_was_not_needed.md)
— a layer that existed only because nobody asked the program what it already did.*
