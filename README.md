# bbsub

Every file in `cmd/` is a command. This is a Babashka take on
[basecamp/sub](https://github.com/basecamp/sub): the tool is one small
dispatcher, and adding a file adds a command. Help and tab completion are
read from each file's comment header.

bbsub is built with itself: everything below is a bbsub command, and
`cmd/example/` shows the conventions.

**Only `sh` and curl or wget are needed.** `bin/bbsub` uses the `bb` on your
PATH. If there is none, or it's older than `BB_MIN`, it downloads the
babashka version pinned in `bin/bbsub` once, checks its sha256, and caches it
in `~/.cache/bbsub`. Works on macOS and Linux, x86_64 and arm64.

## Three ways in

```sh
# 1. Straight to your own tool, without cloning anything yourself
curl -fsSL https://raw.githubusercontent.com/sladwig/bbsub/main/install.sh | sh -s -- ops

# 2. Clone it and make the clone yours (keeps bbsub's history, for pulling updates)
git clone https://github.com/sladwig/bbsub ops && cd ops
bin/bbsub init ops .

# 3. Just play with it
git clone https://github.com/sladwig/bbsub && cd bbsub
bin/bbsub example greet Ada --shout
```

`init` renames `bin/bbsub` to `bin/<name>`. It drops the examples, this
README, `install.sh` and itself, and keeps the framework, the built-in
commands, the tests and [CONVENTIONS.md](CONVENTIONS.md). Renaming
`bin/bbsub` by hand also works, because the tool is named after that file.

## Using it

```sh
bin/ops                        # list commands
bin/ops new host ping          # writes cmd/host/ping.clj (+ cmd/host/README.md)
bin/ops host ping web-1        # live right away; edit the file
bin/ops help host ping         # help comes from the file's header
eval "$(bin/ops shell)"        # PATH + tab completion (zsh, bash, fish), for your rc file
```

## Built-in commands

| Command                   | What it does                                              |
|---------------------------|-----------------------------------------------------------|
| `help [command...]`       | Help for a group or command (also `<command> -h`)         |
| `commands [--summary]`    | Every command, one per line, for scripts and fzf          |
| `new ... <name>`          | Add a command from a template (`--sh` for a shell script) |
| `shell [zsh\|bash\|fish]` | Shell setup: PATH and completion                          |
| `completions ...`         | Completion candidates; what the shell integration calls   |
| `init <name> [dir\|.]`    | Make your own tool (bbsub only, not copied)               |

## How it works

`bin/bbsub` is a POSIX sh shim. It finds or fetches bb, then runs
`bb --config <root>/bb.edn -m bbsub.core`. bb loads `:paths` and `:deps` from
the tool's own bb.edn, wherever you run it from. `bbsub.core` walks the
arguments down `cmd/` as far as they match a group or command. A `.clj`
command is `load-file`d with the remaining args, and any other executable is
exec'd. Symlinking `bin/<tool>` into `~/bin` works.

The framework is [lib/bbsub/core.clj](lib/bbsub/core.clj), about 250 lines.
`bb test` runs the tests.

| Environment     | Effect                                                    |
|-----------------|-----------------------------------------------------------|
| `BBSUB_BB`      | Path of the bb to use; skips the lookup                   |
| `BBSUB_CACHE`   | Where the downloaded bb goes (default `~/.cache/bbsub`)   |
| `BBSUB_REPO`, `BBSUB_REF` | Source for `install.sh` (default this repo, `main`) |
