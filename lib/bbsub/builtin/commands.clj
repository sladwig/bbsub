;; Summary: List every command, one per line
;; Usage: [group...] [--summary]
;; Provide completions
;;
;; For scripts and fuzzy finders, e.g.
;;   bbsub commands --summary | fzf
(require '[bbsub.core :as sub]
         '[babashka.fs :as fs]
         '[clojure.string :as str])

(defn groups [dir]
  (for [[n p] (sub/entries dir) :when (fs/directory? p)] n))

(sub/completing #(concat (groups (:path (sub/resolve-words %))) ["--summary"]))

(defn walk [dir words summary?]
  (doseq [[n p] (sub/entries dir) :let [ws (conj words n)]]
    (if (fs/directory? p)
      (walk p ws summary?)
      (println (str (str/join " " ws) (when summary? (str "\t" (sub/summary p))))))))

(let [summary? (some #{"--summary" "-s"} *command-line-args*)
      {:keys [path words]} (sub/resolve-words (remove #(str/starts-with? % "-") *command-line-args*))]
  (if (fs/directory? path)
    (do (walk path words summary?)
        (when (= path (sub/cmd-dir))
          (doseq [[n {:keys [doc]}] (sub/tasks)]
            (println (str n (when summary? (str "\t" (or doc ""))))))
          (doseq [[n f] (sub/builtins) :when (not (str/starts-with? n "_"))]
            (println (str n (when summary? (str "\t" (sub/summary f))))))))
    (sub/die (str "'" (str/join " " words) "' is a command, not a group"))))
