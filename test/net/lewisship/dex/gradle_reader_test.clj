(ns net.lewisship.dex.gradle-reader-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing]]
            [net.lewisship.dex.deps :as deps]
            [net.lewisship.dex.gradle-reader :as reader]))

;; The EDN format written by resources/dex/gradle-init.gradle.  The `app` project depends on
;; the `lib` project and on spring-web; spring-web requests spring-core 6.1.0 but the
;; resolved version is 6.1.4.

(def ^:private init-script-output
  {:root       "com.example:app:1.0"
   :components {"com.example:app:1.0"
                {:group "com.example" :name "app" :version "1.0"
                 :deps  [{:id "com.example:lib:1.0" :requested "1.0"}
                         {:id "org.springframework:spring-web:6.1.4" :requested "6.1.4"}
                         {:id "commons-codec:commons-codec:1.16.0" :requested "1.16.0"}]}

                "com.example:lib:1.0"
                {:group "com.example" :name "lib" :version "1.0"
                 :deps  [{:id "org.springframework:spring-core:6.1.4" :requested "6.1.4"}]}

                "org.springframework:spring-web:6.1.4"
                {:group "org.springframework" :name "spring-web" :version "6.1.4" :size 2000
                 :deps  [{:id "org.springframework:spring-core:6.1.4" :requested "6.1.0"}]}

                "org.springframework:spring-core:6.1.4"
                {:group "org.springframework" :name "spring-core" :version "6.1.4" :size 1000
                 :deps  []}

                "commons-codec:commons-codec:1.16.0"
                {:group "commons-codec" :name "commons-codec" :version "1.16.0" :size 300
                 :deps  []}}})

(deftest convert-builds-artifact-map
  (let [data (reader/convert init-script-output)]
    (testing "root becomes ROOT, labeled with the project name"
      (is (= {:version "1.0"
              :label   "app"
              :deps    {'com.example/lib                    {:version "1.0"}
                        'org.springframework/spring-web     {:version "6.1.4"}
                        'commons-codec                      {:version "1.16.0"}}}
             (get data 'ROOT))))

    (testing "group and name are combined into the key, or just the name when they are the same"
      (is (contains? data 'org.springframework/spring-core))
      (is (contains? data 'commons-codec))
      (is (not (contains? data 'commons-codec/commons-codec))))

    (testing "dependency edges carry the requested version"
      (is (= {'org.springframework/spring-core {:version "6.1.0"}}
             (:deps (get data 'org.springframework/spring-web)))))

    (testing "sizes are kept, and leaves have no :deps"
      (is (= {:version "6.1.4" :size 1000}
             (get data 'org.springframework/spring-core))))

    (testing "project dependencies are ordinary artifacts"
      (is (= "1.0" (:version (get data 'com.example/lib)))))))

(deftest convert-output-is-valid-for-build-db
  (let [db (deps/build-db (reader/convert init-script-output))]
    (is (= 5 (count (:artifacts db))))
    (is (= [{:from 'ROOT :requested-version "1.0"}]
           (get-in db [:dependants 'com.example/lib])))
    (testing "version overrides show up as differing requested versions"
      (is (= #{"6.1.0" "6.1.4"}
             (set (map :requested-version (get-in db [:dependants 'org.springframework/spring-core]))))))))

(deftest convert-project-source-size
  (let [dir (fs/create-temp-dir {:prefix "dexter-gradle-test-"})]
    (try
      (fs/create-dirs (fs/file dir "src" "main"))
      (spit (fs/file dir "src" "main" "Foo.kt") "0123456789")
      (let [data (reader/convert (-> init-script-output
                                     (assoc-in [:components "com.example:lib:1.0" :project-dir] (str dir))))]
        (is (= 10 (:size (get data 'com.example/lib)))))
      (finally
        (fs/delete-tree dir)))))

(deftest find-gradle-prefers-wrapper-then-path
  (let [dir     (fs/create-temp-dir {:prefix "dexter-gradle-test-"})
        wrapper (fs/file dir (if (fs/windows?) "gradlew.bat" "gradlew"))]
    (try
      (with-redefs [fs/which (fn [_] (fs/path "/opt/gradle/bin/gradle"))]
        (testing "without a wrapper, gradle on the PATH is used"
          (is (= {:executable (str (fs/path "/opt/gradle/bin/gradle")) :wrapper? false}
                 (reader/find-gradle dir))))
        (testing "a wrapper is preferred"
          (spit wrapper "")
          (is (= {:executable (str wrapper) :wrapper? true}
                 (reader/find-gradle dir)))))
      (testing "no wrapper and no gradle on the PATH"
        (fs/delete wrapper)
        (with-redefs [fs/which (constantly nil)]
          (is (nil? (reader/find-gradle dir)))))
      (finally
        (fs/delete-tree dir)))))

(deftest find-wrapper-searches-ancestors
  (let [dir     (fs/create-temp-dir {:prefix "dexter-gradle-test-"})
        sub     (fs/file dir "sub" "project")
        wrapper (fs/file dir (if (fs/windows?) "gradlew.bat" "gradlew"))]
    (try
      (fs/create-dirs sub)
      (is (nil? (reader/find-wrapper sub)) "no wrapper anywhere (assuming none in the temp dir's ancestors)")
      (spit wrapper "")
      (is (= (str wrapper) (reader/find-wrapper sub)))
      (is (= (str wrapper) (reader/find-wrapper dir)))
      (finally
        (fs/delete-tree dir)))))
