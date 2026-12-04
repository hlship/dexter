(ns net.lewisship.dex.npm-reader
  "Reads Node (npm) project dependency data from package-lock.json (lockfile version 2 or 3).

  Unlike the JVM ecosystems, npm can install several versions of the same package, each in
  its own directory (node_modules/a/node_modules/b is a private copy of b used by a).  The
  lockfile lists every installed copy by path, along with its exact version.

  The reader walks the installed packages from the project, resolving each dependency the way
  Node does: look for node_modules/<name> beside the requiring package, then in each enclosing
  directory.  The result uses the standard reader contract, with these conventions:

  - A package installed at a single version is keyed by its name (lodash, @babel/core).
  - A package installed at several versions gets a key per version (lodash@3.10.1, lodash@4.17.21),
    so that each copy is its own box in the UI; the :version is always the plain version.
  - An edge's :version is the requested semver range (^4.0.0), as written in package.json; see
    net.lewisship.dex.semver for how ranges are compared to resolved versions.
  - Artifacts carry :link (an npmjs.com page) and, when available, :metadata (:description, :url,
    :licenses) used by the properties panel.
  - :size is the size of the package's directory in node_modules, excluding nested copies, which are
    their own artifacts.  Sizes and descriptions are only available when node_modules is installed.

  Aliases select additional dependency groups of the project (not of its dependencies):
  `dev` adds devDependencies and `peer` adds peerDependencies.  By default only dependencies and
  optionalDependencies are included.

  Not supported: yarn, pnpm, lockfile version 1, and npm workspaces."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clj-commons.ansi :refer [perr]]
            [clojure.string :as string]
            [net.lewisship.cli-tools :refer [abort]]
            [net.lewisship.dex.size :as size]))

(def alias->group
  "Aliases (--alias) that add a dependency group of the root project."
  {"dev"  "devDependencies"
   "peer" "peerDependencies"})

(def default-groups ["dependencies" "optionalDependencies"])

;; npm installs peer dependencies, so for the packages in node_modules they are real
;; dependencies; only for the project itself are they opt-in.
(def ^:private transitive-groups ["dependencies" "optionalDependencies" "peerDependencies"])

(defn lockfile-problem
  "Returns a message describing why the lockfile can't be used, or nil when it is usable."
  [lockfile]
  (when-not (map? (get lockfile "packages"))
    (str "package-lock.json is lockfile version " (or (get lockfile "lockfileVersion") 1)
         ", which lists no installed packages by location; dexter needs version 2 or 3. "
         "Regenerate it with npm 7 or later: npm install --package-lock-only")))

;; --- Resolution, following Node's lookup rules

