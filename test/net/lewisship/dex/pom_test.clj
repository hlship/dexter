(ns net.lewisship.dex.pom-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [net.lewisship.dex.pom :as pom]))

(def ^:dynamic *m2* nil)
(def ^:dynamic *gradle* nil)

(use-fixtures :each
  (fn [f]
    (let [root (fs/create-temp-dir {:prefix "dexter-pom-test-"})
          m2 (fs/file root "m2")
          gradle (fs/file root "gradle")]
      (fs/create-dirs m2)
      (fs/create-dirs gradle)
      (try
        (with-redefs [pom/m2-repo (fs/file m2)
                      pom/gradle-cache (fs/file gradle)]
          (binding [*m2* m2 *gradle* gradle]
            (f)))
        (finally
          (fs/delete-tree root))))))

(defn- pom-xml
  [description]
  (str "<project><description>" description "</description>"
       "<url>https://example.org/thing</url>"
       "<licenses><license><name>Apache-2.0</name><url>https://apache.org/l</url></license></licenses>"
       "</project>"))

(defn- write!
  [file content]
  (fs/create-dirs (fs/parent file))
  (spit file content))

(deftest finds-in-maven-repository
  (write! (fs/file *m2* "org" "example" "thing" "1.0" "thing-1.0.pom") (pom-xml "From Maven"))
  (write! (fs/file *m2* "org" "example" "thing" "1.0" "thing-1.0.jar") "12345")
  (is (= {:description "From Maven"
          :url         "https://example.org/thing"
          :licenses    [{:name "Apache-2.0" :url "https://apache.org/l"}]
          :jar-size    "5.0B"}
         (pom/pom-metadata 'org.example/thing "1.0")))
  (is (= 5 (pom/jar-size 'org.example/thing "1.0"))))

(deftest finds-in-gradle-cache
  (testing "the POM and JAR are in different hash directories"
    (write! (fs/file *gradle* "org.example" "thing" "1.0" "aaa111" "thing-1.0.pom") (pom-xml "From Gradle"))
    (write! (fs/file *gradle* "org.example" "thing" "1.0" "bbb222" "thing-1.0.jar") "1234567")
    ;; Not the artifact's own JAR
    (write! (fs/file *gradle* "org.example" "thing" "1.0" "ccc333" "thing-1.0-sources.jar") "12")
    (is (= {:description "From Gradle"
            :url         "https://example.org/thing"
            :licenses    [{:name "Apache-2.0" :url "https://apache.org/l"}]
            :jar-size    "7.0B"}
           (pom/pom-metadata 'org.example/thing "1.0")))
    (is (= 7 (pom/jar-size 'org.example/thing "1.0")))))

(deftest short-key-when-group-equals-artifact
  (write! (fs/file *gradle* "commons-codec" "commons-codec" "1.16.0" "abc" "commons-codec-1.16.0.pom")
          (pom-xml "Codec"))
  (is (= "Codec" (:description (pom/pom-metadata 'commons-codec "1.16.0")))))

(deftest maven-repository-wins
  (write! (fs/file *m2* "org" "example" "thing" "1.0" "thing-1.0.pom") (pom-xml "From Maven"))
  (write! (fs/file *gradle* "org.example" "thing" "1.0" "aaa111" "thing-1.0.pom") (pom-xml "From Gradle"))
  (is (= "From Maven" (:description (pom/pom-metadata 'org.example/thing "1.0")))))

(deftest missing-artifact
  (is (nil? (pom/pom-metadata 'org.example/nope "1.0")))
  (is (nil? (pom/jar-size 'org.example/nope "1.0")))
  (testing "project dependencies and ROOT, which are not in any repository"
    (is (nil? (pom/pom-metadata 'ROOT "unspecified")))
    (is (nil? (pom/pom-metadata 'backend/malick "unspecified")))))
