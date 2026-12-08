;; Summary: Print completion candidates for the word after the given ones
;; Usage: [word...]
;;
;; This is what the shell integration (see `shell`) calls on <TAB>. When it
;; prints nothing the shell falls back to completing file names.
(require '[bbsub.core :as sub])

(sub/print-completions *command-line-args*)