(defn- install-name
  "The name a package is installed under: the last name in a node_modules path."
  [path]
  (if-let [idx (string/last-index-of path "node_modules/")]
    (subs path (+ idx (count "node_modules/")))
    (last (string/split path #"/"))))

(defn- parent-path
  "The directory (as a lockfile path; \"\" is the project) that encloses a package's node_modules."
  [path]
  (let [idx (string/last-index-of path "node_modules/")]
    (if (and idx (pos? idx))
      (subs path 0 (dec idx))
      "")))

(defn- find-installed
  "Finds the lockfile path of the copy of dep-name that code at `from-path` would load."
  [packages from-path dep-name]
  (loop [dir from-path]
    (let [candidate (str (when (seq dir) (str dir "/")) "node_modules/" dep-name)]
      (cond
        (contains? packages candidate) candidate
        (empty? dir) nil
        :else (recur (parent-path dir))))))

(defn- follow-link
  "A link entry is a symlink to another entry (a local package); returns the path of the actual
  package, or nil if it isn't in the lockfile."
  [packages path]
  (let [entry (get packages path)]
    (if (get entry "link")
      (let [target (get entry "resolved")]
        (when (contains? packages target)
          target))
      path)))

(defn- resolve-graph
  "Walks the installed packages reachable from the project, returning
  {lockfile-path -> {dependency-name -> {:target lockfile-path, :range string}}}.
  Dependencies that are not installed (optional ones, typically) are omitted."
  [packages root-groups]
  (loop [queue ["" ] graph {}]
    (if (empty? queue)
      graph
      (let [path (first queue)]
        (if (contains? graph path)
          (recur (rest queue) graph)
          (let [entry (get packages path)
                groups (if (= "" path) root-groups transitive-groups)
                specs (into (sorted-map) (mapcat #(get entry %)) groups)
                edges (into (sorted-map)
                            (keep (fn [[dep-name range]]
                                    (when-let [target (some->> (find-installed packages path dep-name)
                                                               (follow-link packages))]
                                      [dep-name {:target target :range range}])))
                            specs)]
            (recur (into (vec (rest queue)) (map :target (vals edges)))
                   (assoc graph path edges))))))))

;; --- Conversion

(defn- package-id
  "[name version] of the package at a lockfile path; name is the real package name (differing from
  the install name only for npm: aliases)."
  [packages path]
  (let [entry (get packages path)]
    [(or (get entry "name") (install-name path))
     (or (get entry "version") "unknown")]))

(defn- license-name
  [license]
  (cond
    (and (string? license) (not (string/blank? license))) license
    (and (map? license) (string? (get license "type"))) (get license "type")))

(defn- merge-deps
  [artifact deps]
  (let [merged (merge deps (:deps artifact))]
    (if (seq merged)
      (assoc artifact :deps merged)
      artifact)))

(defn convert
  "Converts a parsed package-lock.json (string keys) into the flat artifact map.

  Options:
  - :groups       - dependency groups of the project to include (default is `default-groups`)
  - :lookup       - (fn [lockfile-path entry]) returning {:size :description :url} for an installed
                    package, or nil
  - :project-name - label for ROOT, when the lockfile doesn't name the project"
  [lockfile {:keys [groups lookup project-name]
             :or   {groups default-groups
                    lookup (constantly nil)}}]
  (let [packages         (get lockfile "packages")
        graph            (resolve-graph packages groups)
        ;; Shallowest (most hoisted) copies first
        paths            (->> (keys graph)
                              (remove #{""})
                              (sort-by (juxt count identity)))
        path->id         (into {} (map (fn [path] [path (package-id packages path)])) paths)
        versions-by-name (reduce (fn [m [name version]]
                                   (update m name (fnil conj #{}) version))
                                 {}
                                 (vals path->id))
        path->key        (fn [path]
                           (if (= "" path)
                             'ROOT
                             (let [[name version] (path->id path)]
                               (if (> (count (get versions-by-name name)) 1)
                                 (symbol (str name "@" version))
                                 (symbol name)))))
        edges->deps      (fn [edges]
                           (into {}
                                 (map (fn [[_ {:keys [target range]}]]
                                        [(path->key target) {:version range}]))
                                 edges))
        artifact         (fn [path]
                           (let [entry                      (get packages path)
                                 [name version]             (path->id path)
                                 {:keys [size description url]} (lookup path entry)
                                 license                    (license-name (get entry "license"))
                                 metadata                   (cond-> {}
                                                              description (assoc :description description)
                                                              url (assoc :url url)
                                                              license (assoc :licenses [{:name license}]))]
                             (cond-> {:version version
                                      :link    {:title "npm"
                                                :label "npmjs.com"
                                                :url   (str "https://www.npmjs.com/package/" name "/v/" version)}}
                               size (assoc :size size)
                               (seq metadata) (assoc :metadata metadata))))
        packages-data    (reduce (fn [m path]
                                   (let [k    (path->key path)
                                         deps (edges->deps (get graph path))]
                                     ;; Copies of the same version (in different directories) share an artifact
                                     (assoc m k (merge-deps (or (get m k) (artifact path)) deps))))
                                 {}
                                 paths)
        root             (get packages "")
        root-label       (or (get root "name") project-name)]
    (assoc packages-data
           'ROOT (merge-deps (cond-> {:version (or (get root "version") "unknown")}
                               root-label (assoc :label root-label))
                             (edges->deps (get graph ""))))))

;; --- Reading from disk

(defn- read-json
  [file]
  (try
    (json/parse-string (slurp file))
    (catch Exception _ nil)))

(defn- node-modules-lookup
  "Returns a :lookup function for convert that reads installed packages from node_modules."
  [project-dir]
  (fn [path entry]
    (let [dir (fs/file project-dir path)]
      (when (and (not (get entry "link"))
                 (fs/directory? dir))
        (let [package-json (read-json (fs/file dir "package.json"))
              description  (get package-json "description")
              homepage     (get package-json "homepage")]
          (cond-> {:size (size/directory-size dir #{"node_modules"})}
            (string? description) (assoc :description description)
            (string? homepage) (assoc :url homepage)))))))

(defn read-deps
  "Reads an npm project's dependencies from the package-lock.json next to the package.json.

  Options:
  - :aliases - dependency groups to add: `dev` (devDependencies), `peer` (peerDependencies)
  - :label   - display label for the ROOT entry (defaults to the package name)"
  [package-json-path {:keys [aliases label]}]
  (let [project-dir (-> package-json-path fs/absolutize fs/parent)
        lock-file   (fs/file project-dir "package-lock.json")
        unknown     (remove alias->group aliases)]
    (when (seq unknown)
      (abort [:yellow "Unknown " [:bold "--alias"] " for an npm project: " (string/join ", " unknown)
              ", expected one of: " (string/join ", " (sort (keys alias->group)))]))
    (when-not (fs/exists? lock-file)
      (abort [:yellow "No " [:bold "package-lock.json"] " found in " [:bold (str project-dir)]
              "; create one with: npm install --package-lock-only"]))
    (let [lockfile (or (read-json lock-file)
                       (abort [:yellow "Unable to parse " [:bold (str lock-file)]]))]
      (when-let [problem (lockfile-problem lockfile)]
        (abort [:yellow problem]))
      (when-not (fs/directory? (fs/file project-dir "node_modules"))
        (perr [:faint "No node_modules directory; package sizes and descriptions are not available"]))
      (convert lockfile {:groups       (into default-groups (map alias->group) aliases)
                         :lookup       (node-modules-lookup project-dir)
                         :project-name (or label (str (fs/file-name project-dir)))}))))
