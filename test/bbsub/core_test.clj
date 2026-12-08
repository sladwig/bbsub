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

(use-fixtures :each
  (fn [t]
    (fs/with-temp-dir [root {}]
      (write! root "cmd/a.clj" ";; Summary: Do a\n;; Usage: <x>\n;; Usage: --all\n;; Complete: one two\n;;\n;; Long help.\n;; Summary: not a header down here\n(println :a)\n")
      (write! root "cmd/g/README.md" "# g\n\nGroup g.\n")
      (write! root "cmd/g/b.clj" ";; Summary: Do b\n(println :b)\n")
      (write! root "cmd/g/sh" "#!/bin/sh\n# Summary: Shell\n# Provide completions\necho sh\n" :exec? true)
      (write! root "cmd/_hidden.clj" "(println :hidden)\n")
      (write! root "cmd/notes.txt" "not a command\n")
      (sub/init! {:root root :tool "t"})
      (binding [*root* root] (t)))))

(deftest entries-test
  (is (= ["a" "g"] (map first (sub/entries (sub/cmd-dir)))) "hidden files and non-commands are left out")
  (is (= ["b" "sh"] (map first (sub/entries (fs/path (sub/cmd-dir) "g"))))))

(deftest resolve-words-test
  (let [r #(-> (sub/resolve-words %) (update :path (fn [p] (str (fs/relativize *root* p)))))]
    (is (= {:path "cmd/a.clj" :words ["a"] :args ["1" "2"]} (r ["a" "1" "2"])))
    (is (= {:path "cmd/g/b.clj" :words ["g" "b"] :args []} (r ["g" "b"])))
    (is (= {:path "cmd/g/sh" :words ["g" "sh"] :args ["x"]} (r ["g" "sh" "x"])))
    (is (= {:path "cmd/g" :words ["g"] :args ["nope"]} (r ["g" "nope"])) "stops at the deepest group")
    (is (= {:path "cmd/_hidden.clj" :words ["_hidden"] :args []} (r ["_hidden"])) "hidden still runs")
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

(deftest complete-test
  (is (= ["a" "g"] (sub/complete [])))
  (is (= ["b" "sh"] (sub/complete ["g"])))
  (is (= ["one" "two"] (sub/complete ["a"])))
  (is (nil? (sub/complete ["g" "b"])) "no opinion: the shell completes files")
  (is (nil? (sub/complete ["nope"])))
  (is (= "sh\n" (sub/complete ["g" "sh"])) "dynamic completion runs the command"))

;; ---------------------------------------------------------------- end to end

(defn- tool!
  "A copy of this tool's framework in a temp dir, as bin/t, without its own
  commands except the built-in ones."
  [dir]
  (doseq [x ["bin" "lib"]] (fs/copy-tree (fs/path repo x) (fs/path dir x)))
  (fs/copy (fs/path repo "bb.edn") dir)
  (fs/create-dirs (fs/path dir "cmd"))
  (doseq [c ["help" "commands" "completions" "new" "shell"]]
    (fs/copy (fs/path repo "cmd" (str c ".clj")) (fs/path dir "cmd")))
  (let [[bin] (fs/list-dir (fs/path dir "bin"))]
    (fs/move bin (fs/path dir "bin" "t")))
  (fn [& args]
    (let [r (apply p/sh {:dir "/"} (str (fs/path dir "bin" "t")) args)]
      (assoc r :out (str/trim (:out r))))))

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
        (testing "a symlinked tool keeps its name and finds its root"
          (fs/create-sym-link (fs/path dir "o") (fs/path ops "bin" "ops"))
          (is (str/starts-with? (:out (p/sh (str (fs/path dir "o")))) "Usage: ops <command>")))))))
