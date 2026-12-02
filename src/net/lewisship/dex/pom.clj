(ns net.lewisship.dex.pom
  "Reads metadata (description, homepage URL) from Maven POM files
  in the local Maven repository (~/.m2/repository) or, failing that, Gradle's
  module cache (~/.gradle/caches/modules-2/files-2.1).

  In the Maven repository, files are located by convention:
    ~/.m2/repository/{group-path}/{artifact}/{version}/{artifact}-{version}.pom

  where group-path replaces dots with directory separators.

  Gradle's cache is laid out as:
    {group}/{artifact}/{version}/{sha1}/{artifact}-{version}.pom

  where the group keeps its dots, and each file (the POM, the JAR) is in a directory
  named for its own SHA-1, so they are not next to each other."
  (:require [clj-commons.humanize :as humanize]
            [clojure.java.io :as io]
            [clojure.string :as string]
            [clojure.xml :as xml])
  (:import (java.io File)))

(def ^:private m2-repo
  "Default local Maven repository path."
  (io/file (System/getProperty "user.home") ".m2" "repository"))

(def ^:private gradle-cache
  "Gradle's module cache, under GRADLE_USER_HOME (default ~/.gradle)."
  (io/file (or (not-empty (System/getenv "GRADLE_USER_HOME"))
               (io/file (System/getProperty "user.home") ".gradle"))
           "caches" "modules-2" "files-2.1"))

(defn- coordinates
  "Splits a Maven-style artifact key (symbol) into [group artifact].
  The artifact key uses the `group/artifact` convention;
  when group equals artifact, the key may be just `artifact`."
  [artifact-key]
  (let [s     (str artifact-key)
        slash (string/index-of s "/")]
    (if slash
      [(subs s 0 slash) (subs s (inc slash))]
      [s s])))

(defn- m2-file
  ^File [artifact-key version extension]
  (let [[group artifact] (coordinates artifact-key)]
    (io/file m2-repo (string/replace group "." "/") artifact version
             (str artifact "-" version "." extension))))

(defn- gradle-file
  "Finds the file in Gradle's cache; the file is in a directory named for its hash, so
  every hash directory is searched."
  ^File [artifact-key version extension]
  (let [[group artifact] (coordinates artifact-key)
        file-name (str artifact "-" version "." extension)]
    (->> (.listFiles (io/file gradle-cache group artifact version))
         (map #(io/file % file-name))
         (filter #(.isFile ^File %))
         first)))

(defn- find-file
  "Finds the file with the given extension (\"pom\" or \"jar\") for the artifact, first in
  the local Maven repository, then in Gradle's cache.  Returns a File, or nil."
  ^File [artifact-key version extension]
  (let [m2 (m2-file artifact-key version extension)]
    (if (.isFile m2)
      m2
      (gradle-file artifact-key version extension))))

(defn jar-size
  "Returns the size in bytes of the JAR for the given Maven-style artifact key
  and version in the local Maven repository or Gradle cache, or nil if it isn't there."
  [artifact-key version]
  (some-> (find-file artifact-key version "jar") .length))

(defn- child-text
  "Returns the text content of the first child element with the given tag,
  or nil if not found."
  [el tag]
  (some (fn [child]
          (when (and (map? child) (= tag (:tag child)))
            (first (:content child))))
        (:content el)))

(defn- parse-licenses
  "Extracts license entries from a parsed POM root element.
  Returns a vector of {:name ... :url ...} maps, or nil if none."
  [root]
  (when-let [licenses-el (first (filter #(= :licenses (:tag %)) (:content root)))]
    (not-empty
     (into []
           (keep (fn [el]
                   (when (= :license (:tag el))
                     (let [n (child-text el :name)
                           u (child-text el :url)]
                       (when n {:name n :url u})))))
           (:content licenses-el)))))

(defn- parse-pom
  "Parses a POM file and returns a map with :fields (tag->text for simple
  top-level elements) and :licenses (vector of license maps)."
  [file]
  (with-open [in (io/input-stream file)]
    (let [root (xml/parse in)]
      {:fields   (into {}
                       (keep (fn [el]
                               (when (and (map? el)
                                          (= 1 (count (:content el)))
                                          (string? (first (:content el))))
                                 [(:tag el) (first (:content el))])))
                       (:content root))
       :licenses (parse-licenses root)})))

(defn pom-metadata
  "Returns a map with :description and :url extracted from the POM file
  for the given artifact key and version. Returns nil for missing keys.
  Returns nil entirely if the POM file does not exist or cannot be parsed."
  [artifact-key version]
  (try
    (when-let [f (find-file artifact-key version "pom")]
      (let [{:keys [fields licenses]} (parse-pom f)
            jar (find-file artifact-key version "jar")]
        (cond-> {:description (:description fields)
                 :url         (:url fields)
                 :licenses    licenses}
          jar
          (assoc :jar-size (humanize/filesize (.length jar))))))
    (catch Exception _
      nil)))
