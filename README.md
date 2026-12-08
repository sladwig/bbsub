# bbsub

Every file in `script/` is a command. This is a Babashka take on
[basecamp/sub](https://github.com/basecamp/sub): adding a file adds a
command, and help and tab completion are read from each file's comment
header. The tasks in your `bb.edn` are commands too.

**A tool is one file in your repo:** `bin/<tool>`, a short sh launcher. On
first run it fetches babashka (unless `bb` is already installed) and the
bbsub release it pins, checks both against their sha256, and caches them in
`~/.cache/bbsub`. It needs only `sh` and curl or wget, and runs on macOS and
Linux, x86_64 and arm64. On Windows, `bin\<tool>.cmd` does the same from cmd
or PowerShell, with nothing to install beforehand (see below).

```
your-repo/
  bin/app      ← the launcher: pins bb and bbsub versions
  bin/app.cmd  ← the same for Windows; reads the pins from bin/app
  script/         ← your commands, if any (bb.edn tasks need none)
  bb.edn       ← yours, unchanged
```

## Start

```sh
# a new tool, without cloning anything
curl -fsSL https://raw.githubusercontent.com/sladwig/bbsub/main/install.sh | sh -s -- ops

# or from a clone, which also lets you try the examples
git clone https://github.com/sladwig/bbsub && cd bbsub
bin/bbsub example greet Ada --shout
bin/bbsub init ops ~/src/ops               # a new tool
bin/bbsub init app ~/src/app               # an existing project: adds only bin/app
```

Renaming the file renames the tool, and symlinking it into `~/bin` works.

## Windows

```powershell
# a new tool
& ([scriptblock]::Create((irm https://raw.githubusercontent.com/sladwig/bbsub/main/install.ps1))) ops

bin\ops.cmd                                              # from cmd or PowerShell
& bin\ops.cmd shell powershell | Out-String | Invoke-Expression   # PATH + completion, for $PROFILE
```

The `.cmd` launcher fetches bb (`windows-amd64`) and the framework into
`%LOCALAPPDATA%\bbsub` and verifies their checksums. It runs `.clj`
commands, `.cmd`/`.bat`/`.ps1`/`.exe` files, and `#!` scripts (through bash
from Git for Windows). `.clj` commands run the same everywhere. `init` adds a
`.gitattributes` that keeps the sh launcher LF and the `.cmd` launcher CRLF.
CI runs the test suite on Linux and macOS and an end-to-end script on
Windows.

## Using it

```sh
app                        # list commands, bb tasks and built-ins
app new host ping          # writes script/host/ping.clj (+ script/host/README.md)
app host ping web-1        # live right away; edit the file
app help host ping         # help comes from the file's header
app dev --port 3000        # a bb task: `bb dev --port 3000` in the repo root
eval "$(bin/app shell)"    # PATH + tab completion (zsh, bash, fish), for your rc file
```

`script/` follows GitHub's [Scripts to Rule Them All](https://github.com/github/scripts-to-rule-them-all):
a repo that already has `script/bootstrap` or `script/test` gets them as
`app bootstrap` and `app test`, and they still run on their own. To use
another folder, set `:bbsub/commands "tools"` in bb.edn.

On a name clash `script/` beats tasks, and tasks beat built-ins. Private tasks
(`-name`, `:private true`) stay hidden. Move a task into `script/` once it
needs completion or longer help.

| Built-in                  | What it does                                              |
|---------------------------|-----------------------------------------------------------|
| `help [command...]`       | Help for a group, command or task (also `<command> -h`)   |
| `commands [--summary]`    | Everything, one per line, for scripts and fzf             |
| `new ... <name>`          | Add a command (`--sh` for a script, `--mount <repo>` for another tool) |
| `shell [zsh\|bash\|fish\|powershell]` | Shell setup: PATH and completion              |
| `upgrade [version]`       | Move to another bbsub release (default: the latest)       |
| `vendor [--remove]`       | Keep the framework in `lib/bbsub` instead of fetching it  |
| `skill [--remove]`        | Install an agent skill (`.agents/skills`, `.claude/skills`) that explains the tool |

**Agents:** `app skill` writes `.agents/skills/app/SKILL.md` in the
[Agent Skills](https://agentskills.io) format, read by Codex, Cursor, Copilot
and others, and links `.claude/skills/app` to it for Claude Code. The skill
teaches the agent to ask the tool (`app`, `app help …`) rather than listing
commands, so it stays current. It also covers adding commands the bbsub way.
Commit both folders, and run `skill` again after `upgrade`.

## Tools that work together

bbsub is meant for setups like a company tool (`seed`) plus one tool per
project (`app`), checked out side by side in a workspace folder:

- **Mounts:** `seed new app --mount git@github.com:acme/app.git` writes
  `script/app.edn`. From then on, `seed app setup` runs `app setup`, cloning app
  next to seed on first use.
- **Setup:** a tool's `setup` command is a list of idempotent steps
  (`bbsub.steps`). Stop it any time and run it again; finished steps are
  skipped. `setup --status` shows where things stand, and `--check` exits 1
  while anything is pending (for a `doctor` command or CI). See
  `bin/bbsub example setup`.
- **Calls:** `app setup` can start with `(sub/call "seed" "setup")`. That
  clones seed if needed and runs the company-wide steps first. Loops are caught.
- **Installers:** `bbsub init seed --repo git@github.com:acme/seed.git` gives
  seed an `install.sh` and an `install.ps1`. That one-liner clones seed (or updates it) and runs
  `seed setup`. For private repos it uses `gh` when that's logged in.

The details are in [CONVENTIONS.md](CONVENTIONS.md).

## Versions, offline, vendoring

`bin/<tool>` pins a bbsub release by version and sha256, so every machine
runs the same framework code. `<tool> upgrade` repins it to a newer release;
commit the changed launcher. To keep the framework in the repo instead,
for offline machines or code review, run `<tool> vendor`. It copies the
pinned release to `lib/bbsub`, and the launcher prefers that copy.
`vendor --remove` goes back to fetching.

## How it works

`bin/<tool>` finds or fetches bb and the framework, then runs
`bb --config <root>/bb.edn <framework>/bbsub/boot.clj`. bb loads `:paths`,
`:deps` and `:tasks` from the tool's bb.edn, wherever you run it from.
`bbsub.core` walks the arguments down `script/` as far as they match a group or
command. A `.clj` command is `load-file`d in its own namespace with the
remaining args, and any other executable is exec'd.

This repo is bbsub's source and also a bbsub tool. Its `bin/bbsub` runs the
working tree's `lib/`, and its own commands are `init`, `release` and the
examples. `bin/bbsub test` runs the tests, and `bin/bbsub release <version>`
publishes a release.

| Environment       | Effect                                                    |
|-------------------|-----------------------------------------------------------|
| `BBSUB_BB`        | Path of the bb to use; skips the lookup                   |
| `BBSUB_CACHE`     | Where downloads go (default `~/.cache/bbsub`, on Windows `%LOCALAPPDATA%\bbsub`) |
| `BBSUB_LIB`       | Run on this framework dir instead (working on bbsub)      |
| `BBSUB_WORKSPACE` | Folder for sibling tools (default: the one holding this tool) |
| `BBSUB_REPO`, `BBSUB_REF` | Source for `install.sh` (default this repo, `main`) |

MIT licensed. The license travels with the framework: a release, or a
vendored `lib/bbsub`, includes it. Your tool keeps whatever license you give
it.
