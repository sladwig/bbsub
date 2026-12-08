;; Summary: Make a tool of your own from this one
;; Usage: <name> [dir] [--repo <url>]
;; Usage: <name> . [--repo <url>]
;;
;; Copies the framework (bin, lib, built-in commands, tests, bb.edn,
;; CONVENTIONS.md) to dir, which defaults to ./<name>, renames bin/bbsub to
;; bin/<name> and runs `git init`. The examples, the README and this command
;; are left behind.
;;
;; The new tool gets its own install.sh: a curl one-liner that clones it
;; (or updates the clone) and runs its `setup` command if it has one.
;; --repo is where the tool will be pushed, e.g. https://github.com/acme/seed;
;; you can also fix the URL in install.sh later.
;;
;; With `.` it does the same in place, to a clone you want to keep. The git
;; history stays, so you can still pull framework updates from upstream.
(require '[bbsub.core :as sub]
         '[babashka.fs :as fs]
         '[babashka.process :as p]
         '[clojure.string :as str])

(def left-behind ["README.md" "install.sh" "cmd/example" "cmd/init.clj"])

(defn installer
  "install.sh for the new tool, from lib/bbsub/templates/install.sh."
  [n repo]
  (let [slug (second (re-find #"github\.com[:/]([^/]+/[^/.]+)" repo))
        raw  (if slug
               (str "https://raw.githubusercontent.com/" slug "/main/install.sh")
               "<url of this install.sh>")]
    (-> (slurp (str (fs/path (sub/root) "lib" "bbsub" "templates" "install.sh")))
        (str/replace "{name}" n)
        (str/replace "{repo}" repo)
        (str/replace "{raw}" raw)
        (str/replace "{slug}" (or slug "OWNER/REPO")))))

(def readme
  "# {name}

Built with bbsub: every file in `cmd/` is a command. See CONVENTIONS.md.

    bin/{name}                     # list commands
    bin/{name} new deploy          # add cmd/deploy.clj, then edit it
    eval \"$(bin/{name} shell)\"     # PATH and tab completion (add to your shell rc)
    bb test                        # framework tests

Only a POSIX shell is needed: bin/{name} fetches babashka if it isn't installed.
To install it on another machine (clone + `setup`), see install.sh.
")

(let [argv    (vec *command-line-args*)
      ri      (.indexOf argv "--repo")
      repo    (when (>= ri 0) (get argv (inc ri)))
      [n dir] (if (>= ri 0) (concat (subvec argv 0 ri) (subvec argv (min (count argv) (+ ri 2)))) argv)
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
    (let [f (fs/path target "install.sh")]
      (spit (str f) (installer n (or repo (str "https://github.com/OWNER/" n))))
      (fs/set-posix-file-permissions f "rwxr-xr-x"))
    (when (and (not here?) (fs/which "git"))
      (p/shell {:dir (str target) :out :string} "git" "init" "-q"))
    (println (str (if here? "made this checkout into " "created ") n " at " target "\n"
                  (when-not here? (str "\n  cd " (fs/relativize (fs/cwd) target)))
                  "\n  bin/" n "                    # list commands"
                  "\n  bin/" n " new <command>      # add one"
                  "\n  eval \"$(bin/" n " shell)\"    # PATH + completion"
                  (when-not repo (str "\n\ninstall.sh says https://github.com/OWNER/" n "; fix that once the repo exists."))
                  (when here? "\n\nThe git history is still bbsub's; `git remote rename origin bbsub` keeps it for updates.")))))
