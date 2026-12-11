(ns bbsub.core-test
  "Framework tests. They build their own tools in temp dirs, running
  against this checkout's lib/ (BBSUB_LIB), and never touch its script/.
  release-test builds real release archives and fetches them from disk.
  `bb test` or `bin/bbsub test` runs them."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [bbsub.core :as sub]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]))

(def repo (-> *file* fs/parent fs/parent fs/parent fs/absolutize))

(defn- write! [root rel content & {:keys [exec?]}]
  (let [f (fs/path root rel)]
    (fs/create-dirs (fs/parent f))
    (spit (str f) content)
    (when exec? (fs/set-posix-file-permissions f "rwxr-xr-x"))
    f))

(def ^:dynamic *root* nil)

(def ^:private project-bb-edn
  "{:paths [\"src\"]
 :tasks {dev      {:doc \"Start dev\" :task (println \"dev in\" (str (babashka.fs/cwd)) *command-line-args*)}
         test     {:doc \"Project tests\" :depends [lint] :task (println \"tests\")}
         lint     (println \"lint\")
         fail     {:task (System/exit 3)}
         new      {:doc \"Task named like a built-in\" :task (println \"TASK NEW\")}
         clash    {:doc \"shadowed by script/clash.clj\" :task (println \"TASK CLASH\")}
         -private (println \"private\")
         hidden   {:private true :task (println \"hidden\")}}}")


(use-fixtures :each
  (fn [t]
    (fs/with-temp-dir [root {}]
      (write! root "script/a.clj" ";; Summary: Do a\n;; Usage: <x>\n;; Usage: --all\n;; Complete: one two\n;;\n;; Long help.\n;; Summary: not a header down here\n(println :a)\n")
      (write! root "script/g/README.md" "# g\n\nGroup g.\n")
      (write! root "script/g/b.clj" ";; Summary: Do b\n(println :b)\n")
      (write! root "script/g/sh" "#!/bin/sh\n# Summary: Shell\n# Provide completions\necho sh\n" :exec? true)
      (write! root "script/_hidden.clj" "(println :hidden)\n")
      (write! root "script/notes.txt" "not a command\n")
      (write! root "script/m.edn" ";; Summary: Mounted\n{:repo \"acme/m\" :tool \"mt\"}\n")
      (sub/init! {:root root :tool "t"})
      (binding [*root* root] (t)))))

(deftest entries-test
  (is (= ["a" "g" "m"] (map first (sub/entries (sub/cmd-dir)))) "hidden files and non-commands are left out")
  (is (= ["b" "sh"] (map first (sub/entries (fs/path (sub/cmd-dir) "g"))))))

(deftest resolve-words-test
  (let [r #(-> (sub/resolve-words %) (update :path (fn [p] (str (fs/relativize *root* p)))))]
    (is (= {:path "script/a.clj" :words ["a"] :args ["1" "2"]} (r ["a" "1" "2"])))
    (is (= {:path "script/g/b.clj" :words ["g" "b"] :args []} (r ["g" "b"])))
    (is (= {:path "script/g/sh" :words ["g" "sh"] :args ["x"]} (r ["g" "sh" "x"])))
    (is (= {:path "script/g" :words ["g"] :args ["nope"]} (r ["g" "nope"])) "stops at the deepest group")
    (is (= {:path "script/_hidden.clj" :words ["_hidden"] :args []} (r ["_hidden"])) "hidden still runs")
    (is (= {:path "script/m.edn" :words ["m"] :args ["x" "y"]} (r ["m" "x" "y"])) "a mount takes everything after it")
    (testing "never escapes script/"
      (is (= "script" (:path (r ["../script" "a"]))))
      (is (= "script" (:path (r ["g/b"]))))
      (is (= "script" (:path (r ["--help"])))))))

(deftest doc-test
  (let [d (sub/doc (fs/path (sub/cmd-dir) "a.clj"))]
    (is (= "Do a" (:summary d)))
    (is (= ["<x>" "--all"] (:usage d)))
    (is (= ["one" "two"] (:complete d)))
    (is (= "Long help.\nSummary: not a header down here" (:help d)) "headers only count in the first paragraph"))
  (is (:dynamic? (sub/doc (fs/path (sub/cmd-dir) "g" "sh"))))
  (is (= "Group g." (sub/summary (fs/path (sub/cmd-dir) "g")))))

(deftest commands-dir-test
  (is (= (fs/path *root* "script") (sub/cmd-dir)) "script/ by default")
  (write! *root* "tools/x.clj" "(println :x)\n")
  (write! *root* "bb.edn" "{:bbsub/commands \"tools\"}")
  (is (= (fs/path *root* "tools") (sub/cmd-dir)) ":bbsub/commands in bb.edn")
  (is (= ["x"] (map first (sub/entries (sub/cmd-dir)))))
  (is (= "tools/x.clj" (str (fs/relativize *root* (:path (sub/resolve-words ["x"])))))))

(deftest workspace-and-mount-test
  (is (= (fs/parent *root*) (sub/workspace)) "default: the folder holding the tool")
  (let [m (sub/mount-info (fs/path (sub/cmd-dir) "m.edn"))]
    (is (= "mt" (:tool m)))
    (is (= (fs/path (fs/parent *root*) "mt") (:dir m)))
    (is (= (fs/path (fs/parent *root*) "mt" "bin" "mt") (:bin m))))
  (is (= "Mounted" (sub/summary (fs/path (sub/cmd-dir) "m.edn"))))
  (write! *root* "bb.edn" "{:bbsub/workspace \"../ws\"}")
  (is (= (fs/normalize (fs/path *root* ".." "ws")) (sub/workspace)) "bb.edn :bbsub/workspace, relative to the tool"))

(deftest complete-test
  (is (= ["a" "g" "m" "commands" "help" "new" "shell" "skill" "upgrade" "vendor"] (sub/complete [])) "commands, then built-ins")
  (is (= ["b" "sh"] (sub/complete ["g"])))
  (is (= ["one" "two"] (sub/complete ["a"])))
  (is (nil? (sub/complete ["g" "b"])) "no opinion: the shell completes files")
  (is (nil? (sub/complete ["nope"])))
  (is (= "sh\n" (sub/complete ["g" "sh"])) "dynamic completion runs the command")
  (is (nil? (sub/complete ["m"])) "a mount that isn't cloned yet has no opinion"))

;; ---------------------------------------------------------------- end to end

(def ^:private dev-env
  "Run tools on this checkout's framework, not a fetched release."
  {"BBSUB_LIB" (str (fs/path repo "lib"))})

(defn- runner [bin & {:keys [env]}]
  (fn [& args]
    (let [r (apply p/sh {:dir "/" :extra-env (merge dev-env env)} (str bin) args)]
      (assoc r :out (str/trim (:out r))))))

(defn- tool!
  "A new tool in dir: just bin/<name> (default t). Returns a fn that runs it."
  ([dir] (tool! dir "t"))
  ([dir name]
   (let [bin (fs/path dir "bin" name)]
     (fs/create-dirs (fs/parent bin))
     (fs/copy (fs/path repo "bin" "bbsub") bin)
     (runner bin))))

(defn- commit! [dir]
  (doseq [cmd [["git" "init" "-q" "-b" "main"] ["git" "add" "-A"]
               ["git" "-c" "user.email=t@t" "-c" "user.name=t" "commit" "-qm" "init"]]]
    (apply p/shell {:dir (str dir) :out :string :err :string} cmd)))

(deftest end-to-end-test
  (fs/with-temp-dir [dir {}]
    (let [t (tool! dir)]
      (testing "a tool with no script/ lists the built-ins"
        (let [out (:out (t))]
          (is (str/includes? out "no commands yet"))
          (is (str/includes? out "Built-in: commands  help  new  shell  skill  upgrade  vendor"))))
      (testing "new writes a working command, group README included"
        (is (zero? (:exit (t "new" "db" "backup"))))
        (is (fs/exists? (fs/path dir "script/db/README.md")))
        (is (= "db backup [x] {:dry-run true}" (:out (t "db" "backup" "x" "--dry-run")))))
      (testing "new --sh writes an executable that sees BBSUB_ROOT"
        (t "new" "db" "dump" "--sh")
        (spit (str (fs/path dir "script/db/dump")) "#!/bin/sh\necho \"$BBSUB_TOOL $BBSUB_ROOT $*\"\n")
        (is (= (str "t " (fs/real-path dir) " 1") (:out (t "db" "dump" "1")))))
      (testing "new refuses to overwrite"
        (is (= 1 (:exit (t "new" "db" "backup")))))
      (testing "completion"
        (is (= "backup\ndump" (:out (t "_completions" "db"))))
        (is (= "backup\ndump" (:out (t "_completions" "help" "db"))) "help completes through itself")
        (is (str/includes? (:out (t "_completions")) "db"))
        (is (not (str/includes? (:out (t "_completions")) "_completions")) "hidden built-ins stay hidden"))
      (testing "help and errors"
        (is (str/starts-with? (:out (t "db" "backup" "--help")) "Usage: t db backup <thing> [--dry-run]"))
        (is (str/starts-with? (:out (t "help" "new")) "Usage: t new"))
        (let [r (t "db" "bakup")]
          (is (= 1 (:exit r)))
          (is (str/includes? (:err r) "Did you mean: t db backup"))))
      (testing "a script/ file replaces a built-in"
        (write! dir "script/shell.clj" "(println \"my shell\")\n")
        (is (= "my shell" (:out (t "shell")))))
      (testing "shell setup names the tool"
        (fs/delete (fs/path dir "script/shell.clj"))
        (is (str/includes? (:out (t "shell" "zsh")) "compdef _t t"))))))

(deftest skill-test
  (fs/with-temp-dir [dir {}]
    (let [t      (tool! dir "acme-ops")
          md     (fs/path dir ".agents" "skills" "acme-ops" "SKILL.md")
          claude (fs/path dir ".claude" "skills" "acme-ops")]
      (testing "writes an agentskills.io SKILL.md and links it for Claude Code"
        (is (zero? (:exit (t "skill"))))
        (let [text (slurp (str md))
              [_ front] (re-find #"(?s)^---\n(.*?)\n---\n" text)
              name (second (re-find #"(?m)^name: (.*)$" front))
              desc (second (re-find #"(?m)^description: (.*)$" front))]
          (is (= "acme-ops" name (str (fs/file-name (fs/parent md)))) "name matches its dir")
          (is (re-matches #"[a-z0-9]+(-[a-z0-9]+)*" name))
          (is (<= 1 (count desc) 1024))
          (is (str/includes? text "bin/acme-ops help <command...>"))
          (is (str/includes? text "script/<group>/<name>.clj"))
          (is (not (re-find #"\{(tool|skill|cmds|version|repo)\}" text)) "no placeholders left"))
        (is (fs/sym-link? claude))
        (is (= (slurp (str md)) (slurp (str (fs/path claude "SKILL.md"))))))
      (testing "running it again refreshes, and keeps a hand-edited skill"
        (is (zero? (:exit (t "skill"))))
        (spit (str md) "---\nname: acme-ops\ndescription: mine\n---\nmine\n")
        (is (str/includes? (:out (t "skill")) "kept"))
        (is (str/ends-with? (slurp (str md)) "mine\n")))
      (testing "--remove takes both out"
        (is (zero? (:exit (t "skill" "--remove"))))
        (is (not (fs/exists? (fs/path dir ".agents"))))
        (is (not (fs/exists? (fs/path dir ".claude"))))))))

(deftest init-test
  ;; only bbsub itself has `init`
  (when (fs/exists? (fs/path repo "script" "init.clj"))
    (fs/with-temp-dir [dir {}]
      (let [bbsub (fs/path repo "bin" "bbsub")
            init  (fn [& args] (apply p/sh {:dir (str dir) :extra-env dev-env} (str bbsub) "init" args))
            ops   (fs/path dir "ops")]
        (testing "a new tool is bin/<name> and a README (plus lib/bbsub while bbsub has no release pinned)"
          (let [r (init "ops")]
            (is (zero? (:exit r)) (:err r)))
          (is (fs/executable? (fs/path ops "bin" "ops")))
          (is (= (seq (fs/read-all-bytes (fs/path repo "bin" "bbsub.cmd")))
                 (seq (fs/read-all-bytes (fs/path ops "bin" "ops.cmd"))))
              "the Windows launcher is copied byte for byte, CRLF intact")
          (is (= "bin/* text eol=lf\nbin/*.cmd text eol=crlf\n" (slurp (str (fs/path ops ".gitattributes")))))
          (is (fs/exists? (fs/path ops "README.md")))
          (is (fs/exists? (fs/path ops ".git")))
          (is (not-any? #(fs/exists? (fs/path ops %)) ["script" "LICENSE" "install.sh" "bb.edn" "test"]))
          (is (str/starts-with? (:out ((runner (fs/path ops "bin" "ops")))) "Usage: ops <command>")))
        (testing "--repo adds an installer that clones the tool and runs its setup"
          (let [seed (fs/path dir "seed")]
            (init "seed" "--repo" "https://github.com/acme/seed")
            (is (str/includes? (slurp (str (fs/path seed "install.sh"))) "repo=${INSTALL_REPO:-https://github.com/acme/seed}"))
            (is (str/includes? (slurp (str (fs/path seed "install.ps1"))) "'https://github.com/acme/seed'"))
            (is (str/includes? (slurp (str (fs/path seed "install.ps1"))) "raw.githubusercontent.com/acme/seed/main/install.ps1"))
            (is (not (re-find #"\$\{?seed\b" (slurp (str (fs/path seed "install.ps1")))))
                "placeholders don't leak into PowerShell variable names")
            (write! seed "script/setup.clj" "(println \"seed setup ran\")\n")
            (commit! seed)
            (let [r (p/sh {:dir (str dir) :in "" :extra-env (assoc dev-env "INSTALL_REPO" (str seed))}
                          "sh" (str (fs/path seed "install.sh")) "copy")]
              (is (zero? (:exit r)) (:err r))
              (is (str/includes? (:out r) "seed setup ran"))
              (is (fs/exists? (fs/path dir "copy" "bin" "seed"))))))
        (testing "init into an existing project adds bin/<name> and changes nothing"
          (let [proj (fs/path dir "proj")]
            (write! proj "bb.edn" project-bb-edn)
            (write! proj "README.md" "# proj\n")
            (let [r (init "proj" "proj")]
              (is (zero? (:exit r)) (:err r)))
            (is (= project-bb-edn (slurp (str (fs/path proj "bb.edn")))))
            (is (= "# proj\n" (slurp (str (fs/path proj "README.md")))))
            (is (not (fs/exists? (fs/path proj "script"))))
            (is (str/includes? (:out ((runner (fs/path proj "bin" "proj")) "dev")) "dev in"))
            (testing "and running it again is harmless"
              (is (zero? (:exit (init "proj" "proj")))))))
        (testing "a symlinked tool keeps its name and finds its root"
          (fs/create-sym-link (fs/path dir "o") (fs/path ops "bin" "ops"))
          (is (str/starts-with? (:out ((runner (fs/path dir "o")))) "Usage: ops <command>")))))))

(deftest release-test
  ;; builds real release archives with `release --build-only` and lets a
  ;; one-file tool fetch them from disk, without BBSUB_LIB
  (when (fs/exists? (fs/path repo "script" "release.clj"))
    (fs/with-temp-dir [dir {}]
      (let [bbsub (str (fs/path repo "bin" "bbsub"))
            dist  (fs/path dir "dist")
            build (fn [v] (p/shell {:out :string :extra-env dev-env} bbsub "release" v "--build-only" "--out" (str dist))
                    (str/trim (slurp (str (fs/path dist (str "bbsub-" v ".tar.gz.sha256"))))))
            sum1  (build "9.0.0")
            _     (build "9.0.1")
            env   (-> (into {} (remove #(str/starts-with? (key %) "BBSUB_")) (System/getenv))
                      (assoc "BBSUB_CACHE" (str (fs/path dir "cache"))
                             "BBSUB_DIST" (str "file://" dist)))
            mk    (fn [name version sum]
                    (let [bin (fs/path dir name "bin" name)]
                      (fs/create-dirs (fs/parent bin))
                      (spit (str bin) (sub/pin (slurp bbsub) version sum))
                      (fs/set-posix-file-permissions bin "rwxr-xr-x")
                      (fn [& args] (let [r (apply p/sh {:dir "/" :env env} (str bin) args)]
                                     (assoc r :out (str/trim (:out r)))))))
            t     (mk "t" "9.0.0" sum1)]
        (spit (str (fs/path dir "t" "bb.edn")) "{:tasks {dev {:doc \"Dev\" :task (println \"dev!\")}}}")
        (testing "a tool that is only bin/<tool> fetches its pinned release once"
          (let [r (t "dev")]
            (is (= "dev!" (:out r)))
            (is (str/includes? (:err r) "fetching bbsub 9.0.0")))
          (is (fs/exists? (fs/path dir "cache" "bbsub-9.0.0" "lib" "bbsub" "core.clj")))
          (is (not (str/includes? (:err (t "dev")) "fetching")) "cached the second time"))
        (testing "a wrong checksum is refused and nothing is cached"
          (fs/copy (fs/path dist "bbsub-9.0.0.tar.gz") (fs/path dist "bbsub-9.0.9.tar.gz"))
          (let [r ((mk "bad" "9.0.9" "deadbeef"))]
            (is (= 1 (:exit r)))
            (is (str/includes? (:err r) "checksum mismatch")))
          (is (not (fs/exists? (fs/path dir "cache" "bbsub-9.0.9")))))
        (testing "upgrade repins bin/<tool>"
          (is (not (fs/exists? (fs/path dir "t" "bin" "t.cmd"))))
          (is (zero? (:exit (t "upgrade" "9.0.1"))))
          (is (fs/exists? (fs/path dir "t" "bin" "t.cmd")) "upgrade adds the Windows launcher")
          (testing "and adds it when already on the version (tools upgraded by a pre-0.3 framework)"
            (fs/delete (fs/path dir "t" "bin" "t.cmd"))
            (fs/delete (fs/path dir "t" ".gitattributes"))
            (let [r (t "upgrade" "9.0.1")]
              (is (str/includes? (:out r) "added bin/t.cmd") (:err r)))
            (is (fs/exists? (fs/path dir "t" "bin" "t.cmd")))
            (is (fs/exists? (fs/path dir "t" ".gitattributes"))))
          (is (= "9.0.1" (:version (sub/pins (slurp (str (fs/path dir "t" "bin" "t")))))))
          (is (= "dev!" (:out (t "dev")))))
        (testing "vendor keeps the framework in the repo; --remove goes back to fetching"
          (is (zero? (:exit (t "vendor"))))
          (is (fs/exists? (fs/path dir "t" "lib" "bbsub" "LICENSE")))
          (is (= "dev!" (:out (t "dev"))))
          (is (zero? (:exit (t "vendor" "--remove"))))
          (is (not (fs/exists? (fs/path dir "t" "lib")))))))))

(deftest steps-test
  (fs/with-temp-dir [dir {}]
    (let [t   (tool! dir)
          f   (fs/path dir "made")
          cmd (fn [body] (write! dir "script/s.clj"
                                 (str "(require '[bbsub.steps :as steps] '[babashka.fs :as fs])\n" body)))]
      (cmd (str "(steps/run! [{:name \"make\" :done? #(fs/exists? \"" f "\") :run! #(spit \"" f "\" \"x\")}
                              {:name \"skip\" :when (constantly false) :run! #(throw (ex-info \"no\" {}))}
                              {:name \"manual\" :done? (constantly true) :run! (steps/manual \"do it\")}]
                             *command-line-args*)"))
      (testing "--status changes nothing"
        (is (str/includes? (:out (t "s" "--status")) "· make  pending"))
        (is (not (fs/exists? f))))
      (testing "--check exits 1 while a step is pending"
        (let [r (t "s" "--check")]
          (is (= 1 (:exit r)))
          (is (str/includes? (:out r) "1 of 3 steps not done")))
        (is (not (fs/exists? f))))
      (testing "runs what isn't done, skips what doesn't apply"
        (let [out (:out (t "s"))]
          (is (str/includes? out "→ make"))
          (is (str/includes? out "– skip (not on this machine)"))
          (is (str/includes? out "All 3 steps done.")))
        (is (fs/exists? f)))
      (testing "a second run skips it"
        (is (not (str/includes? (:out (t "s")) "→ make"))))
      (testing "--check exits 0 once everything is done"
        (let [r (t "s" "--check")]
          (is (zero? (:exit r)))
          (is (str/includes? (:out r) "Nothing to do."))))
      (testing "a failing step stops the run, says how to resume, exits 1"
        (cmd "(steps/run! [{:name \"broken\" :done? (constantly false) :run! (steps/manual \"install foo\")}
                           {:name \"never\" :run! #(println \"NEVER\")}])")
        (let [r (t "s")]
          (is (= 1 (:exit r)))
          (is (str/includes? (:out r) "✗ broken: install foo"))
          (is (str/includes? (:out r) "run 't s' again"))
          (is (not (str/includes? (:out r) "NEVER")))))
      (let [ask (fn [in] (p/sh {:dir "/" :in in :extra-env (assoc dev-env "BBSUB_INTERACTIVE" "1")}
                               (str (fs/path dir "bin" "t")) "s"))
            g   (fs/path dir "by-hand")]
        (cmd (str "(steps/run! [{:name \"broken\" :done? #(fs/exists? \"" g "\")
                                 :run! #(throw (ex-info \"no luck\" {})) :manual \"touch it\"}
                                {:name \"after\" :run! #(println \"AFTER\")}])"))
        (testing "a failing step shows the way by hand; without a terminal it stops as before"
          (let [r (t "s")]
            (is (= 1 (:exit r)))
            (is (str/includes? (:out r) "✗ broken: no luck"))
            (is (str/includes? (:out r) "by hand: touch it"))
            (is (not (str/includes? (:out r) "AFTER")))))
        (testing "at a terminal: [a] stops"
          (let [r (ask "a\n")]
            (is (= 1 (:exit r)))
            (is (not (str/includes? (:out r) "AFTER")))))
        (testing "[s] skips it, runs the rest, and exits 1 naming it"
          (let [r (ask "s\n")]
            (is (= 1 (:exit r)))
            (is (str/includes? (:out r) "AFTER"))
            (is (str/includes? (:out r) "1 of 2 steps skipped: broken"))))
        (testing "[r] checks again: done by hand in the meantime, the run goes on"
          (let [r (ask (str "x\n" "r\n"))]             ; unknown answer asks again; still broken
            (is (= 1 (:exit r)) "end of input stops"))
          (let [script (str "(babashka.fs/create-file \"" g "\")")]
            ;; done by hand: the file appears between the failure and the answer
            (cmd (str "(steps/run! [{:name \"broken\" :done? #(fs/exists? \"" g "\")
                                     :run! #(do " script " (throw (ex-info \"no luck\" {})))}
                                    {:name \"after\" :run! #(println \"AFTER\")}])"))
            (let [r (ask "\n")]
              (is (zero? (:exit r)) (:out r))
              (is (str/includes? (:out r) "✓ broken"))
              (is (str/includes? (:out r) "All 2 steps done.")))))))))

(deftest mounts-and-call-test
  ;; seed and app mount each other; repos are local git dirs standing in for GitHub
  (fs/with-temp-dir [dir {}]
    (let [src  (fs/path dir "src")
          ws   (fs/path dir "ws")
          seed (tool! (fs/path src "seed") "seed")
          app  (tool! (fs/path src "app") "app")
          log  (fs/path dir "log")]
      (seed "new" "app" "--mount" (str (fs/path src "app")))
      (app "new" "seed" "--mount" (str (fs/path src "seed")))
      (write! src "seed/script/setup.clj" (str ";; Summary: Company setup\n(spit \"" log "\" \"seed setup\\n\" :append true)\n"))
      (write! src "app/script/setup.clj" (str ";; Summary: App setup\n(require '[bbsub.core :as sub])\n(sub/call \"seed\" \"setup\")\n(spit \"" log "\" \"app setup\\n\" :append true)\n"))
      (commit! (fs/path src "seed"))
      (commit! (fs/path src "app"))
      (p/shell {:dir (str dir) :out :string :err :string} "git" "clone" "-q" (str (fs/path src "app")) (str (fs/path ws "app")))
      (let [app  (runner (fs/path ws "app" "bin" "app"))
            seed (runner (fs/path ws "seed" "bin" "seed"))]
        (testing "app setup clones seed next to it and runs seed setup first"
          (is (zero? (:exit (app "setup"))))
          (is (fs/exists? (fs/path ws "seed" "bin" "seed")))
          (is (= "seed setup\napp setup\n" (slurp (str log)))))
        (testing "the mount works the other way round, with help and completion"
          (is (str/includes? (:out (seed "_completions" "app")) "setup"))
          (is (str/includes? (:out (seed "help" "app" "setup")) "App setup"))
          (is (zero? (:exit (seed "app" "setup")))))
        (testing "a mounted tool's bb tasks work through the mount"
          (spit (str (fs/path ws "app" "bb.edn")) "{:tasks {dev {:doc \"Dev\" :task (println \"app dev\")}}}")
          (is (= "app dev" (:out (seed "app" "dev")))))
        (testing "a call loop is caught"
          (spit (str (fs/path ws "seed" "script" "setup.clj"))
                "(require '[bbsub.core :as sub])\n(sub/call \"app\" \"setup\")\n")
          (let [r (app "setup")]
            (is (= 1 (:exit r)))
            (is (str/includes? (:err r) "call loop: app setup → seed setup → app setup"))))))))

(deftest tasks-test
  (fs/with-temp-dir [dir {}]
    (let [t (tool! dir)]
      (spit (str (fs/path dir "bb.edn")) project-bb-edn)
      (write! dir "script/clash.clj" "(println \"CMD CLASH\")\n")
      (testing "public tasks are listed, private and shadowed ones aren't"
        (let [out (:out (t))]
          (is (str/includes? out "Tasks (bb.edn):"))
          (is (str/includes? out "dev        Start dev"))
          (is (not (re-find #"private|hidden|shadowed" out)))))
      (testing "a task runs like `bb <task>` in the tool's root, args and :depends included"
        (is (= (str "dev in " (fs/real-path dir) " (--port 1)") (:out (t "dev" "--port" "1"))))
        (is (= "lint\ntests" (:out (t "test")))))
      (testing "its exit code comes through"
        (is (= 3 (:exit (t "fail")))))
      (testing "script/ beats tasks, and tasks beat built-ins"
        (is (= "CMD CLASH" (:out (t "clash"))))
        (is (= "TASK NEW" (:out (t "new" "x"))))
        (is (not (re-find #"Built-in:.* new " (:out (t))))))
      (testing "help, -h, completion, commands, did-you-mean"
        (is (str/includes? (:out (t "help" "test")) "Project tests"))
        (is (str/includes? (:out (t "test" "-h")) "after: lint"))
        (is (str/includes? (:out (t "_completions")) "dev"))
        (is (str/includes? (:out (t "commands")) "lint"))
        (is (str/includes? (:err (t "tset")) "Did you mean: t test"))))))
