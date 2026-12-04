(ns net.lewisship.dex.npm-reader-test
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.test :refer [deftest is testing]]
            [net.lewisship.dex.deps :as deps]
            [net.lewisship.dex.layout :as layout]
            [net.lewisship.dex.npm-reader :as reader]))

;; test-resources/dex/npm/package-lock.json describes my-app, which has (in the default groups):
;; - two versions of lodash (4.17.21 hoisted, 3.10.1 nested under express)
;; - two versions of semver (7.5.4 hoisted, 6.3.1 nested under @babel/core)
;; - two copies of negotiator 0.6.3 (hoisted, and nested under old-lib), which are the same artifact
;; - a scoped package, a dependency cycle, a link, an optional dependency that isn't installed,
;;   and an optional peer dependency that isn't installed
;; - a devDependency (jest) and a peerDependency (peer-only) of the project, off by default

;; Symbols containing @ can't be written as literals: @ terminates a token for the Clojure reader.
(def ^:private lodash4 (symbol "lodash@4.17.21"))
(def ^:private lodash3 (symbol "lodash@3.10.1"))
(def ^:private semver7 (symbol "semver@7.5.4"))
(def ^:private semver6 (symbol "semver@6.3.1"))
(def ^:private babel-core (symbol "@babel/core"))
(def ^:private babel-types (symbol "@babel/types"))

(def ^:private package-json "test-resources/dex/npm/package.json")
(def ^:private lockfile (json/parse-string (slurp "test-resources/dex/npm/package-lock.json")))

(defn- convert
  ([] (convert {}))
  ([opts] (reader/convert lockfile opts)))

