(ns net.lewisship.dex.deps-reader-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing]]
            [net.lewisship.dex.deps :as deps]
            [net.lewisship.dex.deps-reader :as deps-reader]
            [net.lewisship.dex.layout :as layout]))

;; All tests use a stable copy of deps.edn at test-resources/dex/test-deps.edn
;; so that changes to the project's deps.edn don't break these tests.

(def ^:private test-deps-path "test-resources/dex/test-deps.edn")

(deftest read-deps-produces-valid-db-structure
  (testing "resolving test-deps.edn produces expected structure"
    (let [raw-data (deps-reader/read-deps test-deps-path {})
          db (deps/build-db raw-data)]

      (testing "ROOT entry exists with label and deps"
        (let [root (deps/artifact-info db 'ROOT)]
          (is (some? root) "ROOT entry should exist")
          (is (string? (:version root)))
          (is (map? (:deps root)) "ROOT should have deps")
          (is (contains? (:deps root) 'org.clojure/clojure)
              "ROOT should depend on clojure")
          (is (contains? (:deps root) 'dynamic-alpha/hyper)
              "ROOT should depend on hyper")))

      (testing "resolved artifacts have versions"
        (let [clj-info (deps/artifact-info db 'org.clojure/clojure)]
          (is (some? clj-info) "clojure should be in db")
          (is (string? (:version clj-info))
              "clojure should have a version string")))

      (testing "transitive dependencies are present"
        ;; clojure depends on spec.alpha
        (let [clj-deps (deps/dependencies db 'org.clojure/clojure)]
          (is (some #(= 'org.clojure/spec.alpha (:to %)) clj-deps)
              "clojure should have spec.alpha as a dependency")))

      (testing "dependants reverse index works"
        (let [clj-dependants (deps/dependants db 'org.clojure/clojure)]
          (is (some #(= 'ROOT (:from %)) clj-dependants)
              "clojure should have ROOT as a dependant"))))))

(deftest read-deps-with-aliases
  (testing "resolving with :dev alias includes extra deps"
    (let [raw-data (deps-reader/read-deps test-deps-path {:aliases ["dev"]})
          db       (deps/build-db raw-data)]

      (testing ":dev alias deps are present as artifacts"
        (is (some? (deps/artifact-info db 'io.github.hlship/trace))
            "trace should be present when :dev alias is active"))

      (testing ":dev alias deps appear as ROOT dependencies"
        (let [root-deps (deps/dependencies db 'ROOT)]
          (is (some #(= 'io.github.hlship/trace (:to %)) root-deps)
              "trace should be a direct dependency of ROOT when :dev is active"))))))

(deftest read-deps-without-aliases
  (testing "resolving without :dev alias excludes dev-only deps"
    (let [raw-data (deps-reader/read-deps test-deps-path {})
          db (deps/build-db raw-data)]

      (testing ":dev-only deps are absent as artifacts"
        (is (nil? (deps/artifact-info db 'io.github.hlship/trace))
            "trace should not be present without :dev alias"))

      (testing ":dev-only deps are absent from ROOT dependencies"
        (let [root-deps (deps/dependencies db 'ROOT)]
          (is (not (some #(= 'io.github.hlship/trace (:to %)) root-deps))
              "trace should not be a dependency of ROOT without :dev alias"))))))

(deftest version-extraction
  (testing "Maven artifacts have proper version strings"
    (let [raw-data (deps-reader/read-deps test-deps-path {})
          db (deps/build-db raw-data)
          clj-info (deps/artifact-info db 'org.clojure/clojure)]
      (is (re-matches #"\d+\.\d+\.\d+.*" (:version clj-info))
          "clojure version should look like semver")))

  (testing "git deps have a version (tag or short sha)"
    (let [raw-data (deps-reader/read-deps test-deps-path {})
          db (deps/build-db raw-data)
          hyper-info (deps/artifact-info db 'dynamic-alpha/hyper)]
      (is (some? hyper-info) "hyper should be in db")
      (is (string? (:version hyper-info))
          "hyper should have a version string")
      (is (pos? (count (:version hyper-info)))
          "hyper version should not be empty"))))

(deftest read-bb-deps
  (testing "bb.edn is read like deps.edn; :tasks are ignored and aliases never apply"
    (let [raw-data (deps-reader/read-bb-deps "test-resources/dex/test-bb.edn" {:aliases ["dev"]})
          db       (deps/build-db raw-data)
          root     (deps/artifact-info db 'ROOT)]
      ;; tools.deps also adds org.clojure/clojure from its root deps.edn
      (is (every? (set (keys (:deps root)))
                  ['babashka/fs 'org.clj-commons/pretty]))
      (is (= "0.5.34" (:version (deps/artifact-info db 'babashka/fs))))
      (is (some? (deps/artifact-info db 'org.clj-commons/pretty))))))

(deftest read-deps-includes-sizes
  (let [raw-data (deps-reader/read-deps "deps.edn" {})
        db       (deps/build-db raw-data)]
    (testing "ROOT size totals the project's own classpath directories"
      (is (pos? (:size (deps/artifact-info db 'ROOT)))))
    (testing "library sizes come from the resolved JARs"
      (is (pos? (:size (deps/artifact-info db 'org.clojure/clojure)))))
    (testing "footprints include dependencies"
      (is (> (deps/footprint db 'ROOT)
             (:size (deps/artifact-info db 'ROOT))))
      (is (>= (deps/footprint db 'org.clojure/clojure)
              (:size (deps/artifact-info db 'org.clojure/clojure)))))))

(defn- with-local-root-project
  "Creates a project whose deps.edn depends on a sibling project via :local/root, calls
  (f project-deps-edn lib-dir), and deletes everything afterward."
  [f]
  (let [root        (fs/create-temp-dir {:prefix "dex-local-root-"})
        project-dir (fs/file root "project")
        lib-dir     (fs/file root "components" "widgets")]
    (try
      (fs/create-dirs project-dir)
      (fs/create-dirs lib-dir)
      (spit (str (fs/file lib-dir "deps.edn")) "{}")
      (spit (str (fs/file project-dir "deps.edn"))
            (pr-str {:deps {'demo/widgets {:local/root "../components/widgets"}}}))
      (f (fs/file project-dir "deps.edn") lib-dir)
      (finally
        (fs/delete-tree root)))))

(deftest local-root-versions-are-paths-relative-to-the-project
  (with-local-root-project
    (fn [deps-edn _lib-dir]
      (let [data (deps-reader/read-deps deps-edn nil)]
        (testing "the resolved artifact's version is the relative path"
          (is (= "../components/widgets" (:version (get data 'demo/widgets)))))
        (testing "the requested version, on the dependant's edge, is the same string"
          (is (= "../components/widgets"
                 (get-in data ['ROOT :deps 'demo/widgets :version]))))
        (testing "so the connection is an exact match"
          (is (= :exact (layout/version-match
                         (get-in data ['ROOT :deps 'demo/widgets :version])
                         (:version (get data 'demo/widgets))))))))))

(deftest local-root-uses-absolute-path-when-shorter
  (testing "a local root with a short absolute path, far from a deeply nested project"
    (let [root        (fs/create-temp-dir {:prefix "dex-local-root-"})
          project-dir (fs/file root "a" "b" "c" "d" "e" "f" "g" "h" "project")
          ;; Directly under /tmp, so its absolute path is short; climbing out of the
          ;; project directory to reach it takes many more characters.
          lib-dir     (fs/create-temp-dir {:path "/tmp" :prefix "dex-lib-"})]
      (try
        (fs/create-dirs project-dir)
        (spit (str (fs/file lib-dir "deps.edn")) "{}")
        (spit (str (fs/file project-dir "deps.edn"))
              (pr-str {:deps {'demo/far {:local/root (str lib-dir)}}}))
        (let [version (:version (get (deps-reader/read-deps (fs/file project-dir "deps.edn") nil)
                                     'demo/far))]
          (is (fs/absolute? version) "the absolute path is shorter, so it is used")
          (is (= (str (fs/canonicalize lib-dir)) version)))
        (finally
          (fs/delete-tree root)
          (fs/delete-tree lib-dir))))))
