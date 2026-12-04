(ns net.lewisship.dex.views-test
  (:require [cheshire.core :as json]
            [clojure.test :refer [deftest is testing]]
            [net.lewisship.dex.deps :as deps]
            [net.lewisship.dex.views :as views]))

(def ^:private connections->json #'views/connections->json)

(def ^:private artifact-details #'views/artifact-details)

(def ^:private connection
  {:from 'a/a :to 'b/b
   :from-id "box-a/a" :to-id "box-b/b"
   :requested-version "1" :resolved-version "1"
   :connection-type :cross-column})

(deftest arrow-attribute-carries-the-connections
  (let [value (json/parse-string (connections->json [connection] "box-a/a" 0) true)]
    (is (= {:tab 0
            :selected "box-a/a"
            :connections [{:fromId "box-a/a"
                           :toId "box-b/b"
                           :requestedVersion "1"
                           :resolvedVersion "1"
                           :type "cross-column"
                           :matchType "exact"}]}
           value))))

;; Datastar runs the draw-arrows plugin only when the attribute's value changes. Two
;; views may have exactly the same connections but different layouts (e.g. a and b
;; depend only on each other: selecting either gives the same single connection), and
;; the arrows must still be redrawn. See issue #25.
(deftest arrow-attribute-changes-when-only-the-selection-changes
  (let [same-connections [connection]
        value-for (fn [selected tab] (connections->json same-connections selected tab))]
    (testing "navigating to a different artifact, with identical connections"
      (is (not= (value-for "box-a/a" 0)
                (value-for "box-b/b" 0))))
    (testing "switching to another tab that has the same artifact selected"
      (is (not= (value-for "box-a/a" 0)
                (value-for "box-a/a" 1))))
    (testing "an unchanged view produces an unchanged value, so nothing is redrawn needlessly"
      (is (= (value-for "box-a/a" 0)
             (value-for "box-a/a" 0))))))

(deftest artifact-details-prefer-reader-supplied-metadata
  (let [link {:title "npm" :label "npmjs.com" :url "https://www.npmjs.com/package/left-pad/v/1.3.0"}
        db   (deps/build-db {'ROOT     {:version "1" :deps {'left-pad {:version "^1.0.0"}}}
                             'left-pad {:version  "1.3.0"
                                        :link     link
                                        :metadata {:description "Pads strings"
                                                   :licenses    [{:name "WTFPL"}]}}
                             'no-meta  {:version "1.0.0"}})]
    (testing "metadata and link supplied by the reader are used as-is"
      (is (= {:description "Pads strings"
              :licenses    [{:name "WTFPL"}]
              :link        link}
             (artifact-details db 'left-pad "left-pad" "1.3.0"))))
    (testing "a link alone is enough"
      (let [db' (deps/build-db {'ROOT {:version "1"} 'x {:version "1" :link link}})]
        (is (= {:link link} (artifact-details db' 'x "x" "1")))))
    (testing "artifacts without metadata fall back to the local Maven repository, which has no entry here"
      (is (nil? (:link (artifact-details db 'no-meta "no-meta" "1.0.0")))))))
