(ns bbsub.core-test
  "Framework tests. They build their own command trees in temp dirs and
  don't touch this tool's cmd/, so they keep passing in tools made by
  `bbsub init`."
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
         new      {:doc \"shadowed by cmd/new.clj\" :task (println \"TASK NEW\")}
         -private (println \"private\")
         hidden   {:private true :task (println \"hidden\")}}}")


(use-fixtures :each
  (fn [t]
    (fs/with-temp-dir [root {}]
      (write! root "cmd/a.clj" ";; Summary: Do a\n;; Usage: <x>\n;; Usage: --all\n;; Complete: one two\n;;\n;; Long help.\n;; Summary: not a header down here\n(println :a)\n")
      (write! root "cmd/g/README.md" "# g\n\nGroup g.\n")
      (write! root "cmd/g/b.clj" ";; Summary: Do b\n(println :b)\n")
      (write! root "cmd/g/sh" "#!/bin/sh\n# Summary: Shell\n# Provide completions\necho sh\n" :exec? true)
      (write! root "cmd/_hidden.clj" "(println :hidden)\n")
      (write! root "cmd/notes.txt" "not a command\n")
      (write! root "cmd/m.edn" ";; Summary: Mounted\n{:repo \"acme/m\" :tool \"mt\"}\n")
      (sub/init! {:root root :tool "t"})
      (binding [*root* root] (t)))))

(deftest entries-test
  (is (= ["a" "g" "m"] (map first (sub/entries (sub/cmd-dir)))) "hidden files and non-commands are left out")
  (is (= ["b" "sh"] (map first (sub/entries (fs/path (sub/cmd-dir) "g"))))))

(deftest resolve-words-test
  (let [r #(-> (sub/resolve-words %) (update :path (fn [p] (str (fs/relativize *root* p)))))]
    (is (= {:path "cmd/a.clj" :words ["a"] :args ["1" "2"]} (r ["a" "1" "2"])))
    (is (= {:path "cmd/g/b.clj" :words ["g" "b"] :args []} (r ["g" "b"])))
    (is (= {:path "cmd/g/sh" :words ["g" "sh"] :args ["x"]} (r ["g" "sh" "x"])))
    (is (= {:path "cmd/g" :words ["g"] :args ["nope"]} (r ["g" "nope"])) "stops at the deepest group")
    (is (= {:path "cmd/_hidden.clj" :words ["_hidden"] :args []} (r ["_hidden"])) "hidden still runs")
    (is (= {:path "cmd/m.edn" :words ["m"] :args ["x" "y"]} (r ["m" "x" "y"])) "a mount takes everything after it")
    (testing "never escapes cmd/"
      (is (= "cmd" (:path (r ["../cmd" "a"]))))
      (is (= "cmd" (:path (r ["g/b"]))))
      (is (= "cmd" (:path (r ["--help"])))))))

(deftest doc-test
  (let [d (sub/doc (fs/path (sub/cmd-dir) "a.clj"))]
    (is (= "Do a" (:summary d)))
    (is (= ["<x>" "--all"] (:usage d)))
    (is (= ["one" "two"] (:complete d)))
    (is (= "Long help.\nSummary: not a header down here" (:help d)) "headers only count in the first paragraph"))
  (is (:dynamic? (sub/doc (fs/path (sub/cmd-dir) "g" "sh"))))
  (is (= "Group g." (sub/summary (fs/path (sub/cmd-dir) "g")))))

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
  (is (= ["a" "g" "m"] (sub/complete [])))
  (is (= ["b" "sh"] (sub/complete ["g"])))
  (is (= ["one" "two"] (sub/complete ["a"])))
  (is (nil? (sub/complete ["g" "b"])) "no opinion: the shell completes files")
  (is (nil? (sub/complete ["nope"])))
  (is (= "sh\n" (sub/complete ["g" "sh"])) "dynamic completion runs the command")
  (is (nil? (sub/complete ["m"])) "a mount that isn't cloned yet has no opinion"))

;; ---------------------------------------------------------------- end to end

(defn- tool!
  "A copy of this tool's framework in dir, as bin/<name> (default t), with
  only the built-in commands. Returns a fn that runs it."
  ([dir] (tool! dir "t"))
  ([dir name]
   (doseq [x ["bin" "lib"]] (fs/copy-tree (fs/path repo x) (fs/path dir x)))
   (fs/copy (fs/path repo "bb.edn") dir)
   (fs/create-dirs (fs/path dir "cmd"))
   (doseq [c ["help" "commands" "completions" "new" "shell"]]
     (fs/copy (fs/path repo "cmd" (str c ".clj")) (fs/path dir "cmd")))
   (let [[bin] (fs/list-dir (fs/path dir "bin"))]
     (fs/move bin (fs/path dir "bin" name)))
   (fn [& args]
     (let [r (apply p/sh {:dir "/"} (str (fs/path dir "bin" name)) args)]
       (assoc r :out (str/trim (:out r)))))))

(defn- commit! [dir]
  (doseq [cmd [["git" "init" "-q" "-b" "main"] ["git" "add" "-A"]
               ["git" "-c" "user.email=t@t" "-c" "user.name=t" "commit" "-qm" "init"]]]
    (apply p/shell {:dir (str dir) :out :string :err :string} cmd)))

(deftest end-to-end-test
  (fs/with-temp-dir [dir {}]
    (let [t (tool! dir)]
      (testing "new writes a working command, group README included"
        (is (zero? (:exit (t "new" "db" "backup"))))
        (is (fs/exists? (fs/path dir "cmd/db/README.md")))
        (is (= "db backup [x] {:dry-run true}" (:out (t "db" "backup" "x" "--dry-run")))))
      (testing "new --sh writes an executable that sees BBSUB_ROOT"
        (t "new" "db" "dump" "--sh")
        (spit (str (fs/path dir "cmd/db/dump")) "#!/bin/sh\necho \"$BBSUB_TOOL $BBSUB_ROOT $*\"\n")
        (is (= (str "t " (fs/real-path dir) " 1") (:out (t "db" "dump" "1")))))
      (testing "new refuses to overwrite"
        (is (= 1 (:exit (t "new" "db" "backup")))))
      (testing "completion"
        (is (= "backup\ndump" (:out (t "completions" "db"))))
        (is (= "backup\ndump" (:out (t "completions" "help" "db"))) "help completes through itself")
        (is (str/includes? (:out (t "completions")) "db")))
      (testing "help and errors"
        (is (str/starts-with? (:out (t "db" "backup" "--help")) "Usage: t db backup <thing> [--dry-run]"))
        (let [r (t "db" "bakup")]
          (is (= 1 (:exit r)))
          (is (str/includes? (:err r) "Did you mean: t db backup"))))
      (testing "shell setup names the tool"
        (is (str/includes? (:out (t "shell" "zsh")) "compdef _t t"))))))

(deftest init-test
  ;; only bbsub itself has `init`; tools made with it skip this
  (when (fs/exists? (fs/path repo "cmd" "init.clj"))
    (fs/with-temp-dir [dir {}]
      (let [[bin] (fs/list-dir (fs/path repo "bin"))
            r     (p/sh {:dir (str dir)} (str bin) "init" "ops")
            ops   (fs/path dir "ops")]
        (is (zero? (:exit r)) (:err r))
        (is (fs/exists? (fs/path ops "bin" "ops")))
        (is (not (fs/exists? (fs/path ops "cmd" "init.clj"))))
        (is (not (fs/exists? (fs/path ops "cmd" "example"))))
        (testing "the new tool's installer clones it and runs its setup"
          (is (str/includes? (slurp (str (fs/path ops "install.sh"))) "repo=${INSTALL_REPO:-https://github.com/OWNER/ops}"))
          (spit (str (fs/path ops "cmd" "setup.clj")) "(println \"ops setup ran\")\n")
          (commit! ops)
          (let [r (p/sh {:dir (str dir) :in "" :extra-env {"INSTALL_REPO" (str ops)}}
                        "sh" (str (fs/path ops "install.sh")) "copy")]
            (is (zero? (:exit r)) (:err r))
            (is (str/includes? (:out r) "ops setup ran"))
            (is (fs/exists? (fs/path dir "copy" "bin" "ops")))))
        (is (fs/exists? (fs/path ops "lib" "bbsub" "LICENSE")))
        (is (not (fs/exists? (fs/path ops "LICENSE"))) "bbsub's license stays with the framework")
        (testing "init into an existing project adds files and changes none"
          (let [proj (fs/path dir "proj")]
            (write! proj "bb.edn" project-bb-edn)
            (write! proj "README.md" "# proj\n")
            (let [r (p/sh {:dir (str dir)} (str bin) "init" "proj" "proj")]
              (is (zero? (:exit r)) (:err r)))
            (is (= project-bb-edn (slurp (str (fs/path proj "bb.edn")))))
            (is (= "# proj\n" (slurp (str (fs/path proj "README.md")))))
            (is (not (fs/exists? (fs/path proj "test"))))
            (is (fs/exists? (fs/path proj "cmd" "CONVENTIONS.md")))
            (is (str/includes? (:out (p/sh (str (fs/path proj "bin" "proj")) "dev")) "dev in"))
            (testing "and running it again is harmless"
              (is (zero? (:exit (p/sh {:dir (str dir)} (str bin) "init" "proj" "proj")))))))
        (testing "a symlinked tool keeps its name and finds its root"
          (fs/create-sym-link (fs/path dir "o") (fs/path ops "bin" "ops"))
          (is (str/starts-with? (:out (p/sh (str (fs/path dir "o")))) "Usage: ops <command>")))))))

(deftest steps-test
  (fs/with-temp-dir [dir {}]
    (let [t   (tool! dir)
          f   (fs/path dir "made")
          cmd (fn [body] (spit (str (fs/path dir "cmd" "s.clj"))
                               (str "(require '[bbsub.steps :as steps] '[babashka.fs :as fs])\n" body)))]
      (cmd (str "(steps/run! [{:name \"make\" :done? #(fs/exists? \"" f "\") :run! #(spit \"" f "\" \"x\")}
                              {:name \"skip\" :when (constantly false) :run! #(throw (ex-info \"no\" {}))}
                              {:name \"manual\" :done? (constantly true) :run! (steps/manual \"do it\")}]
                             *command-line-args*)"))
      (testing "--status changes nothing"
        (is (str/includes? (:out (t "s" "--status")) "· make  pending"))
        (is (not (fs/exists? f))))
      (testing "runs what isn't done, skips what doesn't apply"
        (let [out (:out (t "s"))]
          (is (str/includes? out "→ make"))
          (is (str/includes? out "– skip (not on this machine)"))
          (is (str/includes? out "All 3 steps done.")))
        (is (fs/exists? f)))
      (testing "a second run skips it"
        (is (not (str/includes? (:out (t "s")) "→ make"))))
      (testing "a failing step stops the run, says how to resume, exits 1"
        (cmd "(steps/run! [{:name \"broken\" :done? (constantly false) :run! (steps/manual \"install foo\")}
                           {:name \"never\" :run! #(println \"NEVER\")}])")
        (let [r (t "s")]
          (is (= 1 (:exit r)))
          (is (str/includes? (:out r) "✗ broken: install foo"))
          (is (str/includes? (:out r) "run 't s' again"))
          (is (not (str/includes? (:out r) "NEVER"))))))))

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
      (write! src "seed/cmd/setup.clj" (str ";; Summary: Company setup\n(spit \"" log "\" \"seed setup\\n\" :append true)\n"))
      (write! src "app/cmd/setup.clj" (str ";; Summary: App setup\n(require '[bbsub.core :as sub])\n(sub/call \"seed\" \"setup\")\n(spit \"" log "\" \"app setup\\n\" :append true)\n"))
      (commit! (fs/path src "seed"))
      (commit! (fs/path src "app"))
      (p/shell {:dir (str dir) :out :string :err :string} "git" "clone" "-q" (str (fs/path src "app")) (str (fs/path ws "app")))
      (let [app (fn [& args] (let [r (apply p/sh (str (fs/path ws "app" "bin" "app")) args)]
                               (assoc r :out (str/trim (:out r)))))
            seed (fn [& args] (let [r (apply p/sh (str (fs/path ws "seed" "bin" "seed")) args)]
                                (assoc r :out (str/trim (:out r)))))]
        (testing "app setup clones seed next to it and runs seed setup first"
          (is (zero? (:exit (app "setup"))))
          (is (fs/exists? (fs/path ws "seed" "bin" "seed")))
          (is (= "seed setup\napp setup\n" (slurp (str log)))))
        (testing "the mount works the other way round, with help and completion"
          (is (str/includes? (:out (seed "completions" "app")) "setup"))
          (is (str/includes? (:out (seed "help" "app" "setup")) "App setup"))
          (is (zero? (:exit (seed "app" "setup")))))
        (testing "a mounted tool's bb tasks work through the mount"
          (spit (str (fs/path ws "app" "bb.edn")) "{:tasks {dev {:doc \"Dev\" :task (println \"app dev\")}}}")
          (is (= "app dev" (:out (seed "app" "dev")))))
        (testing "a call loop is caught"
          (spit (str (fs/path ws "seed" "cmd" "setup.clj"))
                "(require '[bbsub.core :as sub])\n(sub/call \"app\" \"setup\")\n")
          (let [r (app "setup")]
            (is (= 1 (:exit r)))
            (is (str/includes? (:err r) "call loop: app setup → seed setup → app setup"))))))))

(deftest tasks-test
  (fs/with-temp-dir [dir {}]
    (let [t (tool! dir)]
      (spit (str (fs/path dir "bb.edn")) project-bb-edn)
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
      (testing "cmd/ wins on a name clash"
        (is (not (str/includes? (:out (t "new" "x")) "TASK NEW"))))
      (testing "help, -h, completion, commands, did-you-mean"
        (is (str/includes? (:out (t "help" "test")) "Project tests"))
        (is (str/includes? (:out (t "test" "-h")) "after: lint"))
        (is (str/includes? (:out (t "completions")) "dev"))
        (is (str/includes? (:out (t "commands")) "lint"))
        (is (str/includes? (:err (t "tset")) "Did you mean: t test"))))))
