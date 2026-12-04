# 0.1 -- UNRELEASED

- Node (npm) projects are supported: Dexter reads the `package-lock.json` next to a `package.json`
  (lockfile version 2 or 3). A package installed at several versions appears once per version
  (`lodash@3.10.1`, `lodash@4.17.21`), and arrows show the requested semver range: black when the
  installed version satisfies it, red when it does not. `-a dev` and `-a peer` add the project's
  devDependencies and peerDependencies

# 0.1-beta-5 -- 2 Dec 2026

- Gradle projects (`build.gradle` / `build.gradle.kts`) are supported, by running the project's
  Gradle wrapper (or `gradle` on the `PATH`, if there is no wrapper) with an init script that
  dumps the resolved dependency graph

- The properties panel finds POM metadata (description, licenses, JAR size) in Gradle's module
  cache as well as in `~/.m2`

# 0.1-beta-4 -- 1 Dec 2026

- The `dexter` startup scripts check the Java version: JDK 21 or newer is required (because of
  Hyper's use of virtual threads); on JDK 19 or 20 `--enable-preview` is added automatically, and
  older JDKs abort with a clear message (#29)

- Fixed arrows not being redrawn (and boxes not animating) when navigating between views
  whose connections are identical, such as a project with a single dependency (#25)

- Dependencies on a local project (`:local/root`) show their path relative to the project
  directory (such as `../../components/api`) in place of a version, instead of the absolute
  path, and a long version or path is clipped to the artifact box (the full text is in a
  tooltip, and wraps in the properties panel) instead of overflowing it (#20)

# 0.1-beta-3 -- 27 Nov 2026

- The dependants and dependencies columns now scroll natively instead of one artifact
  per click, so very long lists are practical; the "N more" indicators are gone.
  Scroll positions are remembered per selection, so Back restores them

- Artifact boxes show a size bar: the artifact's own size and its footprint (itself plus all
  transitive dependencies); the properties panel shows the same sizes.
  Footprints count only visible artifacts; showing hidden dependencies (including `org.clojure/clojure`) grows them

- Added support for Babashka `bb.edn` files

- Bumped dependencies; adapted to Hyper's new `:datastar-url` option

- The "You may close this window now" dialog appears as soon as the server stops,
  rather than only after the next click in the browser

# 0.1-beta-2 -- 19 May 2026

- Added floating action button (FAB) settings menu with toggles for fading
  exact connections and viewing hidden libraries

- Added per-tab Hide/Show button in the properties panel to customize
  which libraries are hidden

- Bumped dependencies

- Fixed Scoop manifest to use `suggest` instead of `depends` for Java,
  since Scoop can't resolve cross-bucket dependencies

- Added manual GitHub Actions workflow to smoke test the Windows Scoop install

# 0.1-beta-1 -- 7 May 2026

- Properties panel is now always visible as a fixed-width sidebar

- Footer version-match counts now show unique artifacts (matching the popup)
  and exclude hidden libraries

- Unresolved transitive dependencies are filtered out when building the
  dependency database

- `bb lint` task no longer produces a noisy stack trace on lint failures

- Added Windows support with `.cmd` launcher and Scoop distribution
