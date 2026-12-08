;; Summary: An idempotent setup (bbsub.steps): stop it any time, run it again
;; Usage: [--status] [--reset]
;; Complete: --status --reset
;;
;; Each step checks the real state first, so a second run skips what's done.
;; Try Ctrl-C during the slow step, then run it again. `--status` shows the
;; state without changing anything; `--reset` deletes the example's files.
(require '[babashka.fs :as fs]
         '[bbsub.core :as sub]
         '[bbsub.steps :as steps])

(def dir    (fs/path (fs/temp-dir) "bbsub-example"))
(def config (fs/path dir "config.edn"))
(def big    (fs/path dir "downloaded.txt"))

(when (some #{"--reset"} *command-line-args*)
  (fs/delete-tree dir)
  (println "removed" (str dir))
  (System/exit 0))

(steps/run!
 [{:name  "git is installed"
   :done? #(steps/ok? "git" "--version")
   :run!  (steps/manual "install git first: https://git-scm.com")}
  {:name  (str "create " dir)
   :done? #(fs/directory? dir)
   :run!  #(fs/create-dirs dir)}
  {:name  "write config.edn"
   :done? #(fs/exists? config)
   :run!  #(spit (str config) (pr-str {:user (System/getProperty "user.name")}))}
  {:name  "slow download (Ctrl-C me, then run again)"
   :done? #(fs/exists? big)
   :run!  #(do (Thread/sleep 3000) (spit (str big) "pretend this was big\n"))}
  {:name  "Linux-only tweak"
   :when  #(= "Linux" (System/getProperty "os.name"))
   :done? (constantly false)
   :run!  #(println "  tweaking")}
  {:name  "say hello (no :done?, runs every time)"
   :run!  #(println "  hello from" (sub/this-command))}]
 *command-line-args*)
