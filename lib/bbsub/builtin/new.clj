;; Summary: Add a command: writes script/<group...>/<name>.clj from a template
;; Usage: [group...] <name> [--sh]
;; Usage: [group...] <name> --mount <repo>
;; Provide completions
;;
;; `new db backup` creates script/db/backup.clj (or under the dir set by
;; :bbsub/commands in bb.edn), and the db group with a
;; README.md if it doesn't exist yet. `--sh` writes an executable bash script
;; instead. The command is live right away; edit the file it prints.
;;
;; `new app --mount git@github.com:acme/app.git` mounts another bbsub tool:
;; `<tool> app ...` then runs `app ...`, cloning the repo into the workspace
;; on first use. `<repo>` can also be `owner/name`, cloned with gh.
(require '[bbsub.core :as sub]
         '[babashka.fs :as fs]
         '[clojure.string :as str])

(sub/completing
 (fn [args]
   (let [{:keys [path args]} (sub/resolve-words args)]
     (when (and (fs/directory? path) (empty? args))
       (concat (for [[n p] (sub/entries path) :when (fs/directory? p)] n) ["--sh" "--mount"])))))

(def clj-template
  ";; Summary: TODO what `{cmd}` does, in one line
;; Usage: <thing> [--dry-run]
;;
;; TODO longer help: every comment line up to the first line of code is
;; shown by `help {cmd}`.
(require '[babashka.cli :as cli]
         '[bbsub.core :as sub])

(let [{:keys [args opts]} (cli/parse-args *command-line-args* {:coerce {:dry-run :boolean}})]
  (when (empty? args) (sub/die \"{cmd}: missing <thing>\"))
  (println \"{cmd}\" args opts))
")

(def sh-template
  "#!/usr/bin/env bash
# Summary: TODO what `{cmd}` does, in one line
# Usage: [args...]
#
# Runs as its own process. $BBSUB_ROOT is the tool's dir, $BBSUB_TOOL its name.
set -euo pipefail

echo \"{cmd}: $*\"
")

;; a mount is an .edn file; its comment header works like any command's
(def mount-template
  ";; Summary: TODO what the {tool} tool is for
{:repo {repo}}
")

(defn rel [f] (str (fs/relativize (sub/root) f)))

(let [argv  (vec *command-line-args*)
      sh?   (some #{"--sh"} argv)
      mi    (.indexOf argv "--mount")
      repo  (when (>= mi 0)
              (or (get argv (inc mi)) (sub/die "--mount needs a repo, e.g. git@github.com:acme/app.git")))
      words (vec (remove #{"--sh" "--mount" repo} argv))
      cmd   (str/join " " words)]
  (when (empty? words)
    (sub/die (str "usage: " (sub/invocation ["new"]) " [group...] <name> [--sh]")))
  (doseq [w words]
    (when-not (re-matches #"[a-z0-9][a-z0-9-]*" w)
      (sub/die (str "'" w "': use lowercase letters, digits and dashes"))))
  ;; groups along the way: create missing ones, refuse to turn a command into a group
  (loop [dir (sub/cmd-dir), done [], [w & more] (butlast words)]
    (when w
      (let [d (fs/path dir w), done (conj done w)]
        (when (or (sub/command-file? d) (some #(fs/exists? (fs/path dir (str w %))) [".clj" ".edn"]))
          (sub/die (str "'" (str/join " " done) "' is a command, not a group")))
        (when-not (fs/exists? d)
          (fs/create-dirs d)
          (spit (str (fs/path d "README.md"))
                (str "# " (str/join " " done) "\n\nTODO: one line about this group, shown in its parent's listing.\n"))
          (println "created" (rel (fs/path d "README.md"))))
        (recur d done more))))
  (let [dir  (apply fs/path (sub/cmd-dir) (butlast words))
        n    (last words)
        file (fs/path dir (str n (cond repo ".edn" sh? "" :else ".clj")))]
    (when (some fs/exists? [(fs/path dir n) (fs/path dir (str n ".clj")) (fs/path dir (str n ".edn"))])
      (sub/die (str "'" cmd "' already exists")))
    (fs/create-dirs dir)
    (spit (str file) (-> (cond repo mount-template sh? sh-template :else clj-template)
                         (str/replace "{cmd}" cmd)
                         (str/replace "{tool}" n)
                         (str/replace "{repo}" (pr-str (str repo)))))   ; escapes Windows backslashes
    (when sh? (sub/make-executable! file))
    (println "created" (rel file))
    (println "try:   " (sub/invocation words) (cond repo "" sh? "hi" :else "hi --dry-run"))))
