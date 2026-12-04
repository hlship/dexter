(ns net.lewisship.dex.semver
  "A small implementation of npm-style semantic version ranges, as used in package.json
  dependency specifications (caret, tilde, x-ranges, comparators, hyphen ranges, and ||).

  Only what dexter needs is provided: deciding whether a resolved version satisfies a requested
  range.  Specifications that are not semver ranges (git URLs, file: paths, dist-tags such as
  `latest`, npm: aliases) are not parseable and are reported as such (nil), not as failures."
  (:refer-clojure :exclude [satisfies?])
  (:require [clojure.string :as string]))

;; --- Versions

(defn- parse-num
  [s]
  (or (parse-long s) (bigint s)))

(defn- parse-pre
  "Parses a prerelease string such as \"beta.1\" into [\"beta\" 1]."
  [s]
  (mapv #(if (re-matches #"\d+" %) (parse-num %) %)
        (string/split s #"\.")))

(def ^:private partial-pattern
  #"^[v=]*(\d+|[xX*])(?:\.(\d+|[xX*]))?(?:\.(\d+|[xX*]))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$")

(defn- num-part
  [s]
  (when (and s (re-matches #"\d+" s))
    (parse-num s)))

(defn- parse-partial
  "Parses a possibly partial version (1, 1.2, 1.2.x, 1.2.3-beta.1) into
  {:major :minor :patch :pre}; wildcard or missing parts are nil.  Returns nil if the string is
  not a version at all."
  [s]
  (when-let [[_ major minor patch pre] (re-matches partial-pattern s)]
    (let [major' (num-part major)
          minor' (when major' (num-part minor))
          patch' (when minor' (num-part patch))]
      {:major major'
       :minor minor'
       :patch patch'
       :pre   (if (and patch' pre) (parse-pre pre) [])})))

(defn- full-version
  [v major minor patch pre]
  (assoc v :major major :minor minor :patch patch :pre (vec pre)))

(defn- ver
  ([major minor patch] (ver major minor patch []))
  ([major minor patch pre]
   (full-version {} major minor patch pre)))

(defn parse-version
  "Parses a complete version string such as 1.2.3 or 1.2.3-beta.1+build (a leading v or = is
  tolerated).  Returns {:major :minor :patch :pre}, or nil if it is not a complete version."
  [s]
  (when (string? s)
    (when-let [{:keys [patch] :as v} (parse-partial (string/trim s))]
      (when patch
        v))))

(defn- compare-identifier
  [a b]
  (cond
    (and (number? a) (number? b)) (compare a b)
    (number? a) -1
    (number? b) 1
    :else (compare a b)))

(defn- compare-pre
  [a b]
  (cond
    (and (empty? a) (empty? b)) 0
    ;; A prerelease sorts before the release
    (empty? a) 1
    (empty? b) -1
    :else (loop [a a b b]
            (cond
              (and (empty? a) (empty? b)) 0
              (empty? a) -1
              (empty? b) 1
              :else (let [c (compare-identifier (first a) (first b))]
                      (if (zero? c)
                        (recur (rest a) (rest b))
                        c))))))

(defn- compare-versions
  [a b]
  (let [c (compare [(:major a) (:minor a) (:patch a)]
                   [(:major b) (:minor b) (:patch b)])]
    (if (zero? c)
      (compare-pre (:pre a) (:pre b))
      c)))

;; --- Ranges
;; A range is a vector of comparator sets (joined by ||); a version must satisfy every
;; comparator in at least one set.  A comparator is [op version].

(def ^:private any [[:>= (ver 0 0 0)]])

(def ^:private none [[:< (ver 0 0 0 [0])]])

(defn- lower
  "The partial version with missing parts filled in as zero."
  [{:keys [major minor patch pre]}]
  (ver (or major 0) (or minor 0) (or patch 0) pre))

;; The bumps are exclusive upper bounds, so they use the lowest prerelease (-0) to exclude
;; prereleases of the bumped version.

(defn- bump-major [{:keys [major]}] (ver (inc major) 0 0 [0]))
(defn- bump-minor [{:keys [major minor]}] (ver major (inc minor) 0 [0]))
(defn- bump-patch [{:keys [major minor patch]}] (ver major minor (inc patch) [0]))

(defn- floor
  "A bump, as an inclusive lower bound (without the -0 prerelease)."
  [v]
  (assoc v :pre []))

(defn- x-range
  [{:keys [major minor patch] :as p}]
  (cond
    (nil? major) any
    (nil? minor) [[:>= (lower p)] [:< (bump-major p)]]
    (nil? patch) [[:>= (lower p)] [:< (bump-minor p)]]
    :else [[:= (lower p)]]))

(defn- caret
  [{:keys [major minor patch] :as p}]
  (if (nil? major)
    any
    [[:>= (lower p)]
     [:< (cond
           (pos? major) (bump-major p)
           (nil? minor) (bump-major p)
           (pos? minor) (bump-minor p)
           (nil? patch) (bump-minor p)
           :else (bump-patch p))]]))

(defn- tilde
  [{:keys [major minor] :as p}]
  (cond
    (nil? major) any
    (nil? minor) [[:>= (lower p)] [:< (bump-major p)]]
    :else [[:>= (lower p)] [:< (bump-minor p)]]))

(defn- primitive
  [op {:keys [major minor patch] :as p}]
  (case op
    ">=" (if (nil? major) any [[:>= (lower p)]])
    ">" (cond
          (nil? major) none
          (nil? minor) [[:>= (floor (bump-major p))]]
          (nil? patch) [[:>= (floor (bump-minor p))]]
          :else [[:> (lower p)]])
    "<" (cond
          (nil? major) none
          (nil? patch) [[:< (assoc (lower p) :pre [0])]]
          :else [[:< (lower p)]])
    "<=" (cond
           (nil? major) any
           (nil? minor) [[:< (bump-major p)]]
           (nil? patch) [[:< (bump-minor p)]]
           :else [[:<= (lower p)]])))

(defn- parse-token
  [token]
  (when-let [[_ op version] (re-matches #"(\^|~>?|>=|<=|>|<|=)?(\S+)" token)]
    (when-let [p (parse-partial version)]
      (case op
        (nil "=") (x-range p)
        "^" (caret p)
        ("~" "~>") (tilde p)
        (primitive op p)))))

(defn- hyphen-range
  [from to]
  (let [{:keys [major minor patch] :as upper-p} to]
    (concat
      (when major [[:>= (lower from)]])
      (cond
        (nil? major) []
        (nil? minor) [[:< (bump-major upper-p)]]
        (nil? patch) [[:< (bump-minor upper-p)]]
        :else [[:<= (lower upper-p)]]))))

(defn- parse-set
  "Parses one || alternative into a vector of comparators, or nil if it is not a range."
  [s]
  (let [s (string/trim s)]
    (if (string/blank? s)
      any
      (if-let [[_ from to] (re-matches #"(\S+)\s+-\s+(\S+)" s)]
        (let [from' (parse-partial from)
              to'   (parse-partial to)]
          (when (and from' to')
            (vec (hyphen-range from' to'))))
        (let [;; Allow whitespace between an operator and its version
              s'     (string/replace s #"(\^|~>?|>=|<=|>|<|=)\s+" "$1")
              parsed (map parse-token (string/split s' #"\s+"))]
          (when (every? some? parsed)
            (vec (apply concat parsed))))))))

(defn- parse-range
  "Parses a range into a vector of comparator sets, or nil if it is not a semver range."
  [s]
  (when (string? s)
    (let [sets (map parse-set (string/split (str s " ") #"\|\|"))]
      (when (every? some? sets)
        (vec sets)))))

(defn- comparator-satisfied?
  [version [op bound]]
  (let [c (compare-versions version bound)]
    (case op
      := (zero? c)
      :> (pos? c)
      :>= (not (neg? c))
      :< (neg? c)
      :<= (not (pos? c)))))

(defn- set-satisfied?
  [version comparators]
  (and (every? #(comparator-satisfied? version %) comparators)
       ;; A prerelease only satisfies a range that mentions a prerelease of the same
       ;; major.minor.patch.
       (or (empty? (:pre version))
           (boolean
             (some (fn [[_ bound]]
                     (and (seq (:pre bound))
                          (= [(:major bound) (:minor bound) (:patch bound)]
                             [(:major version) (:minor version) (:patch version)])))
                   comparators)))))

(defn satisfies?
  "Returns true if the version string satisfies the range string, false if it does not,
  and nil if either is not valid semver (the range may be a git URL, file path, tag, etc.)."
  [version range]
  (when-let [v (parse-version version)]
    (when-let [sets (parse-range range)]
      (boolean (some #(set-satisfied? v %) sets)))))

(defn range-spec?
  "Returns true if the string is a semver range that uses range syntax (an operator, wildcard,
  hyphen, or ||), as opposed to a plain version such as 1.2.3 or a non-semver specification."
  [s]
  (and (string? s)
       (boolean (re-find #"[\^~<>=|*\s]|(?:^|\.)[xX](?:$|\.)" (string/trim s)))
       (some? (parse-range s))))
