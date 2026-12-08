(ns bbsub.core
  "The whole framework. Words on the command line are resolved to a file
  under script/ (or the dir named by :bbsub/commands in bb.edn), which is
  run with the remaining args. Help and shell
  completion are read from the comment header of that file.

  A command can also be a mount, script/<name>.edn, which hands everything
  after <name> to another bbsub tool, cloning it into the workspace first.

  The public tasks of the tool's bb.edn are commands too, so a project's
  existing `bb <task>` is also `<tool> <task>`. Under both are the built-in
  commands in lib/bbsub/builtin (help, new, shell, ...). On a name clash
  script/ wins over tasks, and tasks win over built-ins.

  Commands can require this namespace for `root`, `tool`, `workspace`,
  `call`, `die` and `completing`."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]))

;; ---------------------------------------------------------------- context

(defonce ^:private ctx (atom {}))

(defn init!
  "Set the tool's root dir and name. Called by bin/<tool>; tests call it too."
  [{:keys [root tool]}]
  (reset! ctx {:root (fs/path root) :tool (str tool)}))

(defn root "The tool's checkout dir." [] (:root @ctx))
(defn tool "The tool's name, which is the file name of bin/<tool>." [] (:tool @ctx))
(declare config)

(defn cmd-dir
  "The commands dir: script/, as in GitHub's \"Scripts to Rule Them All\",
  unless bb.edn says otherwise with :bbsub/commands \"some/dir\"."
  []
  (fs/path (root) (or (:bbsub/commands (config)) "script")))

(defn cmd-dir-name [] (str (fs/relativize (root) (cmd-dir)) "/"))

(defn lib-dir
  "Where the running framework lives: the tool's lib/bbsub if vendored,
  else the cached release (or a bbsub checkout)."
  []
  (-> (io/resource "bbsub/core.clj") io/file fs/parent fs/absolutize))

(defn builtin-dir [] (fs/path (lib-dir) "builtin"))

(defonce ^:private config-cache (atom nil))

(defn config
  "This tool's bb.edn, where bbsub reads :bbsub/commands and
  :bbsub/workspace. Read again only when the file changes."
  []
  (let [f (fs/path (root) "bb.edn")]
    (when (fs/exists? f)
      (let [k [(str f) (fs/last-modified-time f)]]
        (if (= k (first @config-cache))
          (second @config-cache)
          (let [v (binding [*read-eval* false] (read-string (slurp (str f))))]
            (reset! config-cache [k v])
            v))))))

(defn- under-root [path]
  (let [p (fs/expand-home path)]
    (fs/normalize (if (fs/absolute? p) p (fs/path (root) p)))))

(defn workspace
  "The folder this tool and its sibling tools are cloned into. From
  $BBSUB_WORKSPACE, else :bbsub/workspace in bb.edn (relative to the
  tool), else the folder that holds this tool's checkout."
  []
  (if-let [ws (or (System/getenv "BBSUB_WORKSPACE") (:bbsub/workspace (config)))]
    (under-root ws)
    (fs/parent (root))))

(defn invocation
  "\"tool w1 w2\", as the user would type it."
  [words]
  (str/join " " (cons (tool) words)))

(defn this-command
  "The running command as typed, e.g. \"app setup\"."
  []
  (invocation (:words @ctx)))

(defn info
  "Print \"tool: msg\" to stderr."
  [msg]
  (binding [*out* *err*] (println (str (tool) ": " msg))))

(defn die
  "Print msg to stderr and exit with code (default 1)."
  ([msg] (die msg 1))
  ([msg code]
   (info msg)
   (System/exit code)))

;; ---------------------------------------------------------------- the tree

(def windows? (fs/windows?))

(defn clj? [f] (= "clj" (fs/extension f)))
(defn mount? [f] (= "edn" (fs/extension f)))

(def ^:private win-exts
  "What Windows can run, as it has no executable bit."
  ["cmd" "bat" "ps1" "exe"])

(defn- ext [f] (some-> (fs/extension f) str/lower-case))

(defn- shebang? [f]
  (with-open [r (io/reader (str f))]
    (let [buf (char-array 2)]
      (and (= 2 (.read r buf)) (= "#!" (String. buf))))))

(defn command-file?
  "Commands are .clj files (run inside bb), .edn mounts of other tools, and
  executables. On Windows, which has no executable bit, those are .cmd,
  .bat, .ps1 and .exe files, and extensionless scripts with a #! line (run
  with bash, e.g. from Git for Windows)."
  [f]
  (and (fs/regular-file? f)
       (or (clj? f) (mount? f)
           (if windows?
             (or (some #{(ext f)} win-exts) (and (nil? (ext f)) (shebang? f)))
             (fs/executable? f)))))

(defn command-name
  "A command file's name: without .clj/.edn, and on Windows without its
  .cmd/.bat/.ps1/.exe."
  [f]
  (cond-> (fs/file-name f)
    (or (clj? f) (mount? f) (and windows? (some #{(ext f)} win-exts))) fs/strip-ext))

(defn launch-argv
  "The argv that starts f, a command file or a tool's launcher. On Windows
  that depends on the file type."
  [f]
  (let [s (str f)]
    (cond (not windows?)               [s]
          (#{"cmd" "bat"} (ext f))     ["cmd" "/c" s]
          (= "ps1" (ext f))            ["powershell" "-NoProfile" "-ExecutionPolicy" "Bypass" "-File" s]
          (and (nil? (ext f)) (fs/regular-file? f) (shebang? f))
          [(str (or (fs/which "bash")
                    (throw (ex-info (str s " is a #! script; on Windows that needs bash (Git for Windows)")
                                    {::fail true}))))
           s]
          :else                        [s])))

(defn exec!
  "Hand over to argv: replace this process on macOS and Linux. Windows has
  no exec, so there it runs argv and exits with its code."
  [opts argv]
  (if windows?
    (System/exit (:exit (apply p/shell (merge {:continue true} opts) argv)))
    (apply p/exec opts argv)))

(defn make-executable! [f]
  (when-not windows? (fs/set-posix-file-permissions f "rwxr-xr-x")))

(defn tool-bin
  "A tool's launcher in its checkout dir: bin/<tool>, or bin\\<tool>.cmd on Windows."
  [dir tool]
  (fs/path dir "bin" (cond-> tool windows? (str ".cmd"))))

(defn group?
  "A group dir. The top, the commands dir itself, counts even when the tool
  has none."
  [path]
  (or (fs/directory? path) (= path (cmd-dir))))

(defn- hidden? [f] (re-find #"^[._]" (fs/file-name f)))

(defn entries
  "Visible commands and groups directly in dir, as sorted [name path] pairs.
  Names starting with _ or . are hidden but can still be run."
  [dir]
  (->> (when (fs/directory? dir) (fs/list-dir dir))
       (remove hidden?)
       (keep (fn [f]
               (cond (fs/directory? f) [(fs/file-name f) f]
                     (command-file? f) [(command-name f) f])))
       (sort-by first)))

(defn resolve-cmd
  "Walk words down the commands dir as far as they go. Returns {:path :words :args}:
  :path is the command file, or the deepest group dir if no command matched.
  :words are the ones consumed and :args the rest."
  [argv]
  (loop [dir (cmd-dir), used [], [w & more :as ws] argv]
    (let [stop {:path dir :words used :args (vec ws)}]
      (if (or (nil? w) (re-find #"^[.-]|[/\\]" w))
        stop
        (let [d (fs/path dir w)
              hit (some #(when (command-file? %) %)
                        (concat [(fs/path dir (str w ".clj")) (fs/path dir (str w ".edn"))]
                                (when windows? (map #(fs/path dir (str w "." %)) win-exts))
                                [d]))]
          (cond (fs/directory? d) (recur d (conj used w) more)
                hit               {:path hit :words (conj used w) :args (vec more)}
                :else             stop))))))

;; ---------------------------------------------------------------- mounts

(defn mount-info
  "Read a mount, script/<name>.edn:

    {:repo \"git@github.com:acme/app.git\"  ; or \"acme/app\", cloned with gh
     :tool \"app\"   ; optional: bin/<tool> in the checkout, default <name>
     :dir  \"app\"}  ; optional: checkout dir, relative to the workspace, default :tool"
  [f]
  (let [m    (edn/read-string (slurp (str f)))
        tool (:tool m (fs/strip-ext (fs/file-name f)))
        dir  (let [d (fs/expand-home (:dir m tool))]
               (fs/normalize (if (fs/absolute? d) d (fs/path (workspace) d))))]
    (assoc m :tool tool :dir dir :bin (tool-bin dir tool))))

(defn- clone! [repo dir]
  (fs/create-dirs (fs/parent dir))
  (if (re-matches #"[\w.-]+/[\w.-]+" repo)
    (p/shell "gh" "repo" "clone" repo (str dir))
    (p/shell "git" "clone" repo (str dir))))

(defn ensure-cloned!
  "The mounted tool's bin/<tool>, cloning its repo into the workspace first
  if it isn't there."
  [{:keys [repo dir bin tool]}]
  (when-not (fs/exists? bin)
    (when (fs/exists? dir)
      (die (str dir " exists but has no bin/" tool)))
    (when-not repo
      (die (str tool " isn't at " dir " and its mount has no :repo to clone")))
    (info (str "cloning " tool " into " dir))
    (clone! repo dir))
  bin)


;; ---------------------------------------------------------------- bb tasks

(defn tasks
  "Public tasks in this tool's bb.edn, as a sorted map of name to task map.
  Like `bb tasks`, it leaves out names starting with - and :private ones.
  Tasks shadowed by a script/ file or group aren't included."
  []
  (into (sorted-map)
        (for [[k v] (:tasks (config))
              :when (symbol? k)
              :let  [n (str k), m (if (map? v) v {:task v})]
              :when (not (or (str/starts-with? n "-") (:private m)))
              :when (seq (:args (resolve-cmd [n])))     ; not shadowed by script/
              ]
          [n m])))

(defn- task-of
  "The task a resolve-words result points at: words left over at the top
  of the commands dir whose first one names a task."
  [{:keys [path words args]}]
  (when (and (empty? words) (seq args) (= path (cmd-dir)))
    (when (contains? (tasks) (first args)) (first args))))

(defn builtins
  "Built-in commands (lib/bbsub/builtin) not shadowed by script/ or a task, as
  a sorted map of name to file. Hidden ones (_name) are included."
  []
  (let [ts (tasks)]
    (into (sorted-map)
          (for [f (fs/list-dir (builtin-dir))
                :when (clj? f)
                :let  [n (fs/strip-ext (fs/file-name f))]
                :when (and (seq (:args (resolve-cmd [n]))) (not (contains? ts n)))]
            [n f]))))

(defn resolve-words
  "Like resolve-cmd, and when nothing in script/ matches the first word, a
  built-in of that name (unless a task has it). Tasks are found by task-of."
  [argv]
  (let [{:keys [path words args] :as r} (resolve-cmd argv)]
    (if-let [f (and (empty? words) (seq args) (= path (cmd-dir)) (get (builtins) (first args)))]
      {:path f :words [(first args)] :args (vec (rest args)) :builtin? true}
      r)))

(defn- bb-bin [] (or (System/getenv "BBSUB_BB_BIN") "bb"))

(defn run-task
  "Run a bb task the way `bb <task> args...` would in the tool's root, and
  exit with its exit code."
  [name args]
  (let [cfg (fs/path (root) "bb.edn")
        {:keys [exit]} (apply p/shell {:dir (str (root)) :continue true}
                              (bb-bin) "--config" (str cfg) "run" name args)]
    (System/exit exit)))

(defn print-task [name]
  (let [{:keys [doc depends]} (get (tasks) name)]
    (println (str "Usage: " (invocation [name]) " [args...]"))
    (println)
    (println (or doc "(a bb task without :doc)"))
    (println)
    (println (str "Runs `bb " name "` in " (root)
                  (when (seq depends) (str ", after: " (str/join ", " depends))) "."))))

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
  (cond (fs/directory? path) (or (:summary (group-doc path))
                                 (str "(" (count (entries path)) " commands)"))
        (mount? path)        (or (:summary (doc path))
                                 (str "the " (:tool (mount-info path)) " tool"))
        :else                (or (:summary (doc path)) "")))

(defn- nested? [path] (or (fs/directory? path) (mount? path)))

(defn print-group [dir words]
  (println (str "Usage: " (invocation words) " <command> [args...]"))
  (when-let [{:keys [help]} (when (seq words) (group-doc dir))]
    (println) (println help))
  (println)
  (let [es    (entries dir)
        width (apply max 8 (map (comp count first) es))]
    (when (empty? es)
      (println (str "  (no commands yet; '" (invocation ["new" "<name>"]) "' adds one)")))
    (doseq [[n path] es]
      (println (str "  " n (when (nested? path) " …")
                    (apply str (repeat (- (+ 3 width) (count n) (if (nested? path) 2 0)) " "))
                    (summary path)))))
  (when-let [ts (and (= dir (cmd-dir)) (seq (tasks)))]
    (let [width (apply max 8 (map (comp count key) ts))]
      (println)
      (println "Tasks (bb.edn):")
      (doseq [[n {:keys [doc]}] ts]
        (println (str "  " n (apply str (repeat (- (+ 3 width) (count n)) " ")) (or doc ""))))))
  (when (= dir (cmd-dir))
    (println)
    (println (str "Built-in: " (str/join "  " (remove #(str/starts-with? % "_") (keys (builtins)))))))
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
  (let [names   (concat (map first (entries dir))
                        (when (= dir (cmd-dir)) (concat (keys (tasks)) (keys (builtins)))))
        similar (filter #(or (str/starts-with? % (subs w 0 1)) (str/includes? % w)) names)]
    (binding [*out* *err*]
      (println (str (tool) ": no such command '" (str/join " " (conj words w)) "'"))
      (when (seq similar)
        (println (str "Did you mean: " (str/join ", " (map #(invocation (conj words %)) similar)))))
      (println (str "Run '" (invocation words) "' to list commands.")))
    (System/exit 1)))

(defn- mount-help [f words args]
  (let [{:keys [bin dir]} (mount-info f)]
    (if (fs/exists? bin)
      (apply p/shell {:continue true} (concat (launch-argv bin) ["help"] args))
      (do (println (str (invocation words) ": " (summary f)))
          (println (str "\nNot cloned yet. '" (invocation (conj words "...")) "' clones it into " dir "."))))))

(defn help
  "Print help for the group or command named by words."
  [words]
  (let [{:keys [path words args] :as r} (resolve-words words)]
    (cond (task-of r)                           (print-task (task-of r))
          (and (group? path) (seq args)) (unknown path words args)
          (group? path)                  (print-group path words)
          (mount? path)                         (mount-help path words args)
          :else                                 (print-command path words))))

;; ---------------------------------------------------------------- running

(defn run
  "Run a command file. .clj runs inside this bb process (fast, shares lib/);
  anything else is exec'd with BBSUB_ROOT and BBSUB_TOOL in its env."
  [f args]
  (if (clj? f)
    ;; each command gets a clean namespace, e.g. cmd.db.backup, so names
    ;; like `dir` or `doc` (referred into `user`) are free to use
    (let [[base prefix] (if (str/starts-with? (str f) (str (builtin-dir)))
                          [(builtin-dir) "bbsub.builtin."]
                          [(cmd-dir) "cmd."])
          ns-sym (symbol (str prefix (-> (str (fs/relativize base f))
                                         (str/replace #"\.clj$" "")
                                         (str/replace #"[/\\]" "."))))]
      (binding [*command-line-args* (seq args)
                *ns*                (create-ns ns-sym)]
        (refer 'clojure.core)
        (load-file (str f))))
    (exec! {:extra-env {"BBSUB_ROOT" (str (root)) "BBSUB_TOOL" (tool)}}
           (concat (launch-argv f) args))))

;; ---------------------------------------------------------------- completion

(defn complete
  "Completion candidates for the word that follows argv. Returns nil when it
  has no opinion, and the shell then falls back to file names."
  [argv]
  (let [{:keys [path args] :as r} (resolve-words argv)]
    (cond
      (task-of r) nil

      (group? path)
      (when (empty? args)
        (concat (map first (entries path))
                (when (= path (cmd-dir))
                  (concat (keys (tasks)) (remove #(str/starts-with? % "_") (keys (builtins)))))))

      (mount? path)
      (let [{:keys [bin]} (mount-info path)]
        (when (fs/exists? bin) (:out (apply p/sh (concat (launch-argv bin) ["_completions"] args)))))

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
                       (concat (launch-argv path) ["--complete"] args)))
          complete)))))

(defn completing
  "For commands with a 'Provide completions' header line: put this at the
  top. When called as `<command> --complete <args...>`, it prints (f args),
  one candidate per line, and stops the command there."
  [f]
  (when (= "--complete" (first *command-line-args*))
    (run! println (f (vec (rest *command-line-args*))))
    (throw (ex-info "completed" {::completed true}))))


;; ---------------------------------------------------------------- releases

(defn pin
  "Launcher text with BBSUB_VERSION and BBSUB_SHA256 set."
  [launcher version sha256]
  (-> launcher
      (str/replace #"(?m)^BBSUB_VERSION=.*$" (str "BBSUB_VERSION=" version))
      (str/replace #"(?m)^BBSUB_SHA256=.*$" (str "BBSUB_SHA256=" sha256))))

(defn pins
  "{:version :sha256 :repo} as pinned in a launcher's text."
  [launcher]
  (let [v #(second (re-find (re-pattern (str "(?m)^" % "=(.*)$")) launcher))]
    {:version (v "BBSUB_VERSION") :sha256 (not-empty (v "BBSUB_SHA256")) :repo (v "BBSUB_REPO")}))

(defn sha256-of [f]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")]
    (.update md (fs/read-all-bytes f))
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn vendored?
  "True when this tool keeps the framework in its own lib/bbsub."
  []
  (fs/exists? (fs/path (root) "lib" "bbsub" "boot.clj")))

;; ---------------------------------------------------------------- other tools

(defn find-tool
  "bin/<name> of a tool: this one, a mount script/<name>.edn (cloned on
  demand), a checkout <workspace>/<name>, or <name> on PATH."
  [name]
  (let [mount (fs/path (cmd-dir) (str name ".edn"))
        sib   (tool-bin (fs/path (workspace) name) name)]
    (cond (= name (tool))      (tool-bin (root) name)
          (fs/exists? mount)   (ensure-cloned! (mount-info mount))
          (fs/exists? sib)     sib
          (fs/which name)      (fs/which name)
          :else (die (str "can't find the " name " tool: no " (cmd-dir-name) name ".edn, no " sib ", not on PATH")))))

(defn call
  "Run a command of another tool (or of this one, by its own name) as a
  child process with the terminal attached, e.g. (call \"seed\" \"setup\").
  Throws if it fails, or if it would loop (app setup → seed setup → app
  setup). Uncaught, that ends the command with the message; inside a
  bbsub.steps step it fails the step."
  [tool-name & argv]
  (let [stack (vec (some-> (System/getenv "BBSUB_CALLS") not-empty (str/split #"\n")))
        stack (cond-> stack (not= (peek stack) (this-command)) (conj (this-command)))
        id    (str/join " " (cons tool-name argv))]
    (when (some #{id} stack)
      (throw (ex-info (str "call loop: " (str/join " → " (conj stack id))) {::fail true})))
    (let [{:keys [exit]} (apply p/shell {:continue true
                                         :extra-env {"BBSUB_CALLS" (str/join "\n" (conj stack id))}}
                                (concat (launch-argv (find-tool tool-name)) argv))]
      (when-not (zero? exit)
        (throw (ex-info (str "'" id "' failed (exit " exit ")") {::fail true}))))))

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
      (exec! {:extra-env {"BBSUB_PINNED" "1"}} (concat (launch-argv (System/getenv "BBSUB_SELF")) argv)))))

(defn main
  [opts argv]
  (init! opts)
  (let [{:keys [path words args] :as r} (resolve-words argv)
        help? (#{"-h" "--help"} (first args))
        task  (task-of r)]
    (swap! ctx assoc :words (if task [task] words))
    (cond
      (and task (#{"-h" "--help"} (second args)))         (print-task task)
      task                                                (run-task task (rest args))
      (and (group? path) (or help? (empty? args))) (print-group path words)
      (group? path)                                (unknown path words args)
      (mount? path)                                       (exec! {} (concat (launch-argv (ensure-cloned! (mount-info path))) args))
      help?                                               (print-command path words)
      :else
      (try (run path args)
           (catch clojure.lang.ExceptionInfo e
             (cond (::completed (ex-data e)) nil   ; `completing` stops a command early
                   (::fail (ex-data e))      (die (ex-message e))
                   :else                     (throw e)))))))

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
