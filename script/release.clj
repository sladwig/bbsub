;; Summary: Publish a bbsub release that tools pin and fetch
;; Usage: <version> [--build-only] [--out <dir>]
;;
;; Builds bbsub-<version>.tar.gz (lib/bbsub with its LICENSE, plus the
;; launcher) and its .sha256 into --out (default dist/). Without
;; --build-only it then pins bin/bbsub to it, commits, tags v<version>,
;; pushes, and creates the GitHub release with gh. `init` copies the pinned
;; launcher, and `<tool> upgrade` finds the release.
(require '[bbsub.core :as sub]
         '[babashka.fs :as fs]
         '[babashka.process :as p]
         '[clojure.string :as str])

(defn build! [version out]
  (let [stage (fs/create-temp-dir)
        lib   (fs/path stage "lib" "bbsub")
        file  (fs/path out (str "bbsub-" version ".tar.gz"))]
    (fs/copy-tree (fs/path (sub/root) "lib" "bbsub") lib)
    (doseq [f (fs/glob stage "**.DS_Store")] (fs/delete f))
    (fs/copy (fs/path (sub/root) "LICENSE") (fs/path lib "LICENSE") {:replace-existing true})
    (fs/create-dirs (fs/path stage "bin"))
    (spit (str (fs/path stage "bin" "bbsub")) (sub/pin (slurp (str (fs/path (sub/root) "bin" "bbsub"))) version ""))
    (fs/copy (fs/path (sub/root) "bin" "bbsub.cmd") (fs/path stage "bin" "bbsub.cmd"))
    (fs/create-dirs out)
    ;; COPYFILE_DISABLE: no macOS ._ files in the archive
    (p/shell {:extra-env {"COPYFILE_DISABLE" "1"}} "tar" "-czf" (str file) "-C" (str stage) "lib" "bin")
    (fs/delete-tree stage)
    (let [sum (sub/sha256-of file)]
      (spit (str file ".sha256") (str sum "\n"))
      [file sum])))

(let [argv     (vec *command-line-args*)
      version  (first (remove #(str/starts-with? % "-") argv))
      oi       (.indexOf argv "--out")
      out      (fs/absolutize (if (>= oi 0) (get argv (inc oi)) (fs/path (sub/root) "dist")))
      publish? (not (some #{"--build-only"} argv))
      git      (fn [& args] (str/trim (:out (apply p/shell {:dir (str (sub/root)) :out :string} "git" args))))]
  (when-not (and version (re-matches #"\d+\.\d+\.\d+" version))
    (sub/die "usage: release <major.minor.patch> [--build-only] [--out <dir>]"))
  (when publish?
    (when (seq (git "status" "--porcelain")) (sub/die "commit or stash your changes first"))
    (when (seq (git "tag" "-l" (str "v" version))) (sub/die (str "v" version " already exists"))))
  (let [[file sum] (build! version out)]
    (println "built" (str file) sum)
    (when publish?
      (let [self (fs/path (sub/root) "bin" "bbsub")]
        (spit (str self) (sub/pin (slurp (str self)) version sum)))
      (git "commit" "-qam" (str "release v" version))
      (git "tag" (str "v" version))
      (git "push" "-q" "origin" "HEAD" (str "v" version))
      (p/shell {:dir (str (sub/root))} "gh" "release" "create" (str "v" version)
               "--title" (str "v" version) "--notes" (str "bbsub " version)
               (str file) (str file ".sha256"))
      (println (str "released v" version "; bin/bbsub now pins it")))))
