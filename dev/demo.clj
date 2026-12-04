(ns demo
  "REPL scratch pad for running and testing Dexter interactively."
  (:require [babashka.fs :as fs]
            [net.lewisship.cli-tools :as cli]
            [clj-reload.core :refer [reload]]
            [net.lewisship.dex.deps :as deps]
            [net.lewisship.dex.deps-reader :as deps-reader]
            [net.lewisship.dex.maven-reader :as maven-reader]
            [net.lewisship.dex.npm-reader :as npm-reader]
            [net.lewisship.dex.service :as service]))

;; Holds the current dependency data for REPL convenience.
;; Load data into this atom, then call start!.
(defonce *dependency-data (atom nil))

(defn- start!
  "Starts the service with the current dependency data."
  []
  (service/start! {:dependency-data @*dependency-data}))

(comment

  ;; --- Running from the CLI entry point ---

  (cli/set-prevent-exit! true)

  ;; --- Loading data manually ---

  ;; Load from pre-built test data
  (reset! *dependency-data (deps/load-dependency-data "test-resources/dex/project-deps.edn"))

  ;; Or resolve live from a deps.edn (this project as an example)
  (reset! *dependency-data
          (deps-reader/read-deps (fs/file "deps.edn") {:aliases ["dev" "test"]}))

  ;; A Polylith project: many :local/root dependencies, whose "versions" are paths
  ;; (https://github.com/seancorfield/usermanager-example, on the polylith branch,
  ;; cloned to ~/workspaces/github)
  (reset! *dependency-data
          (deps-reader/read-deps
           (fs/file "../../github/usermanager-example/projects/usermanager/deps.edn") nil))

  (reset! *dependency-data
          (maven-reader/read-deps (fs/file "../spring-petclinic/pom.xml") nil))

  ;; An npm project, read from its package-lock.json. The test fixture has duplicated
  ;; packages (lodash@3.10.1 and lodash@4.17.21, semver@6.3.1 and semver@7.5.4), a scoped
  ;; package, and a cycle; it has no node_modules, so there are no sizes.
  (reset! *dependency-data
          (npm-reader/read-deps (fs/file "test-resources/dex/npm/package.json")
                                {:aliases ["dev" "peer"]}))

  ;; Or this project's own (UI-only) package.json, which has node_modules installed
  (reset! *dependency-data
          (npm-reader/read-deps (fs/file "package.json") {:aliases ["dev"]}))

  (reset! *dependency-data
          (npm-reader/read-deps (fs/file "../../dialog/dialog-ide/package.json") {:aliases ["dev"]}))


  ;; --- Server lifecycle ---

  (start!)

  (do
    (reload)
    (service/stop!)
    (start!))

  ;;
  )
