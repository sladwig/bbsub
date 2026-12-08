;; Summary: Print a color swatch (dynamic completion)
;; Usage: <color>
;; Provide completions
;;
;; 'Provide completions' means <TAB> calls this command with --complete and
;; the words typed so far. sub/completing answers that and stops the command.
(require '[bbsub.core :as sub])

(def colors {"red" 31 "green" 32 "yellow" 33 "blue" 34 "magenta" 35 "cyan" 36})

(sub/completing (fn [args] (when (empty? args) (sort (keys colors)))))

(let [c    (first *command-line-args*)
      code (or (colors c) (sub/die (str "unknown color '" c "', try <TAB>")))]
  (println (str "\u001b[" code "m████ " c "\u001b[0m")))
