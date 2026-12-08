;; Summary: Keep the bbsub framework in this repo instead of fetching it
;; Usage: [--remove]
;; Complete: --remove
;;
;; Copies the framework this tool runs on into lib/bbsub, LICENSE included.
;; bin/<tool> then uses that copy and downloads nothing: for offline machines,
;; or when every line that runs should be in your repo. `upgrade` keeps a
;; vendored copy up to date. --remove deletes it, and the tool goes back to
;; fetching the release pinned in bin/<tool>.
(require '[bbsub.core :as sub]
         '[babashka.fs :as fs])

(let [target (fs/path (sub/root) "lib" "bbsub")
      self   (fs/path (sub/root) "bin" (sub/tool))]   ; the sh launcher holds the pins
  (if (some #{"--remove"} *command-line-args*)
    (do (when-not (:sha256 (sub/pins (slurp (str self))))
          (sub/die (str "bin/" (sub/tool) " pins no release to fetch; run '" (sub/invocation ["upgrade"]) "' first")))
        (fs/delete-tree target)
        (let [lib (fs/parent target)]
          (when (every? #(= ".DS_Store" (fs/file-name %)) (fs/list-dir lib))
            (fs/delete-tree lib)))
        (println "removed lib/bbsub; the tool fetches its pinned release again"))
    (if (= (fs/real-path (sub/lib-dir)) (some-> (when (fs/exists? target) target) fs/real-path))
      (println "already vendored in lib/bbsub")
      (let [license (some #(when (fs/exists? %) %)
                          [(fs/path (sub/lib-dir) "LICENSE")
                           (fs/path (fs/parent (fs/parent (sub/lib-dir))) "LICENSE")])]
        (fs/delete-tree target)
        (fs/copy-tree (sub/lib-dir) target)
        (when (and license (not (fs/exists? (fs/path target "LICENSE"))))
          (fs/copy license (fs/path target "LICENSE")))
        (println "vendored bbsub into lib/bbsub; commit it with your tool")))))
