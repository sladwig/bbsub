;; Summary: Move this tool to another bbsub release (default: the latest)
;; Usage: [version]
;;
;; Downloads the release, checks it against its published sha256, and
;; rewrites bin/<tool> from that release's launcher, pinned to its version
;; and checksum. A vendored lib/bbsub is replaced too. Commit the result.
(require '[bbsub.core :as sub]
         '[babashka.fs :as fs]
         '[babashka.http-client :as http]
         '[babashka.process :as p]
         '[cheshire.core :as json]
         '[clojure.string :as str])

(defn fetch [url dest]
  (if (str/starts-with? url "file://")
    (fs/copy (subs url 7) dest {:replace-existing true})
    (let [r (http/get url {:as :bytes :throw false})]
      (when-not (= 200 (:status r)) (sub/die (str "can't download " url " (HTTP " (:status r) ")")))
      (fs/write-bytes dest (:body r)))))

(defn latest [repo]
  (let [[_ slug] (re-find #"github\.com/([^/]+/[^/]+?)/?$" repo)
        _ (when-not slug (sub/die (str repo " isn't on GitHub; name the version: upgrade <version>")))
        r (http/get (str "https://api.github.com/repos/" slug "/releases/latest") {:throw false})]
    (when-not (= 200 (:status r)) (sub/die (str "can't look up the latest release of " slug)))
    (str/replace (get (json/parse-string (:body r)) "tag_name") #"^v" "")))

(defn add-windows-launcher!
  "Put bin/<tool>.cmd in place from a release's bin/bbsub.cmd (releases
  since 0.3 ship it), with the .gitattributes that keeps it CRLF. True if
  it was missing."
  [release-cmd]
  (let [cmd (fs/path (sub/root) "bin" (str (sub/tool) ".cmd"))
        attrs (fs/path (sub/root) ".gitattributes")
        new? (not (fs/exists? cmd))]
    (when (fs/exists? release-cmd)
      (fs/copy release-cmd cmd {:replace-existing true})
      (when-not (fs/exists? attrs)
        (spit (str attrs) "bin/* text eol=lf\nbin/*.cmd text eol=crlf\n"))
      new?)))

(let [self    (fs/path (sub/root) "bin" (sub/tool))   ; the sh launcher holds the pins
      current (sub/pins (slurp (str self)))
      repo    (or (System/getenv "BBSUB_REPO") (:repo current))
      version (or (first *command-line-args*) (latest repo))
      dist    (or (System/getenv "BBSUB_DIST") (str repo "/releases/download/v" version))
      tmp     (fs/create-temp-dir)
      archive (fs/path tmp "bbsub.tar.gz")]
  (when (and (= version (:version current)) (:sha256 current))
    ;; a tool upgraded by a pre-0.3 framework has no Windows launcher yet:
    ;; take it from the release this tool now runs on
    (when (add-windows-launcher! (fs/path (fs/parent (fs/parent (sub/lib-dir))) "bin" "bbsub.cmd"))
      (println (str "added bin/" (sub/tool) ".cmd for Windows; commit it")))
    (println (str (sub/tool) " is already on bbsub " version))
    (System/exit 0))
  (fetch (str dist "/bbsub-" version ".tar.gz.sha256") (fs/path tmp "sum"))
  (fetch (str dist "/bbsub-" version ".tar.gz") archive)
  (let [want (str/trim (slurp (str (fs/path tmp "sum"))))
        got  (sub/sha256-of archive)]
    (when-not (= want got) (sub/die (str "checksum mismatch for bbsub " version)))
    (fs/create-dirs (fs/path tmp "out"))
    (p/shell "tar" "-xzf" (str archive) "-C" (str (fs/path tmp "out")))
    (spit (str self) (sub/pin (slurp (str (fs/path tmp "out" "bin" "bbsub"))) version got))
    (sub/make-executable! self)
    ;; the Windows launcher reads its pins from bin/<tool>
    (add-windows-launcher! (fs/path tmp "out" "bin" "bbsub.cmd"))
    (when (sub/vendored?)
      (fs/delete-tree (fs/path (sub/root) "lib" "bbsub"))
      (fs/copy-tree (fs/path tmp "out" "lib" "bbsub") (fs/path (sub/root) "lib" "bbsub")))
    (fs/delete-tree tmp)
    (println (str (sub/tool) ": bbsub " (:version current) " → " version
                  (when (sub/vendored?) " (lib/bbsub replaced)")
                  "; commit bin/" (sub/tool)))))
