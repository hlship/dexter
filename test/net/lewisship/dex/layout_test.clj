(ns net.lewisship.dex.layout-test
  (:require [clojure.test :refer [deftest is testing]]
            [net.lewisship.dex.deps :as deps]
            [net.lewisship.dex.layout :as layout]))

(defn- many-dependants-data
  "A hub artifact depended on by n libraries, each of which ROOT depends on, and
  which itself depends on `n` leaf libraries."
  [n]
  (let [libs  (mapv #(symbol "lib" (str "lib-" %)) (range n))
        leafs (mapv #(symbol "leaf" (str "leaf-" %)) (range n))]
    (merge
     {'ROOT {:version "1" :deps (into {} (map (fn [k] [k {:version "1"}])) libs)}
      'hub/hub {:version "1" :deps (into {} (map (fn [k] [k {:version "1"}])) leafs)}}
     (into {} (map (fn [k] [k {:version "1" :deps {'hub/hub {:version "1"}}}])) libs)
     (into {} (map (fn [k] [k {:version "1"}])) leafs))))

(deftest compute-layout-includes-every-box
  (let [n  150
        db (deps/build-db (many-dependants-data n))
        {:keys [left right selected-box connections]} (layout/compute-layout db 'hub/hub)]
    (testing "no windowing: every dependant and dependency is laid out"
      (is (= n (:total left) (count (:boxes left))))
      (is (= n (:total right) (count (:boxes right)))))
    (testing "boxes are in column order with row numbers"
      (is (= (range n) (map :row (:boxes left))))
      (is (= (range n) (map :row (:boxes right)))))
    (testing "the selected box is in the center column"
      (is (= 'hub/hub (:key selected-box)))
      (is (= :center (:column selected-box))))
    (testing "every dependant and dependency has a connection to the selected artifact"
      (is (= n (count (filter #(= 'hub/hub (:to %)) connections))))
      (is (= n (count (filter #(= 'hub/hub (:from %)) connections)))))))

(deftest compute-layout-empty-columns
  (let [db (deps/build-db (many-dependants-data 3))
        {:keys [left right]} (layout/compute-layout db 'ROOT)]
    (is (= 0 (:total left)) "ROOT has no dependants")
    (is (= [] (:boxes left)))
    (is (= 3 (:total right)))))

(deftest version-match-versions
  (testing "plain versions"
    (is (= :exact (layout/version-match "1.2.3" "1.2.3")))
    (is (= :compatible (layout/version-match "1.2.3" "1.9.0")))
    (is (= :incompatible (layout/version-match "1.2.3" "2.0.0")))
    (is (= :compatible (layout/version-match "0.2.3" "0.2.9")))
    (is (= :incompatible (layout/version-match "0.2.3" "0.3.0")))
    (is (= :compatible (layout/version-match "1.2" "1.5.0")))
    (is (= :incompatible (layout/version-match "1.2" "2.0.0"))))
  (testing "unknown"
    (is (= :unknown (layout/version-match nil "1.0.0")))
    (is (= :unknown (layout/version-match "abcdef1" "1.0.0")))
    (is (= :unknown (layout/version-match "latest" "1.0.0")))
    (is (= :unknown (layout/version-match "file:../foo" "1.0.0")))))

(deftest version-match-semver-ranges
  (testing "a satisfied range is exact"
    (is (= :exact (layout/version-match "^1.2.0" "1.9.3")))
    (is (= :exact (layout/version-match "~1.2.0" "1.2.7")))
    (is (= :exact (layout/version-match ">=1 <3" "2.4.0")))
    (is (= :exact (layout/version-match "^1.0.0 || ^2.0.0" "2.1.0")))
    (is (= :exact (layout/version-match "*" "5.0.0"))))
  (testing "an unsatisfied range is incompatible"
    (is (= :incompatible (layout/version-match "^1.2.0" "2.0.0")))
    (is (= :incompatible (layout/version-match "^1.2.0" "1.1.0")))
    (is (= :incompatible (layout/version-match "~1.2.0" "1.3.0"))))
  (testing "a range with an unparseable resolved version is unknown"
    (is (= :unknown (layout/version-match "^1.2.0" "unknown")))
    (is (= :unknown (layout/version-match "^1.2.0" nil)))))
