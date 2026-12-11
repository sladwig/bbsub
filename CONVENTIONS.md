# Conventions

A command is a file, and the file's place in `script/` is its name. You don't
register commands anywhere: add a file and it shows up in the command list,
in help and in completion.

## Layout

```
bin/<tool>               the launcher. It pins bb and bbsub, and the tool is named
                         after it. Change it only with `<tool> upgrade`.
bin/<tool>.cmd           the Windows launcher; it reads the pins from bin/<tool>
.gitattributes           keeps bin/<tool> LF and bin/<tool>.cmd CRLF
script/                  one file per command (another dir: :bbsub/commands in bb.edn)
script/<group>/          a directory is a group: `<tool> <group> <command>`
script/<group>/README.md the group's summary (first plain line) and help
script/<name>.edn        a mount: another bbsub tool, as `<tool> <name> ...`
script/setup.clj         if present: idempotent setup, run by install.sh
lib/<tool>/              your shared code: (require '[<tool>.something])
lib/bbsub/               only if vendored (`<tool> vendor`); otherwise cached
bb.edn                   :paths, :deps, :tasks, :bbsub/workspace; bbsub needs nothing here
.agents/skills/<tool>/   optional: agent skill from `<tool> skill` (.claude/skills links to it)
install.sh               optional: curl one-liner that clones this tool and runs setup
```

A name resolves in this order: `script/`, then bb.edn tasks, then the built-ins
(help, commands, new, shell, upgrade, vendor).

## Commands

- **`name.clj`** runs inside the dispatcher's bb process. It's fast (about 40 ms)
  and can require anything in `lib/`. Its arguments are in `*command-line-args*`.
- **An executable `name`**, with no extension, in any language, runs as its own
  process. It gets `$BBSUB_ROOT` (the tool's dir) and `$BBSUB_TOOL` (its name).
- **`name.edn`** mounts another bbsub tool (see below).
- **On Windows**, which has no executable bit, commands are `.clj`, `.cmd`,
  `.bat`, `.ps1` and `.exe` files, plus extensionless `#!` scripts, which run
  through bash from Git for Windows. Write `.clj` for commands that should
  work everywhere.
- Each `.clj` command loads into its own namespace (`cmd.db.backup`), so any
  name is free to use.
- **Names** are lowercase-with-dashes. Group by noun and name the command by
  verb: `db backup`, `host ping`, not `backup-db`.
- **`_name`** is hidden from listings and completion but still runs. Use it for
  plumbing that other commands or scripts call.
- `<tool> new [group...] <name> [--sh | --mount <repo>]` writes a command from
  a template.
- A `script/` file named like a built-in (e.g. `script/setup.clj`, `script/shell.clj`)
  replaces it.

## bb tasks

Every public task in bb.edn (not `-name`, not `:private`) is a command, and
it beats a built-in of the same name:
`<tool> <task> args...` runs `bb <task> args...` in the tool's root and exits
with the task's exit code. The task's `:doc` is its summary and help. Keep
simple things as tasks. When a task needs completion, longer help or a
group, make it a `script/` file of the same name, which takes over.

## The header

The first paragraph of the leading comment block holds the headers. After the
first blank comment line comes the longer help:

```clojure
;; Summary: Back up a database
;; Usage: <host> [--dry-run]
;; Usage: --all
;; Complete: --dry-run --all
;;
;; Longer help, shown by `<tool> help db backup` and `<tool> db backup -h`.
```

| Header                | Meaning                                                              |
|-----------------------|----------------------------------------------------------------------|
| `Summary:`            | One line, shown in listings. Write one for every command.            |
| `Usage:`              | Only the arguments; tool and command name are added. May repeat.     |
| `Complete: a b`       | Static completion candidates for <TAB>.                              |
| `Provide completions` | <TAB> runs the command with `--complete <words...>`. In `.clj` use `(sub/completing (fn [args] [...]))`. |

If a command offers no completion candidates, the shell completes file names.

## Behaviour

- Parse flags with `babashka.cli`, which comes with bb.
- `-h`/`--help` as the first argument is handled by the dispatcher, so the
  command never sees it.
- Results go to stdout and messages to stderr. Fail with `(sub/die "msg")`,
  which exits 1. Scripts should be able to pipe a command's output.
- Commands that change things should take `--dry-run`.
- Keep commands thin. Once a command needs helpers, or two commands share
  code, move that code into `lib/<tool>/` and require it. Commands never
  `load-file` each other.
- Third-party deps go in `bb.edn` `:deps`. The dispatcher loads them from any
  working directory.

## Several tools: workspace, mounts, call

Tools that belong together, such as a company tool and one tool per project,
live side by side in a **workspace** folder:

```
~/acme/            the workspace
  seed/            company tool: bin/seed
  app/             project tool: bin/app
```

By default the workspace is the folder that holds the tool. Set it with
`:bbsub/workspace "~/acme"` in bb.edn, or with `$BBSUB_WORKSPACE`.

**A mount** makes another tool a command. `script/app.edn`:

```clojure
;; Summary: The app: our product
{:repo "git@github.com:acme/app.git"}   ; or "acme/app", cloned with gh
```

`seed app setup` then runs `app setup`. If `~/acme/app` isn't there yet, it
is cloned first. Help and completion pass through to the mounted tool. Mounts
can point both ways: app can mount seed too.

**`(sub/call "seed" "setup")`** runs another tool's command from code. It looks
the tool up in this order: a mount of that name, `<workspace>/<name>`, then
PATH. Failures throw, and so does a loop such as app setup → seed setup →
app setup.

## Setup

A tool's `setup` command makes this machine ready to work. Write it with
`bbsub.steps` so it can be stopped and run again at any time:

```clojure
(require '[bbsub.core :as sub] '[bbsub.steps :as steps])

(steps/run!
 [{:name "company setup" :run! #(sub/call "seed" "setup")}   ; idempotent itself
  {:name  "gh is logged in"
   :done? #(steps/ok? "gh" "auth" "status")
   :run!  #(steps/sh "gh" "auth" "login")}
  {:name  "node deps"
   :done? #(fs/exists? (fs/path (sub/root) "node_modules"))
   :run!  #(steps/sh {:dir (str (sub/root))} "npm" "ci")}]
 *command-line-args*)
```

- `:done?` checks the real state, such as a file, a login or a version, not a
  marker file. A step without `:done?` runs every time.
- `(steps/manual "instructions")` is the `:run!` for things a person has to do.
- `:manual "how"` (or a fn returning it) is the way to do a step by hand. When
  the step fails it is shown, and at a terminal the person chooses: done it by
  hand and check again, skip it for now (the run exits 1 at the end, naming it),
  or stop. Without a terminal the run stops at the first failure;
  `BBSUB_INTERACTIVE=1`/`0` forces asking on or off.
- `<tool> setup --status` shows what's done and changes nothing; `--check`
  does the same and exits 1 if anything is pending. Steps work in any command,
  not only setup: a `doctor` made of checks, a `db reset`, a `deploy`.
- `install.sh` runs `setup` after cloning, so a new machine needs only the
  curl one-liner.
