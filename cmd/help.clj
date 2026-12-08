;; Summary: Show help for a command or group
;; Usage: [command...]
;; Provide completions
;;
;; `-h` or `--help` after any command does the same.
(require '[bbsub.core :as sub])

(sub/completing sub/complete)
(sub/help *command-line-args*)
