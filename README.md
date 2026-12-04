# Dexter — Dependency Explorer

Dexter is an interactive, browser-based tool for visualizing and exploring the artifact dependency graph of JVM and Node (npm) projects.

Even trivial projects accumulate dozens—sometimes hundreds—of transitive dependencies, making it impossible to produce a meaningful static graph or to easily diagnose version conflicts buried deep in the tree. Dexter addresses this by letting you navigate the dependency hierarchy interactively: select any artifact to see what depends on it (dependants) and what it depends on (dependencies), with version mismatches highlighted at a glance.

![Overview](docs/images/overview.png)

Mousing over a dependency arrow expands it and, for non-exact matches, displays the requested version.

## Features

- **Three-column explorer** — select an artifact to see its dependants (left), the artifact itself (center), and its dependencies (right)
- **Multiple tabs** — open independent views into different parts of the dependency tree; each tab has its own navigation history
- **Version mismatch detection** — arrows and box borders are color-coded by compatibility: black (exact match), green (compatible), red (incompatible), yellow (unknown/git SHA)
- **Properties panel** — always-visible sidebar showing artifact details, Maven metadata, and dependency/dependant breakdowns by version compatibility
- **Keyboard navigation** — `⌘F`/`Ctrl+F` to search, `⌘H`/`Ctrl+H` home, `⌘B`/`Ctrl+B` back, `⌘1`/`⌘2`/`⌘3` to browse compatible/incompatible/unknown dependencies
- **Animated transitions** — boxes animate smoothly when navigating; arrows fade out and redraw
- **Dynamic layout** — columns resize automatically to fill the viewport
- **Scrolling columns** — long lists of dependants or dependencies scroll natively (mouse wheel, trackpad, touch, or scrollbar); a count label shows how many there are, and arrows are drawn for the artifacts currently in view

## Supported Build Tools

| Build Tool | Status |
|---|---|
| **tools.deps** (`deps.edn`) | ✅ Supported |
| **Babashka** (`bb.edn`) | ✅ Supported |
| **Leiningen** (`project.clj`) | ✅ Supported |
| **Maven** (`pom.xml`) | ✅ Supported |
| **Gradle** (`build.gradle`, `build.gradle.kts`) | ✅ Supported |
| **npm** (`package.json`) | ✅ Supported |

For Gradle, Dexter runs the project's Gradle wrapper (`gradlew`, found in the project directory or any parent
directory, so a subproject of a multi-project build can be explored from its own directory), or `gradle` on the
`PATH` if there is no wrapper, with an init script that dumps the resolved `runtimeClasspath`. Use `-a` to name a different configuration, such as `testRuntimeClasspath`.
The JDK running Gradle must be one that the project's version of Gradle supports.

Bills of materials (BOMs) and other platforms, such as `spring-modulith-bom`, are shown as artifacts, though they
contribute no code (and so have no size). They are part of the resolved graph, and they are relevant because they
can determine the versions of other artifacts.

### npm

For npm, Dexter reads the `package-lock.json` next to the `package.json` (lockfile version 2 or 3, as written by
npm 7 or later; create one with `npm install --package-lock-only`). It does not run `npm`, and works whether or not
`npm install` has been run, though package sizes and descriptions are only available when `node_modules` is present.
`package.json` is checked last, so a Clojure or Java project that also has a `package.json` (for tooling) is still
read as a Clojure or Java project; use `-f` to choose the `package.json`.

npm can install several versions of one package. Each dependency is resolved the way Node would resolve it (the
nearest `node_modules` directory, working outward), so each installed version is its own artifact. A package
installed at only one version is shown by its name (`lodash`); when several versions are installed each is shown with
its version (`lodash@3.10.1`, `lodash@4.17.21`), so you can see which packages depend on which copy.

Dependencies request a semver range (`^4.17.0`) rather than a version, and the arrow shows that range. An arrow is
black when the installed version satisfies the range, and red when it does not (as can happen with overrides).
Ranges that aren't semver (git URLs, `file:` paths, tags like `latest`) are yellow.

Use `-a dev` to include the project's `devDependencies` and `-a peer` to include its `peerDependencies`. (Peer
dependencies of installed packages are always included, as npm installs them.) Optional dependencies that were not
installed on this platform are not shown. yarn, pnpm, and npm workspaces are not supported.

## Installation

### Homebrew (OS X)

Install with `brew install hlship/brew/dexter`.

### Windows (Scoop)