(deftest single-version-packages-are-keyed-by-name
  (let [data (convert)]
    (is (= "4.18.2" (get-in data ['express :version])))
    (is (= "1.3.8" (get-in data ['accepts :version])))
    (testing "scoped packages"
      (is (= "7.22.0" (get-in data [babel-core :version])))
      (is (contains? data babel-types)))))

(deftest multiple-versions-get-a-key-per-version
  (let [data (convert)]
    (is (not (contains? data 'lodash)))
    (is (not (contains? data 'semver)))
    (is (= "4.17.21" (get-in data [lodash4 :version])))
    (is (= "3.10.1" (get-in data [lodash3 :version])))
    (is (= "7.5.4" (get-in data [semver7 :version])))
    (is (= "6.3.1" (get-in data [semver6 :version])))

    (testing "dependants resolve to the copy Node would load"
      (is (= {:version "^3.10.0"} (get-in data ['express :deps lodash3])))
      (is (= {:version "^4.17.0"} (get-in data ['ROOT :deps lodash4])))
      (is (= {:version "^4.0.0"} (get-in data ['plug :deps lodash4])))
      (is (= {:version "^6.3.0"} (get-in data [babel-core :deps semver6])))
      (is (= {:version "^7.0.0"} (get-in data ['old-lib :deps semver7]))))))

(deftest copies-of-the-same-version-are-one-artifact
  (let [data (convert)]
    (is (contains? data 'negotiator))
    (is (= {:version "0.6.3"} (select-keys (get data 'negotiator) [:version])))
    (is (= {:version "^0.6.0"} (get-in data ['old-lib :deps 'negotiator])))
    (is (= {:version "0.6.3"} (get-in data ['accepts :deps 'negotiator])))))

(deftest root
  (let [root (get (convert) 'ROOT)]
    (is (= "my-app" (:label root)))
    (is (= "1.0.0" (:version root)))
    (testing "edges keep the requested range"
      (is (= {babel-core    {:version "^7.22.0"}
              'cyc-a          {:version "^1.0.0"}
              'express        {:version "^4.18.0"}
              'local-pkg      {:version "file:../local-pkg"}
              lodash4 {:version "^4.17.0"}
              'old-lib        {:version "~1.0.0"}
              'plug           {:version "^1.0.0"}}
             (:deps root)))))
  (testing "project name is used when the lockfile has none"
    (is (= "fallback"
           (-> (reader/convert (update lockfile "packages" update "" dissoc "name")
                               {:project-name "fallback"})
               (get-in ['ROOT :label]))))))

(deftest optional-dependencies-that-are-not-installed-are-dropped
  (let [data (convert)]
    (is (not (contains? (:deps (get data 'ROOT)) 'fsevents)))
    (is (not (contains? data 'fsevents)))
    (testing "optional peer dependencies too"
      (is (= #{lodash4} (set (keys (get-in data ['plug :deps]))))))))

(deftest dependency-groups
  (testing "dev and peer dependencies of the project are off by default"
    (let [data (convert)]
      (is (not (contains? data 'jest)))
      (is (not (contains? data 'peer-only)))))
  (testing "devDependencies"
    (let [data (convert {:groups (into reader/default-groups ["devDependencies"])})]
      (is (= {:version "^29.0.0"} (get-in data ['ROOT :deps 'jest])))
      (is (= "29.0.0" (get-in data ['jest :version])))
      (is (not (contains? data 'peer-only)))))
  (testing "peerDependencies"
    (let [data (convert {:groups (into reader/default-groups ["peerDependencies"])})]
      (is (= {:version "^1.0.0"} (get-in data ['ROOT :deps 'peer-only])))
      (is (not (contains? data 'jest)))))
  (testing "only reachable packages are included"
    (is (= #{'ROOT babel-core babel-types semver6 semver7 'accepts 'negotiator
             'cyc-a 'cyc-b 'express lodash3 lodash4 'local-pkg 'old-lib 'plug}
           (set (keys (convert)))))))

(deftest cycles
  (let [data (convert)]
    (is (= {:version "^1.0.0"} (get-in data ['cyc-a :deps 'cyc-b])))
    (is (= {:version "^1.0.0"} (get-in data ['cyc-b :deps 'cyc-a])))
    (testing "the data builds a db"
      (is (= 2 (count (filter #{'cyc-a 'cyc-b} (deps/artifact-keys (deps/build-db data)))))))))

(deftest links-resolve-to-their-target
  (let [data (convert)]
    (is (= "0.1.0" (get-in data ['local-pkg :version])))
    (is (= {:version "^0.6.0"} (get-in data ['local-pkg :deps 'negotiator])))))

(deftest metadata
  (let [data (convert)]
    (testing "link to npm"
      (is (= {:title "npm"
              :label "npmjs.com"
              :url   "https://www.npmjs.com/package/@babel/core/v/7.22.0"}
             (get-in data [babel-core :link]))))
    (testing "license comes from the lockfile"
      (is (= [{:name "MIT"}] (get-in data ['express :metadata :licenses])))
      (is (= [{:name "BSD-3-Clause"}] (get-in data ['old-lib :metadata :licenses]))))
    (testing "no metadata or size without a lookup"
      (is (nil? (get-in data ['cyc-a :metadata])))
      (is (nil? (get-in data ['express :size])))))
  (testing "lookup supplies size, description and homepage"
    (let [data (convert {:lookup (fn [path _]
                                   (when (= "node_modules/express" path)
                                     {:size 1000 :description "Fast web framework" :url "https://expressjs.com"}))})]
      (is (= 1000 (get-in data ['express :size])))
      (is (= {:description "Fast web framework"
              :url         "https://expressjs.com"
              :licenses    [{:name "MIT"}]}
             (get-in data ['express :metadata]))))))

(deftest version-matches
  (let [db (deps/build-db (convert))
        match (fn [from to]
                (let [{:keys [requested-version resolved-version]}
                      (->> (deps/dependencies db from)
                           (filter #(= to (:to %)))
                           first)]
                  (layout/version-match requested-version resolved-version)))]
    (testing "satisfied ranges are exact"
      (is (= :exact (match 'ROOT lodash4)))
      (is (= :exact (match 'express lodash3)))
      (is (= :exact (match 'old-lib semver7))))))

(deftest lockfile-problem
  (is (nil? (reader/lockfile-problem lockfile)))
  (is (re-find #"version 1" (reader/lockfile-problem {"lockfileVersion" 1 "dependencies" {}})))
  (is (re-find #"npm install --package-lock-only"
               (reader/lockfile-problem {"lockfileVersion" 1}))))

(deftest read-deps-from-project
  (let [data (reader/read-deps package-json {})]
    (is (= "my-app" (get-in data ['ROOT :label])))
    (is (contains? data lodash4))
    (is (not (contains? data 'jest))))
  (is (contains? (reader/read-deps package-json {:aliases ["dev"]}) 'jest))
  (is (contains? (reader/read-deps package-json {:aliases ["peer"]}) 'peer-only)))

(deftest read-deps-uses-node-modules-when-installed
  (fs/with-temp-dir [dir {:prefix "dexter-npm-"}]
    (fs/copy package-json (fs/file dir "package.json"))
    (fs/copy "test-resources/dex/npm/package-lock.json" (fs/file dir "package-lock.json"))
    (let [express (fs/file dir "node_modules" "express")
          nested  (fs/file express "node_modules" "lodash")]
      (fs/create-dirs nested)
      (spit (fs/file express "package.json")
            (json/generate-string {"name"        "express"
                                   "description" "Fast, unopinionated web framework"
                                   "homepage"    "https://expressjs.com/"}))
      (spit (fs/file express "index.js") (apply str (repeat 100 "x")))
      ;; A nested copy is its own artifact, so doesn't count towards express
      (spit (fs/file nested "lodash.js") (apply str (repeat 5000 "y")))
      (let [data (reader/read-deps (str (fs/file dir "package.json")) {})
            size (+ 100 (fs/size (fs/file express "package.json")))]
        (is (= size (get-in data ['express :size])))
        (is (= {:description "Fast, unopinionated web framework"
                :url         "https://expressjs.com/"
                :licenses    [{:name "MIT"}]}
               (get-in data ['express :metadata])))
        (testing "packages missing from node_modules have no size"
          (is (nil? (get-in data ['accepts :size]))))))))
