# DEX — Dependency Explorer

## Workflow Rules

- **Never commit without explicit approval.** After making changes, describe what was done and let the user verify before committing. Only commit when the user says "commit".

Interactive browser-based tool for exploring JVM and Node dependency graphs. Resolves dependencies from `deps.edn` or `bb.edn` (via tools.deps), `pom.xml` (via Maven), `project.clj` (via leiningen-core APIs), `build.gradle[.kts]` (via Gradle), or `package.json` (via `package-lock.json`), then renders a three-column graph with navigable artifact boxes and SVG connection arrows.

## Architecture

**Server (Clojure):** Hyper framework (`dynamic-alpha/hyper`) provides server-side rendering with live updates via SSE. Datastar on the client handles DOM morphing and reactivity via `data-*` attributes.

**Client (JS):** A single ES module (`resources/public/js/main.js`) with three Datastar `attribute` plugins: `data-draw-arrows` (SVG arrows, FLIP animation, and column scroll memory), `data-arrow-nav` (arrow-key navigation for focusable lists), and `data-accel` (keyboard shortcuts). Also includes a `datastar-fetch` event listener for server disconnect detection (see below).

**CSS:** Tailwind CSS v4 — source at `public/style.css`, built via `bb tailwind` into `generated-resources/public/style.css`.

## Namespace Guide

| Namespace | Role |
|---|---|
| `dex.deps` | Core data model — `build-db` indexes artifacts with labels, dependants, and label search index |
| `dex.size` | Measures classpath entries (`path-size`, `paths-size`, `directory-size`) and formats sizes |
| `dex.deps-reader` | Reads `deps.edn` via `tools.deps`, walks trace tree to produce flat artifact map; `read-bb-deps` reads Babashka `bb.edn` the same way (no aliases) |
| `dex.lein-reader` | Reads `project.clj` via leiningen-core APIs, resolves per-artifact deps via Aether |
| `dex.maven-reader` | Reads `pom.xml` by running `mvn dependency:tree` as a subprocess and parsing the text tree output |
| `dex.gradle-reader` | Reads a Gradle project by running its `gradlew` (found in the project dir or an ancestor, else `gradle` on PATH) with `resources/dex/gradle-init.gradle`, which writes the resolved `runtimeClasspath` graph (requested versions, project deps, file sizes) as EDN; `-a` names a different configuration; BOMs/platforms are deliberately kept as (size-less) artifacts since they can influence other versions |
| `dex.npm-reader` | Reads `package.json` by parsing the sibling `package-lock.json` (v2/v3; no `npm` subprocess). Resolves each dependency the way Node does (nearest enclosing `node_modules`), so one package may be installed at several versions: such a package gets a key per version (`lodash@3.10.1`, `lodash@4.17.21`; a single version is just `lodash`), while `:version` stays the plain version. Edge `:version`s are the requested semver ranges. Adds optional `:link` (`{:title :label :url}`, shown in the properties panel) and `:metadata` (`{:description :url :licenses}`) to artifacts; `-a dev`/`-a peer` add the project's devDependencies/peerDependencies. Sizes/descriptions come from `node_modules` when present. Note: symbols containing `@` can't be written as Clojure literals (`@` terminates a token), so build them with `symbol` |
| `dex.semver` | npm semver ranges (`satisfies?`, `range-spec?`); used by `layout/version-match` so a resolved version satisfying a requested range is `:exact` and one that doesn't is `:incompatible`. Plain versions (Maven etc.) are never treated as ranges |
| `dex.layout` | Computes three-column layout (every box; the side columns scroll natively), connection graph, version match colors, box annotations |
| `dex.views` | Hiccup rendering — toolbar, columns, boxes, search, arrow connection JSON |
| `dex.service` | HTTP lifecycle — routes, Hyper handler, `start!`/`stop!`; db passed as option, seeded into Hyper app-state |
| `dex.main` | CLI entry point — auto-detects project type, resolves deps, launches server + browser |

## Key Data Structures