Install with [Scoop](https://scoop.sh/):

```
scoop bucket add java
scoop install java/temurin-lts-jdk
scoop bucket add hlship https://github.com/hlship/scoop-bucket
scoop install dexter
```

### Linux

Download Dexter from [GitHub Releases](https://github.com/hlship/dexter/releases)
and unpack the distribution, which includes launcher scripts (`dexter` for
macOS/Linux, `dexter.cmd` for Windows) and the JAR file containing the code.

Copy the files to a directory on your `PATH`. On macOS/Linux you can alternatively
create a symlink for the `dexter` script (it will follow symlinks to find the JAR).

## Usage


The `dexter` command auto-detects the project type, resolves the full transitive dependency graph, starts a local web server, and opens a browser.

### Options

```
  -p, --port NUMBER   Port for the web server (default: random free port)
  -f, --file PATH     Path to a dependency file (default: current directory)
  -a, --alias NAME    Add a build alias/profile (repeatable)
  --no-open           Don't automatically open a browser
```

### Examples

```bash
# Explore the current project
dexter

# Explore a specific project with dev dependencies included
dexter -f /path/to/project -a dev

# Babashka project (bb.edn has no aliases, so -a is ignored)
dexter -f /path/to/bb.edn

# Leiningen project with dev and test profiles
dexter -f /path/to/project.clj -a dev -a test

# Maven project with a specific profile
dexter -f /path/to/pom.xml -a development

# Gradle project (or subproject), resolving the test runtime classpath
dexter -f /path/to/build.gradle.kts -a testRuntimeClasspath

# npm project, including its devDependencies
dexter -f /path/to/package.json -a dev

# Use a specific port, don't open browser
dexter -p 8080 -O
```

## Understanding the Display

### Columns

| Left | Center | Right |
|---|---|---|
| **Dependants** — artifacts that depend on the selected artifact | **Selected** — the artifact being examined | **Dependencies** — artifacts the selected artifact depends on |

Click any artifact to make it the new selection. The display animates to show its dependants and dependencies.

### Properties Panel

The properties panel is always visible on the right side of the display, showing detailed information about the selected artifact: Maven coordinates, version, size and footprint, description, licenses, and links.
It also breaks down the artifact's dependencies and dependants by version-match category.

The exact information displayed will vary depending on what information is available in the Maven POM file for
the dependency (if it even exists). POM files are found in the local Maven repository (`~/.m2`) or in Gradle's
module cache (under `GRADLE_USER_HOME`, default `~/.gradle`).

Only the artifact's own POM is read; parent POMs are not consulted. Information a POM inherits from its parent
(commonly the license, and sometimes the description or URL) is not shown.

## Search 

### Tabs

Dexter supports multiple tabs, each providing an independent view into the dependency tree.

![Tabs](docs/images/tabs.png)

- The **ROOT tab** is always present and cannot be closed; it shows the full project dependency tree
- Use the button in the property panel to open a new tab rooted in that dependency
- Each tab maintains its own **navigation history** — the Home and Back buttons apply to the current tab
- Tabs that are no longer needed can be closed with the **× button**; closing a tab switches to the most recently viewed tab
- When many tabs are open, they scroll horizontally (but the root tab stays pinned to the left side)

### Arrow Colors

Arrows represent dependency relationships. Their color indicates whether the version requested by the parent matches the version actually resolved:

| Color       | Meaning                                                       |
|-------------|---------------------------------------------------------------|
| **Black**   | Exact match — requested version equals resolved version (npm: resolved version satisfies the requested range) |
| **Green**   | Compatible — same major version (or same major.minor for 0.x) |
| **Red**     | Incompatible — different major version (npm: resolved version does not satisfy the requested range) |
| **Yellow**  | Unparseable version, or a Git coordinate, or a local root     |

Hover over any arrow to highlight it and see the requested version.

### Box Annotations

The right border of each dependency provides information on that artifact's dependencies:

- **Wide colored right border** — the artifact has a dependency with a version mismatch (color reflects the worst mismatch)
- **Wide grey right border** — the artifact is a leaf node (no further dependencies)

### Size Bars

Each artifact box has a small bar along its bottom edge showing how much space the artifact takes on the classpath:

- The **dark bar** is the size of the artifact itself (its JAR, or for a git or local dependency, its classpath directories)
- The **light bar** is the artifact's *footprint*: its own size plus that of every dependency it pulls in, transitively, each counted once

All bars share one scale, the largest footprint in the project (normally the project itself), so they can be compared from artifact to artifact and as you navigate. Hover over a bar for the exact sizes.
The properties panel shows the same sizes, with the same bar; the "with dependencies" size is omitted for an artifact that has no visible dependencies, since it would just repeat the artifact's own size.

For the project itself (the root), the size is the total size of the project's own directories on the classpath
(for example, its source and resource paths), and the footprint is the size of the entire classpath.
Footprints count only the artifacts that are currently displayed. Hidden libraries, and anything reachable only through them, are left out.
In particular, `org.clojure/clojure` is hidden by default, so by default footprints don't include the size of Clojure itself.
Turn on **View Hidden** in the settings menu and the footprints (and the scale of every bar) grow to include Clojure and any other hidden libraries.
Hiding or showing an individual library with the Hide/Show button changes footprints the same way.

Sizes for Leiningen and Maven projects come from the JARs in the local Maven repository (`~/.m2`); for Gradle projects
they come from the files Gradle resolved for each artifact; for npm projects they come from each package's directory
in `node_modules` (not counting packages nested inside it, which are separate artifacts).

### Dependency Status Popups

The footer bar displays summary counts of compatible, incompatible, and unknown dependency relationships. Click any count (or use `⌘1`/`⌘2`/`⌘3`) to open a popup listing all artifacts in that category:

![Deps](docs/images/compatible-deps.png)

- **Filter** — type to narrow the list (appears when there are more than eight items)
- **Navigate** — click an artifact or press `Enter` to navigate to it
- **Keyboard** — `↑`/`↓` arrow keys and `Tab` cycle through the list; `Home`/`End` jump to the first/last item; `Escape` closes the popup

An artifact may appear in more than one category if different dependants request it with different version compatibility outcomes.

## Development

### Prerequisites

- Clojure CLI
- [Tailwind CSS CLI](https://tailwindcss.com/blog/standalone-cli) (for CSS rebuilds)
- [Babashka](https://babashka.org/) (for task runner)

### Running in Development

```bash
# Terminal 1: Tailwind CSS watcher
bb tailwind

# Terminal 2: Clojure REPL
clojure -M:dev
```

From the REPL:

```clojure
;; Load a deps.edn project
(require '[net.lewisship.dex.deps-reader :as deps-reader])
(def dependency-data
  (deps-reader/read-deps "deps.edn" {:aliases [:dev :test]}))

;; Start the server
(require '[net.lewisship.dex.service :as service])
(service/start! {:dependency-data dependency-data})

;; Stop
(service/stop!)
```

### Tests

```bash
bb test
```

## License

Copyright © Howard Lewis Ship

Distributed under the Apache Software License 2.0.
