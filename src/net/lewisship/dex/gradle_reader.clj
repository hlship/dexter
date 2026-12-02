(ns net.lewisship.dex.gradle-reader
  "Reads Gradle project dependency data by running Gradle as a subprocess.

  Dexter injects an init script (resources/dex/gradle-init.gradle) with `--init-script`.  The script
  registers a `dexterDependencies` task that resolves one configuration (`runtimeClasspath` by default)
  and writes the resolved dependency graph, including the originally requested version of each edge
  and the size of each artifact's files, as EDN.  This namespace converts that into the flat artifact
  map expected by deps/build-db.

  Gradle executable lookup order:
  1. The Gradle wrapper (gradlew, or gradlew.bat on Windows) in the project directory or the nearest
     ancestor containing one, so that a subproject of a multi-project build can be explored from its
     own directory.
  2. gradle on PATH.

  It is an error if no Gradle executable can be found.

  Gradle is invoked with `-p <project-dir>`, so the project explored is the one whose directory
  contains the build file (the root project, or a subproject).

  The output format matches the standard reader contract:
  {artifact-key -> {:version string, :label string?, :deps {artifact-key -> {:version string}}}}"
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clj-commons.ansi :refer [perr]]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as string]
            [net.lewisship.cli-tools :refer [abort]]
            [net.lewisship.dex.size :as size]))

(def default-configuration "runtimeClasspath")

(defn- wrapper-name
  []
  (if (fs/windows?) "gradlew.bat" "gradlew"))

(defn find-wrapper
  "Finds the Gradle wrapper script in the project directory or the nearest ancestor containing one.
  Returns an absolute path string, or nil."
  [project-dir]
  (loop [dir (fs/absolutize project-dir)]
    (when dir
      (let [f (fs/file dir (wrapper-name))]
        (if (fs/exists? f)
          (str f)
          (recur (fs/parent dir)))))))

(defn find-gradle
  "Finds the Gradle executable to use: the project's wrapper (see find-wrapper), then gradle on
  the PATH.  Returns a map with :executable (an absolute path string) and :wrapper? (true when it is the
  wrapper), or nil."
  [project-dir]
  (if-let [wrapper (find-wrapper project-dir)]
    {:executable wrapper :wrapper? true}
    (when-let [gradle (fs/which "gradle")]
      {:executable (str gradle) :wrapper? false})))

(defn- coordinate->key
  "Converts group and name to a symbol suitable as an artifact key; the short form is used
  when group and name are the same (or there is no group)."
  [group name]
  (if (or (= group name) (string/blank? group))
    (symbol name)
    (symbol group name)))

(defn- source-size
  "Size in bytes of the project's own sources (src/main), or nil if there are none."
  [project-dir]
  (size/paths-size [(fs/file project-dir "src" "main")]))

(defn convert
  "Converts the EDN written by the init script into the flat artifact map.

  The root project becomes the ROOT entry, labeled with the project's name."
  [{:keys [root components]}]
  (let [id->key (reduce-kv (fn [m id {:keys [group name]}]
                             (assoc m id (if (= id root)
                                           'ROOT
                                           (coordinate->key group name))))
                           {}
                           components)]
    (reduce-kv
      (fn [m id {:keys [name version size project-dir deps]}]
        (let [size'    (or size (when project-dir (source-size project-dir)))
              deps-map (into {}
                             (map (fn [{dep-id :id :keys [requested]}]
                                    [(id->key dep-id) {:version requested}]))
                             deps)]
          (assoc m (id->key id)
                 (cond-> {:version version}
                   (= id root) (assoc :label name)
                   size' (assoc :size size')
                   (seq deps-map) (assoc :deps deps-map)))))
      {}
      components)))

(defn- extract-init-script
  "Copies the init script out of the classpath (which may be inside a jar) to a temporary file."
  []
  (let [f (str (fs/create-temp-file {:prefix "dexter-" :suffix ".gradle"}))]
    (with-open [in (io/input-stream (io/resource "dex/gradle-init.gradle"))]
      (io/copy in (io/file f)))
    f))

(defn- failure-message
  [{:keys [out err]}]
  (let [text (or (not-empty (string/trim (or err ""))) (string/trim (or out "")))]
    [:yellow "Gradle failed:\n" text
     (when (string/includes? text "Unsupported class file major version")
       [:bold "\n\nThe JDK running Gradle is probably too new for this version of Gradle; try setting JAVA_HOME to an older JDK."])]))

(defn read-deps
  "Reads a Gradle project's dependencies by running its Gradle wrapper.

  `build-file-path` is the project's build.gradle[.kts] (or settings.gradle[.kts]); its directory is the project.

  Options:
  - :aliases - the name of the Gradle configuration to resolve (at most one; defaults to runtimeClasspath)"
  [build-file-path {:keys [aliases]}]
  (let [project-dir (-> build-file-path fs/absolutize fs/parent)
        {:keys [executable wrapper?]}
        (or (find-gradle project-dir)
            (abort [:yellow
                    "Cannot find " [:bold (wrapper-name)]
                    " in " [:bold (str project-dir)]
                    " or any parent directory, or " [:bold "gradle"] " on PATH"]))
        _           (when (> (count aliases) 1)
                      (abort [:yellow "Gradle projects accept at most one " [:bold "--alias"]
                              " (the name of a Gradle configuration), got: " (string/join ", " aliases)]))
        config      (or (first aliases) default-configuration)
        init-script (extract-init-script)
        out-file    (str (fs/create-temp-file {:prefix "dexter-" :suffix ".edn"}))
        cmd         [executable
                     "-p" (str project-dir)
                     "--init-script" init-script
                     ;; The init script's task reads project state as it executes
                     "--no-configuration-cache"
                     "--console=plain"
                     "--quiet"
                     (str "-Pdexter.out=" out-file)
                     (str "-Pdexter.configuration=" config)
                     "dexterDependencies"]
        _           (perr [:faint "Running Gradle to resolve " config " ..."])]
    (try
      (let [result (try
                     (apply process/shell
                            {:dir      (str (if wrapper?
                                              (fs/parent executable)
                                              project-dir))
                             :out      :string
                             :err      :string
                             :continue true}
                            cmd)
                     (catch Exception e
                       {:exit 1 :err (.getMessage e)}))]
        (when-not (zero? (:exit result))
          (abort (failure-message result)))
        (convert (edn/read-string (slurp out-file))))
      (finally
        (fs/delete-if-exists init-script)
        (fs/delete-if-exists out-file)))))
