;; Summary: Make a tool of your own from this one
;; Usage: <name> [dir]
;; Usage: <name> .
;;
;; Copies the framework (bin, lib, built-in commands, tests, bb.edn,
;; CONVENTIONS.md) to dir, which defaults to ./<name>, renames bin/bbsub to
;; bin/<name> and runs `git init`. The examples, the README and this command
;; are left behind.
;;
;; With `.` it does the same in place, to a clone you want to keep. The git
;; history stays, so you can still pull framework updates from upstream.
(require '[bbsub.core :as sub]
         '[babashka.fs :as fs]
         '[babashka.process :as p]
         '[clojure.string :as str])

(def left-behind ["README.md" "install.sh" "cmd/example" "cmd/init.clj"])

(def readme
  "# {name}

Built with bbsub: every file in `cmd/` is a command. See CONVENTIONS.md.

    bin/{name}                     # list commands
    bin/{name} new deploy          # add cmd/deploy.clj, then edit it
    eval \"$(bin/{name} shell)\"     # PATH and tab completion (add to your shell rc)
    bb test                        # framework tests

Only a POSIX shell is needed: bin/{name} fetches babashka if it isn't installed.
")

(let [[n dir] *command-line-args*
      root    (sub/root)]
  (when-not (and n (re-matches #"[a-z][a-z0-9-]*" n))
    (sub/die (str "usage: " (sub/invocation ["init"]) " <name> [dir|.]   (name: lowercase, digits, dashes)")))
  (let [target (fs/normalize (fs/absolutize (or dir n)))
        here?  (and (fs/exists? target) (= (fs/real-path target) (fs/real-path root)))]
    (when (and (fs/exists? target) (not here?))
      (sub/die (str target " already exists")))
    (when-not here?
      (fs/copy-tree root target)
      (doseq [x [".git" ".cpcache"] :let [f (fs/path target x)] :when (fs/exists? f)]
        (fs/delete-tree f)))
    (doseq [x left-behind :let [f (fs/path target x)] :when (fs/exists? f)]
      (fs/delete-tree f))
    (fs/move (fs/path target "bin" (sub/tool)) (fs/path target "bin" n))
    (spit (str (fs/path target "README.md")) (str/replace readme "{name}" n))
    (when (and (not here?) (fs/which "git"))
      (p/shell {:dir (str target) :out :string} "git" "init" "-q"))
    (println (str (if here? "made this checkout into " "created ") n " at " target "\n"
                  (when-not here? (str "\n  cd " (fs/relativize (fs/cwd) target)))
                  "\n  bin/" n "                    # list commands"
                  "\n  bin/" n " new <command>      # add one"
                  "\n  eval \"$(bin/" n " shell)\"    # PATH + completion"
                  (when here? "\n\nThe git history is still bbsub's; `git remote rename origin bbsub` keeps it for updates.")))))
