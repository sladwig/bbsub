;; Summary: Make a tool of your own
;; Usage: <name> [dir] [--repo <url>] [--installer]
;;
;; Writes bin/<name>, a copy of bbsub's launcher pinned to the current bbsub
;; release, and bin/<name>.cmd for Windows. That is the whole tool: the framework and the built-in commands
;; (help, new, shell, upgrade, vendor ...) are fetched once and cached.
;; Commands go in script/ (`<name> new <command>`); bb.edn tasks work as they are.
;;
;; dir defaults to ./<name>. A new dir gets a README, a .gitattributes that
;; keeps the .cmd launcher's CRLF line ends, and `git init`. An existing dir,
;; such as a project repo, gets only the launchers (and a .gitattributes if
;; it has none); nothing there is changed.
;;
;; --repo (or --installer) adds install.sh and install.ps1: one-liners that
;; clone the tool, or update the clone, and run its `setup` command. Give --repo where
;; the tool will be pushed, e.g. https://github.com/acme/seed.
(require '[bbsub.core :as sub]
         '[babashka.fs :as fs]
         '[babashka.process :as p]
         '[clojure.string :as str])

(defn installer
  "install.sh or install.ps1 for the new tool, from lib/bbsub/templates."
  [template n repo]
  (let [slug (second (re-find #"github\.com[:/]([^/]+/[^/.]+)" repo))
        raw  (if slug
               (str "https://raw.githubusercontent.com/" slug "/main/install.sh")
               "<url of this install.sh>")]
    (-> (slurp (str (fs/path (sub/lib-dir) "templates" template)))
        (str/replace "{name}" n)
        (str/replace "{repo}" repo)
        (str/replace "{raw}" (str/replace raw #"install\.sh$" template))
        (str/replace "{slug}" (or slug "OWNER/REPO")))))

(defn readme [n {:keys [version repo]}]
  (str "# " n "

A command-line tool built with [bbsub](" repo "): every file in `script/` is a
command, and the tasks in `bb.edn` are commands too.

    bin/" n "                     # list commands
    bin/" n " new deploy          # add script/deploy.clj, then edit it
    eval \"$(bin/" n " shell)\"     # PATH and tab completion (add to your shell rc)

bin/" n " needs only a POSIX shell. It fetches babashka and bbsub " version "
once. Conventions: " repo "/blob/v" version "/CONVENTIONS.md
"))

(defn add! [f content & {:keys [exec?]}]
  (if (fs/exists? f)
    (do (println "  kept existing" (str f)) nil)
    (do (fs/create-dirs (fs/parent f))
        (spit (str f) content)
        (when exec? (sub/make-executable! f))
        f)))

(let [argv       (vec *command-line-args*)
      ri         (.indexOf argv "--repo")
      repo       (when (>= ri 0) (get argv (inc ri)))
      installer? (or repo (some #{"--installer"} argv))
      [n dir]    (remove #(or (str/starts-with? % "--") (= % repo)) argv)
      launcher   (slurp (str (fs/path (sub/root) "bin" (sub/tool))))
      win        (fs/read-all-bytes (fs/path (sub/root) "bin" (str (sub/tool) ".cmd")))
      pinned     (sub/pins launcher)]
  (when-not (and n (re-matches #"[a-z][a-z0-9-]*" n))
    (sub/die (str "usage: " (sub/invocation ["init"]) " <name> [dir] [--repo <url>] [--installer]")))
  (let [target   (fs/normalize (fs/absolutize (or dir n)))
        project? (fs/exists? target)]
    (when (and project? (not (fs/directory? target)))
      (sub/die (str target " isn't a directory")))
    (add! (fs/path target "bin" n) launcher :exec? true)
    (let [f (fs/path target "bin" (str n ".cmd"))]   ; bytes: keep its CRLF
      (if (fs/exists? f) (println "  kept existing" (str f)) (fs/write-bytes f win)))
    ;; the sh launcher needs LF and the cmd one CRLF, whatever core.autocrlf says
    (add! (fs/path target ".gitattributes") "bin/* text eol=lf\nbin/*.cmd text eol=crlf\n")
    (when installer?
      (let [url (or repo (str "https://github.com/OWNER/" n))]
        (add! (fs/path target "install.sh") (installer "install.sh" n url) :exec? true)
        (add! (fs/path target "install.ps1") (installer "install.ps1" n url))))
    (when-not project?
      (add! (fs/path target "README.md") (readme n pinned))
      (when (fs/which "git")
        (p/shell {:dir (str target) :out :string} "git" "init" "-q")))
    ;; no release pinned yet (an unreleased bbsub): vendor so the tool works
    (when-not (:sha256 pinned)
      (apply p/shell {:dir (str target) :extra-env {"BBSUB_LIB" (str (fs/parent (sub/lib-dir)))}}
             (concat (sub/launch-argv (sub/tool-bin target n)) ["vendor"])))
    (println (str (if project? "added " "created ") "bin/" n " in " target
                  (when (:sha256 pinned) (str " (bbsub " (:version pinned) ")")) "\n"
                  (when-not project?
                    ;; no relative path between drives on Windows
                    (str "\n  cd " (try (fs/relativize (fs/cwd) target) (catch Exception _ target))))
                  "\n  bin/" n "                    # list commands"
                  "\n  bin/" n " new <command>      # add one"
                  "\n  eval \"$(bin/" n " shell)\"    # PATH + completion"
                  "\n  (Windows: bin\\" n ".cmd, and '" n " shell powershell' for your $PROFILE)"
                  (when (and installer? (not repo))
                    (str "\n\ninstall.sh says https://github.com/OWNER/" n "; fix that once the repo exists."))))))
