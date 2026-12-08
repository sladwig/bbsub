;; Started by bin/<tool>. Puts this lib/ on the classpath, whatever the
;; tool's bb.edn says (it may be a project's bb.edn that knows nothing of
;; bbsub), then hands over to bbsub.core.
(require '[babashka.classpath :as cp] '[babashka.fs :as fs])
(cp/add-classpath (str (-> *file* fs/absolutize fs/parent fs/parent)))
(require 'bbsub.core)
(apply (resolve 'bbsub.core/-main) *command-line-args*)
