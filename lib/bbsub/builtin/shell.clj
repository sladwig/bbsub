;; Summary: Print shell setup: PATH and tab completion
;; Usage: [zsh|bash|fish|powershell]
;; Complete: zsh bash fish powershell
;;
;; Add to your shell rc file, e.g. for zsh (after compinit):
;;   eval "$(~/path/to/bin/bbsub shell zsh)"
;; or to your PowerShell $PROFILE (Windows PowerShell or pwsh):
;;   & ~\path\to\bin\bbsub.cmd shell powershell | Out-String | Invoke-Expression
;; Without an argument the shell is taken from $SHELL, and on Windows it's
;; PowerShell.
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
complete -c {tool} -f -a '({tool} _completions (commandline -opc)[2..-1])'"

   "powershell" "$env:PATH = '{bin}' + [IO.Path]::PathSeparator + $env:PATH
Register-ArgumentCompleter -Native -CommandName {tool}, {tool}.cmd -ScriptBlock {
  param($word, $ast, $cursor)
  $words = @($ast.CommandElements | Select-Object -Skip 1 | ForEach-Object { $_.ToString() })
  if ($word -and $words.Count) { $words = @($words | Select-Object -First ($words.Count - 1)) }
  @(& {tool} _completions @words 2>$null) | Where-Object { $_ -like \"$word*\" } | ForEach-Object {
    [System.Management.Automation.CompletionResult]::new($_, $_, 'ParameterValue', $_)
  }
}"})

(let [shell (or (first *command-line-args*)
                (some-> (System/getenv "SHELL") fs/file-name)
                (when sub/windows? "powershell"))
      t     (or (templates (get {"pwsh" "powershell"} shell shell))
                (sub/die (str "unknown shell '" shell "', pick one of: " (str/join " " (keys templates)))))]
  (println (-> t
               (str/replace "{bin}" (str (fs/path (sub/root) "bin")))
               (str/replace "{fn}" (str/replace (sub/tool) #"[^A-Za-z0-9_]" "_"))
               (str/replace "{tool}" (sub/tool)))))
