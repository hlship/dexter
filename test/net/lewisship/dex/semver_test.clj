(ns net.lewisship.dex.semver-test
  (:require [clojure.test :refer [deftest is testing are]]
            [net.lewisship.dex.semver :as semver]))

(deftest parse-version
  (is (= {:major 1 :minor 2 :patch 3 :pre []} (semver/parse-version "1.2.3")))
  (is (= {:major 1 :minor 2 :patch 3 :pre ["beta" 1]} (semver/parse-version "v1.2.3-beta.1+build.5")))
  (is (nil? (semver/parse-version "1.2")))
  (is (nil? (semver/parse-version "latest")))
  (is (nil? (semver/parse-version nil))))

(deftest satisfies-caret
  (are [version range expected] (= expected (semver/satisfies? version range))
    "1.2.3" "^1.2.3" true
    "1.9.0" "^1.2.3" true
    "1.2.2" "^1.2.3" false
    "2.0.0" "^1.2.3" false
    "0.2.9" "^0.2.3" true
    "0.3.0" "^0.2.3" false
    "0.0.3" "^0.0.3" true
    "0.0.4" "^0.0.3" false
    "0.9.0" "^0" true
    "1.0.0" "^0" false
    "1.5.0" "^1" true
    "1.5.0" "^1.2" true
    "1.1.0" "^1.2" false
    "0.0.9" "^0.0" true
    "0.1.0" "^0.0" false))

(deftest satisfies-tilde
  (are [version range expected] (= expected (semver/satisfies? version range))
    "1.2.9" "~1.2.3" true
    "1.3.0" "~1.2.3" false
    "1.2.2" "~1.2.3" false
    "1.9.9" "~1" true
    "2.0.0" "~1" false
    "1.2.5" "~1.2" true
    "1.3.0" "~1.2" false
    "1.2.5" "~>1.2.3" true))

(deftest satisfies-x-ranges
  (are [version range expected] (= expected (semver/satisfies? version range))
    "5.5.5" "*" true
    "5.5.5" "x" true
    "1.2.9" "1.2.x" true
    "1.3.0" "1.2.x" false
    "1.9.9" "1.x" true
    "2.0.0" "1.x" false
    "1.2.3" "1.2.3" true
    "1.2.4" "1.2.3" false
    "1.2.3" "=1.2.3" true
    "1.2.9" "1.2" true
    "1.3.0" "1.2" false))

(deftest satisfies-comparators
  (are [version range expected] (= expected (semver/satisfies? version range))
    "1.2.3" ">=1.2.3" true
    "1.2.2" ">=1.2.3" false
    "1.2.4" ">1.2.3" true
    "1.2.3" ">1.2.3" false
    "2.0.0" ">1" true
    "1.9.0" ">1" false
    "1.9.0" "<2" true
    "2.0.0" "<2" false
    "2.0.0" "<=2" true
    "2.9.0" "<=2" true
    "3.0.0" "<=2" false
    "1.5.0" ">=1.2.3 <2.0.0" true
    "2.0.0" ">=1.2.3 <2.0.0" false
    "1.5.0" ">= 1.2.3 < 2.0.0" true
    "9.9.9" ">=0.0.0" true
    "1.0.0" ">*" false))

(deftest satisfies-hyphen-and-or
  (are [version range expected] (= expected (semver/satisfies? version range))
    "1.2.3" "1.2.3 - 2.3.4" true
    "2.3.4" "1.2.3 - 2.3.4" true
    "2.3.5" "1.2.3 - 2.3.4" false
    "2.3.9" "1.2.3 - 2.3" true
    "2.4.0" "1.2.3 - 2.3" false
    "1.1.0" "1.2.3 - 2.3.4" false
    "1.0.0" "^1.0.0 || ^2.0.0" true
    "2.5.0" "^1.0.0 || ^2.0.0" true
    "3.0.0" "^1.0.0 || ^2.0.0" false
    "3.0.0" "^1.0.0||^2.0.0||>=3" true))

(deftest satisfies-prerelease
  (are [version range expected] (= expected (semver/satisfies? version range))
    "1.2.3-beta.2" "^1.2.3-beta.1" true
    "1.2.3-beta.0" "^1.2.3-beta.1" false
    "1.2.3" "^1.2.3-beta.1" true
    "1.3.0-beta.1" "^1.2.3-beta.1" false
    ;; Prereleases don't satisfy ranges that don't mention them
    "2.0.0-alpha" "^1.0.0" false
    "2.0.0-alpha" ">=1.0.0" false
    "1.5.0-rc.1" "*" false
    "1.2.3-beta.1" "1.2.3-beta.1" true
    "1.2.3-alpha" "1.2.3-beta.1" false
    "1.0.0-alpha.1" ">1.0.0-alpha" true
    "1.0.0-alpha.beta" ">1.0.0-alpha.1" true))

(deftest not-a-range
  (testing "specifications that are not semver ranges yield nil"
    (are [range] (nil? (semver/satisfies? "1.2.3" range))
      "latest"
      "file:../foo"
      "github:user/repo#abc"
      "git+https://example.com/foo.git"
      "npm:other@^1.0.0"
      "http://example.com/foo.tgz"))
  (is (nil? (semver/satisfies? "not-a-version" "^1.0.0"))))

(deftest range-spec?
  (are [s expected] (= expected (semver/range-spec? s))
    "^1.2.3" true
    "~1.2.3" true
    ">=1.0 <2" true
    "1.x" true
    "1.2.*" true
    "*" true
    "1.0.0 - 2.0.0" true
    "^1 || ^2" true
    ;; plain versions are not range syntax
    "1.2.3" false
    "1.2" false
    "1.0.0-x.7" false
    "1" false
    nil false
    ;; not ranges at all
    "latest" false
    "file:../foo" false
    "[1.0,2.0)" false
    "unknown" false))
