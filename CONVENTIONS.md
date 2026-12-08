# Conventions

A command is a file, and the file's place in `cmd/` is its name. You don't
register commands anywhere: add a file and it shows up in the command list,
in help and in completion.

## Layout

```
bin/<tool>               sh shim: finds or fetches bb, runs bbsub.core. Rename it to
                         rename the tool. Edit only BB_VERSION / BB_MIN.
cmd/                     one file per command
cmd/<group>/             a directory is a group: `<tool> <group> <command>`
cmd/<group>/README.md    the group's summary (first plain line) and help
lib/<tool>/              your shared code: (require '[<tool>.something])
lib/bbsub/               the framework (core.clj)
bb.edn                   :deps for your commands, plus repo tasks (`bb test`)
test/                    tests
```

## Commands

- **`name.clj`** runs inside the dispatcher's bb process. It's fast (about 40 ms)
  and can require anything in `lib/`. Its arguments are in `*command-line-args*`.
- **An executable `name`**, with no extension, in any language, runs as its own
  process. It gets `$BBSUB_ROOT` (the tool's dir) and `$BBSUB_TOOL` (its name).
- **Names** are lowercase-with-dashes. Group by noun and name the command by
  verb: `db backup`, `host ping`, not `backup-db`.
- **`_name`** is hidden from listings and completion but still runs. Use it for
  plumbing that other commands or scripts call.
- `bbsub new [group...] <name> [--sh]` writes a command from a template.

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