**Artifact map** (input to `deps/build-db`):
```clojure
{artifact-key -> {:version string, :label string?, :size bytes?, :deps {artifact-key -> {:version string}}}}
```
Special key `'ROOT` represents the project itself. For a `:local/root` dependency (e.g. in a Polylith project), `:version` is its path, relative to the project directory when that is shorter than the absolute path (`deps-reader/display-path`), so box version lines can be long; `render-box` truncates them with the full text as a tooltip. `:size` is the artifact's size on disk in bytes (readers add it when known): from the tools.deps basis classpath for `deps.edn`/`bb.edn`, from the JAR in `~/.m2` for Leiningen and Maven, from the files Gradle resolved for Gradle. (The properties panel's description, licenses and JAR size come from `dex.pom`, which finds the POM in `~/.m2`, then in Gradle's cache under `GRADLE_USER_HOME`; only the artifact's own POM is read, so values inherited from a parent POM, typically the license, are not shown.) For `ROOT` it is the total size of the project's own classpath directories.

**Database** (output of `deps/build-db`):
```clojure
{:artifacts  {key -> {:version :label :deps ...}}  ; :label guaranteed on all
 :dependants {key -> [{:from key :requested-version v}]}
 :by-label   {lowercase-label -> key}              ; search index
 :footprints {key -> bytes}                         ; own size + all transitive deps, each once; {} if no sizes
 :max-footprint bytes}                              ; scale for size bars
```

**View cursor** (Hyper tab-cursor `:view`) — supports multiple UI tabs, each with independent navigation:
```clojure
{:tabs        [{:id 0 :root 'ROOT :label "Project Root"} ...]  ; tab definitions
 :active-tab  0                                                  ; id of selected tab
 :next-id     1                                                  ; counter for new tab ids
 :tab-history [0 ...]                                            ; tab ids ordered by recency (most recent last)
 :views       {0 {:selected 'ROOT                               ; per-tab view state
                   :hidden-libs #{...}                           ; per-tab hidden artifacts
                   :show-hidden? false                           ; per-tab View Hidden toggle
                   :nav-history [{:selected key} ...]}}
 :footer-popup nil}                                              ; :compatible, :incompatible, :unknown, or nil
```

**Main content layout:**
```
h-screen flex-col
├── toolbar
├── flex-1 min-h-0 flex              ← content wrapper (horizontal flex)
│   ├── #dep-viewer (flex-1 min-w-0) ← graph area, takes remaining width
│   └── properties panel (w-80 shrink-0) ← fixed 320px sidebar
├── footer
└── disconnect modal
```

**Layout** (output of `layout/compute-layout`):
```clojure
{:selected-box box-descriptor
 :left  {:boxes [...] :total n}  ; every dependant (the column scrolls natively)
 :right {:boxes [...] :total n}  ; every dependency
 :connections [{:from :to :from-id :to-id :color :connection-type ...}]}
```

## Conventions

