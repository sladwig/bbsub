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
;;
;; Into an existing project (dir exists, e.g. your app repo) it only adds
;; files: bin/<name>, lib/bbsub/, the built-in commands, cmd/CONVENTIONS.md
;; and install.sh. Nothing there is overwritten, and its bb.edn stays as it
;; is: its tasks become commands of the tool.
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

(defn stage!
  "The complete new tool in a temp dir."
  [n repo]
  (let [dir (fs/path (fs/create-temp-dir) n)]
    (fs/copy-tree (sub/root) dir)
    (doseq [x (concat [".git" ".cpcache"] left-behind) :let [f (fs/path dir x)] :when (fs/exists? f)]
      (fs/delete-tree f))
    (fs/move (fs/path dir "bin" (sub/tool)) (fs/path dir "bin" n))
    ;; bbsub's MIT notice covers the framework, not the new tool: it goes with lib/bbsub
    (when (fs/exists? (fs/path dir "LICENSE"))
      (fs/move (fs/path dir "LICENSE") (fs/path dir "lib" "bbsub" "LICENSE") {:replace-existing true}))
    (spit (str (fs/path dir "README.md")) (str/replace readme "{name}" n))
    (let [f (fs/path dir "install.sh")]
      (spit (str f) (installer n (or repo (str "https://github.com/OWNER/" n))))
      (fs/set-posix-file-permissions f "rwxr-xr-x"))
    dir))

(defn add-to-project!
  "Copy the staged tool's files into an existing project, skipping any that
  exist. Returns the relative paths added and skipped."
  [stage target]
  (let [had-bb-edn? (fs/exists? (fs/path target "bb.edn"))]
    ;; a project keeps its own README, tests and bb.edn; the rules go in cmd/
    (fs/move (fs/path stage "CONVENTIONS.md") (fs/path stage "cmd" "CONVENTIONS.md"))
    (doseq [x ["README.md" "test" ".gitignore"]] (fs/delete-tree (fs/path stage x)))
    (if had-bb-edn?
      (fs/delete (fs/path stage "bb.edn"))
      (spit (str (fs/path stage "bb.edn")) "{:paths [\"lib\"]\n :deps {}\n :tasks {}}\n"))
    (group-by first
              (for [f (fs/glob stage "**") :when (fs/regular-file? f)
                    :let [rel (str (fs/relativize stage f)), to (fs/path target rel)]]
                (if (fs/exists? to)
                  [:skipped rel]
                  (do (fs/create-dirs (fs/parent to))
                      (fs/copy f to {:copy-attributes true})
                      [:added rel]))))))

(let [argv    (vec *command-line-args*)
      ri      (.indexOf argv "--repo")
      repo    (when (>= ri 0) (get argv (inc ri)))
      [n dir] (if (>= ri 0) (concat (subvec argv 0 ri) (subvec argv (min (count argv) (+ ri 2)))) argv)
      root    (sub/root)]
  (when-not (and n (re-matches #"[a-z][a-z0-9-]*" n))
    (sub/die (str "usage: " (sub/invocation ["init"]) " <name> [dir|.]   (name: lowercase, digits, dashes)")))
  (let [target   (fs/normalize (fs/absolutize (or dir n)))
        here?    (and (fs/exists? target) (= (fs/real-path target) (fs/real-path root)))
        project? (and (fs/exists? target) (not here?))
        stage    (stage! n repo)]
    (when (and project? (not (fs/directory? target)))
      (sub/die (str target " isn't a directory")))
    (cond
      here?
      (do (doseq [x left-behind :let [f (fs/path target x)] :when (fs/exists? f)]
            (fs/delete-tree f))
          (fs/delete (fs/path target "bin" (sub/tool)))
          (doseq [x ["README.md" "install.sh" (str "bin/" n)]]
            (fs/copy (fs/path stage x) (fs/path target x) {:copy-attributes true})))

      project?
      (let [{:keys [added skipped]} (add-to-project! stage target)]
        (println (str "added " (count added) " files to " target))
        (doseq [[_ rel] skipped] (println "  kept existing" rel)))

      :else
      (do (fs/copy-tree stage target {:copy-attributes true})
          (when (fs/which "git")
            (p/shell {:dir (str target) :out :string} "git" "init" "-q"))))
    (fs/delete-tree (fs/parent stage))
    (println (str (cond here? "made this checkout into " project? "\nmade a tool, " :else "created ")
                  n " at " target "\n"
                  (when-not (or here? project?) (str "\n  cd " (fs/relativize (fs/cwd) target)))
                  "\n  bin/" n "                    # list commands"
                  "\n  bin/" n " new <command>      # add one"
                  "\n  eval \"$(bin/" n " shell)\"    # PATH + completion"
                  (when-not repo (str "\n\ninstall.sh says https://github.com/OWNER/" n "; fix that once the repo exists."))
                  (when here? "\n\nThe git history is still bbsub's; `git remote rename origin bbsub` keeps it for updates.")))))
