(ns bbsub.core
  "The whole framework. Words on the command line are resolved to a file
  under cmd/, which is run with the remaining args. Help and shell
  completion are read from the comment header of that file.

  Commands can require this namespace for `root`, `tool`, `die` and
  `completing`."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]))

;; ---------------------------------------------------------------- context

(defonce ^:private ctx (atom {}))

(defn init!
  "Set the tool's root dir and name. Called by bin/<tool>; tests call it too."
  [{:keys [root tool]}]
  (reset! ctx {:root (fs/path root) :tool (str tool)}))

(defn root "The tool's checkout dir." [] (:root @ctx))
(defn tool "The tool's name, which is the file name of bin/<tool>." [] (:tool @ctx))
(defn cmd-dir [] (fs/path (root) "cmd"))

(defn invocation
  "\"tool w1 w2\", as the user would type it."
  [words]
  (str/join " " (cons (tool) words)))

(defn die
  "Print msg to stderr and exit with code (default 1)."
  ([msg] (die msg 1))
  ([msg code]
   (binding [*out* *err*] (println (str (tool) ": " msg)))
   (System/exit code)))

;; ---------------------------------------------------------------- the tree

(defn clj? [f] (= "clj" (fs/extension f)))

(defn command-file?
  "Commands are .clj files (run inside bb) or executables (run as-is)."
  [f]
  (and (fs/regular-file? f) (or (clj? f) (fs/executable? f))))

(defn- hidden? [f] (re-find #"^[._]" (fs/file-name f)))

(defn entries
  "Visible commands and groups directly in dir, as sorted [name path] pairs.
  Names starting with _ or . are hidden but can still be run."
  [dir]
  (->> (fs/list-dir dir)
       (remove hidden?)
       (keep (fn [f]
               (cond (fs/directory? f) [(fs/file-name f) f]
                     (command-file? f) [(cond-> (fs/file-name f) (clj? f) fs/strip-ext) f])))
       (sort-by first)))

(defn resolve-words
  "Walk words down cmd/ as far as they go. Returns {:path :words :args}:
  :path is the command file, or the deepest group dir if no command matched.
  :words are the ones consumed and :args the rest."
  [argv]
  (loop [dir (cmd-dir), used [], [w & more :as ws] argv]
    (let [stop {:path dir :words used :args (vec ws)}]
      (if (or (nil? w) (re-find #"^[.-]|[/\\]" w))
        stop
        (let [d (fs/path dir w), c (fs/path dir (str w ".clj"))]
          (cond (fs/directory? d)    (recur d (conj used w) more)
                (command-file? c)    {:path c :words (conj used w) :args (vec more)}
                (command-file? d)    {:path d :words (conj used w) :args (vec more)}
                :else                stop))))))

;; ---------------------------------------------------------------- docs

(def ^:private header-key #"^(Summary|Usage|Complete):\s*(.*)$")

(defn doc
  "Parse a command's leading comment block (';;' or '#', after any shebang).
  Its first paragraph holds the headers:

    Summary: one line, shown in listings
    Usage: <args> [--flags]       (may repeat; tool and command are prefixed)
    Complete: word word...        (static completion candidates)
    Provide completions           (the command answers `--complete <args>`)

  Everything after the first blank comment line is the longer help, shown by
  `help <command>`."
  [f]
  (let [lines  (->> (fs/read-all-lines f)
                    (drop-while #(str/starts-with? % "#!"))
                    (take-while #(re-find #"^\s*(;+|#)" %))
                    (map #(str/replace % #"^\s*(;+|#) ?" "")))
        [head body] (split-with (complement str/blank?) lines)
        kvs    (keep #(when-let [[_ k v] (re-find header-key %)] [k (str/trim v)]) head)
        vals   (fn [k] (keep (fn [[k' v]] (when (= k k') v)) kvs))]
    {:summary  (first (vals "Summary"))
     :usage    (vals "Usage")
     :complete (some-> (first (vals "Complete")) (str/split #"\s+"))
     :dynamic? (boolean (some #(= "Provide completions" (str/trim %)) head))
     :help     (str/trim (str/join "\n" body))}))

(defn group-doc
  "A group is described by the README.md in its dir: the first plain line is
  its summary, and the whole file is its help."
  [dir]
  (let [f (fs/path dir "README.md")]
    (when (fs/exists? f)
      (let [text (slurp (str f))]
        {:summary (->> (str/split-lines text)
                       (remove #(or (str/blank? %) (str/starts-with? % "#")))
                       first)
         :help    (->> (str/split-lines text)
                       (drop-while #(or (str/blank? %) (str/starts-with? % "# ")))
                       (str/join "\n")
                       str/trim)}))))

(defn summary [path]
  (if (fs/directory? path)
    (or (:summary (group-doc path))
        (str "(" (count (entries path)) " commands)"))
    (or (:summary (doc path)) "")))

(defn print-group [dir words]
  (println (str "Usage: " (invocation words) " <command> [args...]"))
  (when-let [{:keys [help]} (when (seq words) (group-doc dir))]
    (println) (println help))
  (println)
  (let [es    (entries dir)
        width (apply max 8 (map (comp count first) es))]
    (doseq [[n path] es]
      (println (str "  " n (when (fs/directory? path) " …")
                    (apply str (repeat (- (+ 3 width) (count n) (if (fs/directory? path) 2 0)) " "))
                    (summary path)))))
  (println)
  (println (str "Run '" (invocation ["help"]) " <command>' for details.")))

(defn print-command [f words]
  (let [{:keys [summary usage help]} (doc f)]
    (doseq [[i u] (map-indexed vector (or (seq usage) [""]))]
      (println (str (if (zero? i) "Usage: " "       ")
                    (invocation words) (when (seq u) (str " " u)))))
    (when summary (println) (println summary))
    (when (seq help) (println) (println help))))

(defn- unknown [dir words [w]]
  (let [names   (map first (entries dir))
        similar (filter #(or (str/starts-with? % (subs w 0 1)) (str/includes? % w)) names)]
    (binding [*out* *err*]
      (println (str (tool) ": no such command '" (str/join " " (conj words w)) "'"))
      (when (seq similar)
        (println (str "Did you mean: " (str/join ", " (map #(invocation (conj words %)) similar)))))
      (println (str "Run '" (invocation words) "' to list commands.")))
    (System/exit 1)))

(defn help
  "Print help for the group or command named by words."
  [words]
  (let [{:keys [path words args]} (resolve-words words)]
    (cond (and (fs/directory? path) (seq args)) (unknown path words args)
          (fs/directory? path)                  (print-group path words)
          :else                                 (print-command path words))))

;; ---------------------------------------------------------------- running

(defn run
  "Run a command file. .clj runs inside this bb process (fast, shares lib/);
  anything else is exec'd with BBSUB_ROOT and BBSUB_TOOL in its env."
  [f args]
  (if (clj? f)
    (binding [*command-line-args* (seq args)]
      (load-file (str f)))
    (apply p/exec {:extra-env {"BBSUB_ROOT" (str (root)) "BBSUB_TOOL" (tool)}}
           (str f) args)))

;; ---------------------------------------------------------------- completion

(defn complete
  "Completion candidates for the word that follows argv. Returns nil when it
  has no opinion, and the shell then falls back to file names."
  [argv]
  (let [{:keys [path args]} (resolve-words argv)]
    (cond
      (fs/directory? path)
      (when (empty? args) (map first (entries path)))

      (clj? path)
      (let [{:keys [complete dynamic?]} (doc path)]
        (if dynamic?
          (let [out (java.io.StringWriter.)]
            (binding [*out* out]
              (try (run path (cons "--complete" args))
                   (catch clojure.lang.ExceptionInfo e
                     (when-not (::completed (ex-data e)) (throw e)))))
            (str out))
          complete))

      :else
      (let [{:keys [complete dynamic?]} (doc path)]
        (if dynamic?
          (:out (apply p/sh {:extra-env {"BBSUB_ROOT" (str (root)) "BBSUB_TOOL" (tool)}}
                       (str path) "--complete" args))
          complete)))))

(defn completing
  "For commands with a 'Provide completions' header line: put this at the
  top. When called as `<command> --complete <args...>`, it prints (f args),
  one candidate per line, and stops the command there."
  [f]
  (when (= "--complete" (first *command-line-args*))
    (run! println (f (vec (rest *command-line-args*))))
    (throw (ex-info "completed" {::completed true}))))


;; ---------------------------------------------------------------- main

(defn- version< [a b]
  (let [nums #(mapv parse-long (re-seq #"\d+" (str %)))]
    (neg? (compare (nums a) (nums b)))))

(defn- ensure-bb-version!
  "Too old a bb on PATH: run again through bin/<tool> on its pinned download."
  [argv]
  (let [have (System/getProperty "babashka.version")
        need (System/getenv "BBSUB_MIN_BB")]
    (when (and need (version< have need))
      (when (System/getenv "BBSUB_PINNED")
        (die (str "babashka " have " is older than " need)))
      (binding [*out* *err*]
        (println (str (tool) ": bb " have " on PATH is older than " need ", using the pinned one")))
      (apply p/exec {:extra-env {"BBSUB_PINNED" "1"}} (System/getenv "BBSUB_SELF") argv))))

(defn main
  [opts argv]
  (init! opts)
  (let [{:keys [path words args]} (resolve-words argv)
        help? (#{"-h" "--help"} (first args))]
    (cond
      (and (fs/directory? path) (or help? (empty? args))) (print-group path words)
      (fs/directory? path)                                (unknown path words args)
      help?                                               (print-command path words)
      :else
      (try (run path args)
           (catch clojure.lang.ExceptionInfo e
             ;; `completing` ends a command early by throwing; that's not an error.
             (when-not (::completed (ex-data e)) (throw e)))))))

(defn -main
  "Entry point; bin/<tool> runs `bb -m bbsub.core` with BBSUB_ROOT and BBSUB_TOOL set."
  [& argv]
  (init! {:root (System/getenv "BBSUB_ROOT") :tool (System/getenv "BBSUB_TOOL")})
  (ensure-bb-version! argv)
  (main {:root (System/getenv "BBSUB_ROOT") :tool (System/getenv "BBSUB_TOOL")} argv))

(defn print-completions
  "Print (complete argv) one per line, for the `completions` command."
  [argv]
  (let [c (complete argv)
        s (if (string? c) (str/trim c) (str/join "\n" c))]
    (when-not (str/blank? s) (println s))))
