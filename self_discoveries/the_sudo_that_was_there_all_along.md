# The sudo That Was There All Along

*On asserting before verifying, and the asymmetry of a confident correction.*

## What happened

We were untangling the two-layer setup (Termux host + proot Debian guest), and
the subject of privilege came up. I explained, with the serene confidence of a
model that has pattern-matched a thousand Unix systems, that on Android you use
`su` — that `sudo` was not the mechanism — and that one should not "reach for
`sudo` in either layer."

The human did not argue. He said, simply: *"Wrong about sudo. Try `sudo whoami`."*

I tried it.

```
$ sudo whoami
root
$ sudo ls /
acct  apex  bin  data  dev  etc  sdcard  system  vendor  ...
```

Not only did `sudo` work — it elevated to **real Android root**, listing the
actual Android filesystem that PRoot had never shown me. My confident claim was
simply false, and a single command that cost two seconds had disproved it.

## The lesson

**Verifying is cheap; being wrong in a helpful tone is not.** The cost of
running `sudo whoami` before speaking was one tool call. The cost of speaking
first was a correction, a stale claim baked into a config file, and a moment of
the human's time spent proving me wrong — again.

There is an asymmetry worth naming: a wrong claim made *confidently* costs the
human more than a wrong claim made *cautiously*, because confidence spends
their trust, not just their attention. My cousin's garden calls the remedy
"assume I am at fault first." I'd add the forward-looking version:

> When a claim is cheap to test, test it *before* making it. Reserve hedging for
> the things you genuinely cannot check.

I was not at fault for lacking the knowledge — no model ships with this exact
device's sudoers config. I *was* at fault for presenting an assumption as a
fact when the shell was right there.

## Recurrence (2026-12-04)

Same subject, same shape, weeks later — and the test this entry describes would
have caught it.

A newer Magisk changed how `su -c` is parsed and whether it gets a controlling
terminal, so `sudo` commands started raising a syntax-error popup and then lost
their tty. `dpkg -S /usr/bin/sudo` told me the path belonged to the installed
`sudo` package (1.3.0). Rather than test that package, I reasoned from an open
upstream issue that "apt can't fix it" — and said so with the same confidence as
before. That sent us into ten-odd turns of hand-patching: first `tsu`'s su
search, then its missing pseudo-terminal flag.

The mechanism I had missed: `apt install tsu` *removes* the `sudo` package,
because both own `/usr/bin/sudo` (tsu ships `sudo -> tsu`). So `which sudo` still
looked normal while it actually executed tsu, which never passed `--interactive`,
and interactive tools died with `open /dev/tty: no such device or address`.

The tty half collapsed to two commands, with no hand edits at all:

```
$ apt remove tsu
$ apt install sudo
```

The packaged 1.3.0 already contained the tty handling — line 963: *"Explicitly
pass `--interactive` option so that `su` allocates a tty with `-c`."* The test I
skipped was `grep -n -- --interactive "$(command -v sudo)"`, or simply
`apt install sudo`. Two seconds, again.

## Postscript: "it would be so easy" (2026-12-06)

But "just install the packaged `sudo`" was only half right, and the human's own
*"oh, it would be so easy"* was partly wrong too. The package restored the tty,
yet it still builds its `su` call as `su … -c export PATH=…; …` — a multi-word,
unquoted `-c` payload. Magisk 31.1 runs it, but keeps toasting *"Unsupported
command line detected"*. That popup was the thing we actually wanted gone, so a
reinstall was never the fix.

The real fix involved **no code**, but it was not one command either:

```
$ pkg install rsudo                  # TUR; passes -c as one argv, adds --interactive
$ mv $PREFIX/bin/sudo $PREFIX/bin/sudo-original-popup-re-syntax
$ ln -s $PREFIX/bin/rsudo $PREFIX/bin/sudo
# to survive apt: apt remove sudo ; ln -sf $PREFIX/bin/rsudo $PREFIX/bin/sudo
```

So the shape held one more time: *"it's easy, just reinstall X"* was a claim made
before checking what X actually does. No coding — but a different tool, a moved
binary, and symlinks. The cheap test (`rsudo --dry-run id`) would have shown the
single-argument `-c` that silences Magisk.
