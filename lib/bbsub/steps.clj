(ns bbsub.steps
  "Idempotent setup. Each step checks the real state with :done? and fixes it
  with :run!. Running the list again skips whatever is done, so a setup can
  be stopped at any point and resumes where it left off.

    (steps/run! [{:name  \"Install git\"
                  :done? #(steps/ok? \"git\" \"--version\")
                  :run!  (steps/manual \"Install git: https://git-scm.com\")}
                 {:name  \"Seed setup\"
                  :run!  #(sub/call \"seed\" \"setup\")}]
                *command-line-args*)

  Step keys:
    :name   shown in the output
    :done?  fn, truthy when there's nothing to do. Check the real thing
            (a file exists, a command works), not a marker file. Without
            :done? the step always runs; that suits steps that are
            idempotent themselves, like calling another tool's setup.
    :run!   fn that does the work. Throw to fail; `sh` throws for you.
    :when   fn, falsy when the step doesn't apply here (another OS, say).

  `--status` (or `--dry-run`) in args lists each step's state and changes
  nothing. `--check` does the same and exits 1 if any step is pending, for
  a `doctor` command or a CI check. Steps without :done? can't be checked
  and don't count."
  (:refer-clojure :exclude [run!])
  (:require [babashka.process :as p]
            [bbsub.core :as sub]
            [clojure.string :as str]))

(def ^:private tty? (some? (System/console)))
(defn- paint [code s] (if tty? (str "\u001b[" code "m" s "\u001b[0m") s))

(defn sh
  "Run a command with the terminal attached. Throws if it fails."
  [& cmd]
  (apply p/shell cmd))

(defn ok?
  "True when the command runs and exits 0. Its output is discarded."
  [& cmd]
  (try (zero? (:exit (apply p/sh cmd)))
       (catch Exception _ false)))

(defn manual
  "A :run! for things the user has to do by hand: it fails with the
  instructions, and the next run checks :done? again."
  [instructions]
  (fn [] (throw (ex-info instructions {::manual true}))))

(def ^:private indent
  ;; steps of a setup reached through sub/call are indented under the caller's
  (let [calls (System/getenv "BBSUB_CALLS")]
    (apply str (repeat (if (seq calls) (dec (count (str/split calls #"\n"))) 0) "    "))))

(defn- line [i n mark s]
  (println (str indent (paint "2" (format "[%d/%d]" i n)) " " mark " " s)))

(defn run!
  "Run steps in order: skip the ones that are done, run the others, and stop
  at the first failure. On a failure it prints how to resume and exits 1."
  ([steps] (run! steps nil))
  ([steps argv]
   (let [check?  (some #{"--check"} argv)
         status? (or check? (some #{"--status" "--dry-run"} argv))
         n       (count steps)
         pending (atom 0)]
     (doseq [[i {:keys [name done?] :as step}] (map-indexed #(vector (inc %1) %2) steps)]
       (let [applies? (if-let [w (:when step)] (w) true)
             done     (when (and applies? done?) (done?))]
         (cond
           (not applies?) (line i n (paint "2" "–") (paint "2" (str name " (not on this machine)")))
           done           (line i n (paint "32" "✓") name)
           status?        (do (when done? (swap! pending inc))
                              (line i n (paint "33" "·") (str name (paint "2" (if done? "  pending" "  runs every time")))))
           :else
           (do (line i n (paint "36" "→") name)
               (let [error (try ((:run! step))
                                (when (and done? (not (done?)))
                                  "it ran, but its check still fails")
                                (catch Exception e (or (ex-message e) (str e))))]
                 (when error
                   (line i n (paint "31" "✗") (str name ": " error))
                   (println (str "\nFix that and run '" (sub/this-command) "' again;"
                                 " finished steps are skipped."))
                   (System/exit 1))
                 (line i n (paint "32" "✓") name))))))
     (cond
       (and check? (pos? @pending))
       (do (println (str indent (paint "31" (str @pending " of " n " steps not done."))))
           (System/exit 1))
       check?        (println (str indent (paint "32" (str "Nothing to do."))))
       (not status?) (println (str indent (paint "32" (str "All " n " steps done."))))))))
