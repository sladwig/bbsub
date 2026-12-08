;; Summary: Greet someone (flags via babashka.cli)
;; Usage: [name] [--shout] [--times N]
;; Complete: --shout --times
;;
;; Arguments are parsed with babashka.cli, which comes with bb. The
;; "Complete:" header is all it takes for <TAB> to offer the flags.
(require '[babashka.cli :as cli]
         '[clojure.string :as str])

(let [{:keys [args opts]} (cli/parse-args *command-line-args* {:coerce {:shout :boolean :times :long}})
      line (str "Hello, " (or (first args) "world") "!")]
  (dotimes [_ (:times opts 1)]
    (println (cond-> line (:shout opts) str/upper-case))))