- **Size bars:** `render-size-bar` in `dex.views` draws a two-tone bar (dark = own `:size`, light = footprint) at the bottom of each box and in the properties panel, scaled against `:max-footprint`. Footprints are computed by `build-db` from the *filtered* data (via `deps/filter-db`), so hidden libs (including `org.clojure/clojure`, hidden by default) and anything reachable only through them are excluded; View Hidden or the per-artifact Hide/Show rebuilds the db and the footprints change accordingly. `:max-footprint` (the bar scale) changes with them. Boxes carry `:size`, `:footprint` and `:max-footprint` from `layout/artifact-box`. The bar is omitted when the data has no sizes (e.g. cached EDN).
- **Data flow:** The raw dependency data (from a reader) is passed to `service/start!` as `:dependency-data`, seeded into Hyper's app-state atom, and extracted in `home-page` via `(:dependency-data @(:hyper/app-state req))`. The per-tab db is *derived* during render by the memoized `visible-db` from the tab's `:hidden-libs` and `:show-hidden?`; it is not stored in the view cursor. Views receive db as a parameter — they never access a global atom.
- **Render purity:** Hyper's render guard warns (`:hyper.warn/effect-in-render`) on cursor `swap!`/`reset!` during render, so `home-page` and the `render-*` functions must not write state. Effects belong in `h/action` bodies. `update-visibility!` (used by the View Hidden toggle and Hide/Show button) changes visibility and falls back to the most recent visible artifact in one action.
- **Tabs:** Multiple UI tabs allow independent views into the dependency tree. The ROOT tab (id 0) can't be closed. `open-tab!` creates a new tab rooted at an artifact; `close-tab!` removes one and selects the most recently viewed; `select-tab!` switches between tabs. Artifact boxes show a ⊕ icon to open a new tab unless the artifact already has one. `tab-root-set` returns the set of artifact keys that have tabs.
- **Navigation:** All artifact selection changes (box clicks, search, home) go through `navigate!` which pushes current state onto the active tab's `:nav-history` before switching. `navigate-back!` pops the stack and restores `{:selected}` (column scroll positions are remembered by the browser). The home button navigates to the root artifact of the current tab (via `active-tab-root`), not necessarily `'ROOT`.
- **Column scrolling:** The side columns hold *every* box and scroll natively (`overflow-y-auto`), so there is no windowing, paging or `max-visible`. The left column's scrollbar is on its outer edge (`direction: rtl` on the scroller, `ltr` on the content); both scrollers extend outward past the 280px column by `--sbw` (the measured scrollbar width, published by `main.js`; 0 for overlay scrollbars) plus `scrollbar-clearance` (36px, room for the arrows that bow outward from boxes in the same column), so boxes match the selected box's width and the scrollbars are never drawn over by arrows. `#dep-viewer` has matching horizontal padding, and the gaps between the three columns are shrinkable spacers (120px down to 40px) rather than a fixed `gap`, so the layout still fits down to roughly a 1340px-wide window (320px of which is the properties panel); narrower than that the outer scrollbars clip. Short columns stay centered (`min-h-full` + `justify-center`). Columns with more than `long-list-threshold` boxes show a count label. Each scroller has `data-scroll-key` (tab, selection, side): `main.js` remembers each key's scroll position, so Back restores it and a new selection starts at the top. Arrows are drawn only between boxes whose centers are inside their column's visible area, and are redrawn on scroll; FLIP animation only covers boxes on screen. Note the scroll listener is registered once on `document` (not from a plugin's `apply`, whose cleanup would remove an identical re-added listener).
- **Rendering:** Hiccup vectors with Tailwind utility classes. Use `h/action` for server-side actions triggered by Datastar `data-on:*` attributes.
- **Client params:** `$value`, `$key`, `$form-data` etc. are Hyper client params that extract DOM values client-side and send them to the server action. They appear as unresolvable symbols in the editor — this is expected. Custom params can be defined via the `hyper.client-params/client-param` multimethod (none are currently needed).
- **Action `:when` guards:** `(h/action {:when "js-expr"} ...)` emits a client-side guard that skips the `@post()` when the JS expression is falsy. Useful for key filtering, but note that the guard only gates the POST — any code appended via `str` after the action will still execute unconditionally. When `preventDefault()` or other side-effects must share the same guard, use an explicit JS `if` block wrapping both the action and side-effects.
- **Signals:** Hyper supports `signal` and `local-signal` for reactive Datastar signals with two-way binding. Not yet used in Dexter but available for future UI state management.
- **Idiomorph caveat:** Datastar's DOM morpher preserves focused input values. Use `el.value = ''; el.blur()` appended to action expressions when inputs need clearing.
- **SVG arrows:** Drawn client-side via `data-draw-arrows` plugin. Its value is JSON `{tab, selected, connections}` built by `connections->json` (connections include version-match info). Datastar applies the attribute (running the plugin: redraw arrows, FLIP animation, scroll restore) only when its *value* changes, and two views can have identical connections but different layouts, so `tab` and `selected` are included purely to make the value change with every navigation or tab switch (issue #25). Keep them in the payload.
- **FLIP animation:** Box transitions use the Web Animations API. The `data-draw-arrows` plugin's `apply()` callback serves as the morph signal — no MutationObserver needed. Moved boxes are animated as *copies* in an overlay layer, not as the real boxes: the side columns are scrollers, which clip, so a real box sliding from the center into a side column would be clipped until it arrived. The layer is a `position: fixed` child of `<body>`, sized to `#dep-viewer` and clipped to it, containing the copies (ids and `data-*` attributes stripped so Datastar ignores them and ids stay unique) and a `<style>` rule (`body:has(> .flip-layer) #dep-viewer [id^="box-"] { opacity: 0 }`) hiding the real boxes for as long as the layer exists. It must live outside `#hyper-app` and use a CSS rule rather than inline styles because the server often sends a second render within milliseconds of the first, and Datastar's morph removes nodes that aren't in the server's markup (`data-ignore-morph` does not protect such nodes) and resets attributes that aren't either; a layer inside the morphed tree was removed ~20ms in, so the first click after load jumped instead of animating. Opacity (not visibility) is used so boxes stay clickable during the animation.
- **Version compatibility:** Classified by `layout/version-match` using `version-clj`: exact (black), compatible (green), incompatible (red), unknown/git-sha (yellow).
- **Footer category popups:** The footer's colored indicators (compatible/incompatible/unknown) are clickable. Clicking one sets `:footer-popup` in the view cursor, which triggers a server-rendered DaisyUI modal listing all artifacts in that category (via `layout/artifacts-by-match`). The popup includes a search/filter field (when >8 items), scrollable list, and closes on backdrop click, ✕ button, or Escape key. Clicking an artifact navigates to it and closes the popup. Both `summary-stats` and `artifacts-by-match` accept `hidden-libs` and count unique artifacts (not dependency edges) so footer numbers match popup counts.
- **Properties panel:** Always visible as a fixed-width sidebar (320px) on the right side of the content area. The dep-viewer and properties panel sit side by side in a flex container — the dep-viewer gets `flex-1 min-w-0` and the panel gets `w-80 shrink-0`. This ensures the graph centers within the available space, not the full viewport.
- **Unresolved dependencies:** `build-db` filters out dependency edges whose target is not in the raw data (version-evicted transitive dependencies that appear in the trace tree but were never resolved). This prevents phantom artifacts from appearing in counts or navigation.
- **Server disconnect modal:** A DaisyUI modal (`#disconnect-modal` inside `#modal-container`) is rendered hidden in the page by `home-page`. The container has `data-ignore-morph` so Datastar's DOM morph won't revert JS changes. Client-side JS listens for `datastar-fetch` custom events; on `"retrying"` or `"retries-failed"` it adds `modal-open` to show "You may close this window now." When the server exits cleanly, Hyper's event stream just ends and Datastar reports only `"finished"` for `<body>` (no retry), so `"finished"` on `<body>` triggers a probe (`HEAD /favicon.svg`, repeated a few times because the stream closes slightly before the listening socket); if the server is unreachable, the modal is shown. A healthy server answers the probe, so benign stream restarts show nothing.
- **Modal suppression:** The `data-accel` plugin checks `.modal.modal-open` to suppress keyboard shortcuts when any modal is visible (both server-rendered popups and client-side modals).

## Running

```bash
# REPL (dev) — see dev/demo.clj for load + start examples
clojure -M:dev

# CLI
clojure -M:run           # auto-detects deps.edn in current dir
clojure -M:run -f /path/to/project.clj -a dev

# Tailwind (separate terminal)
bb tailwind

# Tests
bb test
```

**REPL workflow:** Load dependency data into the local `*dependency-data` atom in `demo.clj`, then call `(service/start! {:dependency-data @*dependency-data})`. The dependency data is seeded into Hyper's app-state and flows to views via the request — views never access a global atom directly.

## Keyboard Shortcuts

- **⌘F** / **Ctrl+F** — Focus artifact search field
- **⌘H** / **Ctrl+H** — Navigate to root node
- **⌘B** / **Ctrl+B** — Navigate back (undo last navigation)
- **⌘1** / **Ctrl+1** — Open compatible dependencies popup
- **⌘2** / **Ctrl+2** — Open incompatible dependencies popup
- **⌘3** / **Ctrl+3** — Open unknown dependencies popup
- **Escape** — Close open popup
- **Enter** (in popup filter) — Navigate to first matching artifact

## Future Work

### Leiningen plugin for dependency collection

The current lein-reader uses leiningen-core APIs in-process (project/read, classpath/get-dependencies) and performs per-artifact Aether resolution to discover immediate children (since Aether's hierarchy tree prunes already-resolved subtrees). This works but has two drawbacks:

1. **Per-artifact resolution is slow** — each of the N resolved artifacts requires a separate Aether call.
2. **Plugin/middleware compatibility** — leiningen-core's `project/read` calls `init-project` which loads plugins and applies middleware (e.g., `managed-dependencies`, `plug-n-play`). This works for most projects but can fail when plugins require private Maven repos or have classloader assumptions that don't hold when leiningen-core runs embedded in a different host application.

A more robust approach: create a small **Leiningen plugin** (a jar on the classpath or injected via `:plugins`) that dex launches as a subprocess via `lein`. The plugin would:

1. Run inside a normal `lein` invocation, so all project middleware (managed-dependencies, etc.) has already been applied to the project map.
2. Use the vizdeps approach: call `classpath/get-dependencies` for the whole project to get the resolved version map, then call it per-artifact to discover each artifact's true immediate children.
3. Write the flat artifact map as EDN to stdout (or a temp file).

Dex would then launch `lein run-plugin` (or similar) as a subprocess, read the EDN output, and pass it to `deps/build-db` as usual. This cleanly separates Leiningen's classloader world from dex's, and guarantees that all plugins and middleware run in their expected environment.
