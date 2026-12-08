;; Summary: Print shell setup: PATH and tab completion
;; Usage: [zsh|bash|fish]
;; Complete: zsh bash fish
;;
;; Add to your shell rc file, e.g. for zsh (after compinit):
;;   eval "$(~/path/to/bin/bbsub shell zsh)"
;; Without an argument the shell is taken from $SHELL.
(require '[bbsub.core :as sub]
         '[babashka.fs :as fs]
         '[clojure.string :as str])

(def templates
  {"zsh" "export PATH=\"{bin}:$PATH\"
_{fn}() {
  local -a c
  c=(\"${(@f)$({tool} _completions ${words[2,CURRENT-1]} 2>/dev/null)}\")
  if (( ${#c} )) && [[ -n $c[1] ]]; then compadd -a c; else _files; fi
}
compdef _{fn} {tool}"

   "bash" "export PATH=\"{bin}:$PATH\"
_{fn}() {
  local IFS=$'\\n' cur=\"${COMP_WORDS[COMP_CWORD]}\"
  local c=($({tool} _completions \"${COMP_WORDS[@]:1:COMP_CWORD-1}\" 2>/dev/null))
  if [ ${#c[@]} -gt 0 ]; then COMPREPLY=($(compgen -W \"${c[*]}\" -- \"$cur\"))
  else COMPREPLY=($(compgen -f -- \"$cur\")); fi
}
complete -F _{fn} {tool}"

   "fish" "fish_add_path --prepend {bin}
complete -c {tool} -f -a '({tool} _completions (commandline -opc)[2..-1])'"})

(let [shell (or (first *command-line-args*)
                (some-> (System/getenv "SHELL") fs/file-name))
      t     (or (templates shell)
                (sub/die (str "unknown shell '" shell "', pick one of: " (str/join " " (keys templates)))))]
  (println (-> t
               (str/replace "{bin}" (str (fs/path (sub/root) "bin")))
               (str/replace "{fn}" (str/replace (sub/tool) #"[^A-Za-z0-9_]" "_"))
               (str/replace "{tool}" (sub/tool)))))
