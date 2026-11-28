---
name: screenshots
description: Regenerate the README screenshots (docs/images/overview.png, tabs.png, compatible-deps.png) from the running dexter UI.
---

# Screenshots Skill for Dexter

This skill regenerates the three screenshots shown in `README.md` so they match the current UI:

| File | Shows |
|---|---|
| `docs/images/overview.png` | `ring/ring-core` selected: three columns, size bars, the properties panel (full page) |
| `docs/images/tabs.png` | Three tabs (`dexter`, `dynamic-alpha/hyper`, `ring/ring-core` active), cropped to the graph |
| `docs/images/compatible-deps.png` | The "Compatible Dependencies" popup with its filter field focused, cropped to the dialog |

The capture script, `screenshots.mjs` (next to this file), drives headless Chrome with Puppeteer against a
running dexter, at 2x resolution. The screenshots are of the page only: there is no browser window frame (tab
strip, address bar, shadow), which a headless capture can't produce.

## Prerequisites

- Chrome (`/Applications/Google Chrome.app` on macOS; set the `CHROME` environment variable to use another path)
- `node` and `npm`
- Dexter serving **its own project's dependencies with the `dev` and `test` aliases**. That is where
  `ring/ring-core` and its neighbors come from; the script checks for it and fails if it isn't there.

## Conventions

- **Run git commands one at a time**, never in parallel (they race on `.git/index.lock`).
- Do not commit or push without the user's approval. Commit messages are concise conventional commits;
  the usual one is `docs: update README screenshots`.
- Do not leave temporary files behind: do the capture in a scratch directory and remove it afterwards.

## Steps

### 1. Serve dexter's own data

Work from the repository root. Follow the usual rule of connecting to a running REPL before starting
your own: look for `.nrepl-port`, and if no REPL is running, ask the user to start one.

In the REPL, reload the code (so the screenshots show the code on disk), then restart the service with this
project's data. This replaces whatever dependency data the REPL had loaded, so mention that to the user.

```clojure
(require 'clj-reload.core 'demo 'net.lewisship.dex.service 'net.lewisship.dex.deps-reader)
(clj-reload.core/reload)
(try (net.lewisship.dex.service/stop!) (catch Throwable _))   ; stopping may log a harmless Jetty error
(reset! demo/*dependency-data
        (net.lewisship.dex.deps-reader/read-deps (babashka.fs/file "deps.edn") {:aliases ["dev" "test"]}))
(net.lewisship.dex.service/start! {:dependency-data @demo/*dependency-data})   ; port 10240
```

Without a REPL, the CLI works too (run it as a background job, and kill it when done):

```bash
clojure -M:run -a dev -a test --no-open -p 10240
```

Check that it answers: `curl -s -o /dev/null -w "%{http_code}\n" localhost:10240/` should print `200`.

### 2. Capture

```bash
D=$(mktemp -d /tmp/dexter-shots.XXXXXX)
cd "$D"
npm init -y >/dev/null && npm install puppeteer-core
cp <repo>/.eca/skills/screenshots/screenshots.mjs .
mkdir out
node screenshots.mjs http://localhost:10240/ out
```

(`<repo>` is the dexter repository root.) The script prints nothing on success and exits non-zero, with a
message, if the page isn't in the expected state, e.g. `ring/ring-core` is not selected, or there aren't
three tabs.

### 3. Review

Look at every image before replacing anything. The image viewer rejects images over 2000px on a side, and
`overview.png` is 2800 wide, so make smaller copies to view:

```bash
sips -Z 1900 out/overview.png --out out/overview_small.png
```

Check that:
- `overview.png` shows `ring/ring-core` with its dependants on the left and dependencies on the right, size
  bars along the bottom of every box, and Size (own size and "with dependencies") in the properties panel
- `tabs.png` has three tabs with `ring/ring-core` active, and the graph is fully visible (not cut off)
- `compatible-deps.png` shows the whole dialog, its title and count badge, and the focused filter field
- None of them shows an error, the "You may close this window now" dialog, or a half-finished animation

### 4. Install

```bash
cp out/overview.png out/tabs.png out/compatible-deps.png <repo>/docs/images/
rm -rf "$D"
```

Then `git status` in the repository. The capture is deterministic: with the same UI and data, regenerating
produces byte-identical files, so **no changes showing in `git status` means the screenshots were already
current**. Show the user what changed (and the image sizes, a few hundred KB each is normal) and ask before
committing.

## When the UI changes

The script contains the things that depend on the layout: the 1400x900 viewport, the properties panel width
(320px, used to crop `tabs.png` to the graph), and the 60px margin around the popup. If a screenshot is
cropped wrongly, adjust those constants. To add a screenshot, add a capture block to `screenshots.mjs` and
reference the new file from `README.md`; keep the data and artifact choices in the script, not in this file.
