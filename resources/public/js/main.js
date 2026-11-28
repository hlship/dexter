// DEX Frontend Code
import { attribute } from "./datastar.js";

const SVG_NS = "http://www.w3.org/2000/svg";



// Creates <defs> with a single arrowhead marker and minimal SVG styles.
// The marker uses fill="context-stroke" so the arrowhead automatically
// inherits the stroke color of whichever path element references it —
// no per-color marker duplication needed.
function ensureArrowDefs(svg) {
  if (svg.querySelector("#arrowhead")) return;

  // Minimal SVG styles — just pointer-events for arrow interactivity
  const style = document.createElementNS(SVG_NS, "style");
  style.textContent = `
    .arrow-group { pointer-events: visibleStroke; cursor: default; }
    .arrow-hit { pointer-events: stroke; }
  `;
  svg.appendChild(style);

  const defs = document.createElementNS(SVG_NS, "defs");
  const marker = document.createElementNS(SVG_NS, "marker");
  marker.setAttribute("id", "arrowhead");
  marker.setAttribute("markerWidth", "8");
  marker.setAttribute("markerHeight", "6");
  marker.setAttribute("refX", "8");
  marker.setAttribute("refY", "3");
  marker.setAttribute("orient", "auto");
  marker.setAttribute("markerUnits", "strokeWidth");

  const path = document.createElementNS(SVG_NS, "path");
  path.setAttribute("d", "M0,0 L8,3 L0,6 Z");
  path.setAttribute("fill", "context-stroke");
  marker.appendChild(path);
  defs.appendChild(marker);
  svg.appendChild(defs);
}

// Creates or reuses a shared HTML tooltip for version mismatch labels.
// Positioned absolutely within the dep-viewer container.
function getOrCreateTooltip(container) {
  let tip = container.querySelector("#arrow-tooltip");
  if (!tip) {
    tip = document.createElement("div");
    tip.id = "arrow-tooltip";
    tip.className =
      "absolute pointer-events-none opacity-0 transition-opacity duration-150 " +
      "px-2 py-1 rounded-md border border-slate-300 bg-white shadow-md " +
      "text-sm font-mono font-semibold z-10 -translate-x-1/2 -translate-y-full";
    container.appendChild(tip);
  }
  return tip;
}

// Computes a cubic bezier path between two box elements.
// For cross-column: horizontal curve from source right edge to target left edge.
// For intra-column: arc that bows outward.
// For bypass: arc above or below the center node to avoid crossing through it.
function computeArrowPath(fromRect, toRect, containerRect, conn) {
  // Blend factor: control points are shifted 20% toward each other's y,
  // giving arrowheads a natural angle on steep connections.
  const blend = 0.2;

  if (conn.type === "intra-column") {
    // Determine which side to bow from
    const isLeft = fromRect.right < containerRect.left + containerRect.width / 2;
    const x = isLeft ? fromRect.left - containerRect.left : fromRect.right - containerRect.left;
    const y1 = fromRect.top + fromRect.height / 2 - containerRect.top;
    const y2 = toRect.top + toRect.height / 2 - containerRect.top;
    const bow = isLeft ? -40 : 40;
    const cx = x + bow;
    const cy1 = y1 + (y2 - y1) * blend;
    const cy2 = y2 - (y2 - y1) * blend;
    return `M${x},${y1} C${cx},${cy1} ${cx},${cy2} ${x},${y2}`;
  }

  if (conn.type === "bypass" && conn.centerId) {
    // Route around the center node: arc above or below to avoid crossing through it
    const centerEl = document.getElementById(conn.centerId);
    if (centerEl) {
      const centerRect = centerEl.getBoundingClientRect();
      const x1 = fromRect.right - containerRect.left;
      const y1 = fromRect.top + fromRect.height / 2 - containerRect.top;
      const x2 = toRect.left - containerRect.left;
      const y2 = toRect.top + toRect.height / 2 - containerRect.top;
      const midY = (y1 + y2) / 2;
      const centerY = centerRect.top + centerRect.height / 2 - containerRect.top;
      const centerTop = centerRect.top - containerRect.top;
      const centerBottom = centerRect.bottom - containerRect.top;

      // Route above if midpoint is above center, otherwise below
      const goAbove = midY <= centerY;
      const clearance = 30;
      const peakY = goAbove ? centerTop - clearance : centerBottom + clearance;

      // Two-segment cubic: source → peak above/below center → target
      const cx1 = x1 + (x2 - x1) * 0.3;
      const cx2 = x1 + (x2 - x1) * 0.7;
      return `M${x1},${y1} C${cx1},${peakY} ${cx2},${peakY} ${x2},${y2}`;
    }
  }

  // Cross-column: gentle horizontal bezier
  const x1 = fromRect.right - containerRect.left;
  const y1 = fromRect.top + fromRect.height / 2 - containerRect.top;
  const x2 = toRect.left - containerRect.left;
  const y2 = toRect.top + toRect.height / 2 - containerRect.top;
  const cx = (x1 + x2) / 2;
  const cy1 = y1 + (y2 - y1) * blend;
  const cy2 = y2 - (y2 - y1) * blend;
  return `M${x1},${y1} C${cx},${cy1} ${cx},${cy2} ${x2},${y2}`;
}

// Side columns scroll natively and contain every box, so most boxes may be out
// of view. A box is visible when its vertical center is inside its scrolling
// column; boxes outside a .dep-column (the selected box) are always visible.
function isBoxVisible(boxEl, boxRect, scrollerRects) {
  const scroller = boxEl.closest(".dep-column");
  if (!scroller) return true;

  let scrollerRect = scrollerRects.get(scroller);
  if (!scrollerRect) {
    scrollerRect = scroller.getBoundingClientRect();
    scrollerRects.set(scroller, scrollerRect);
  }

  const middle = boxRect.top + boxRect.height / 2;
  return middle >= scrollerRect.top && middle <= scrollerRect.bottom;
}

// Draws arrows into the SVG overlay based on connection data and actual box
// positions. Arrows are only drawn between boxes that are currently visible.
function drawArrows(container, connections) {
  const svg = container.querySelector("#arrow-overlay");
  if (!svg) return;

  const containerRect = container.getBoundingClientRect();

  // Clear existing arrow groups (keep defs and style)
  svg.querySelectorAll(".arrow-group").forEach((g) => g.remove());

  ensureArrowDefs(svg);

  const tooltip = getOrCreateTooltip(container);
  const scrollerRects = new Map();

  for (const conn of connections) {
    const fromEl = document.getElementById(conn.fromId);
    const toEl = document.getElementById(conn.toId);
    if (!fromEl || !toEl) continue;

    const fromRect = fromEl.getBoundingClientRect();
    const toRect = toEl.getBoundingClientRect();

    if (!isBoxVisible(fromEl, fromRect, scrollerRects) ||
        !isBoxVisible(toEl, toRect, scrollerRects)) {
      continue;
    }

    const d = computeArrowPath(fromRect, toRect, containerRect, conn);
    const isMismatch = conn.requestedVersion !== conn.resolvedVersion;

    // Group: invisible hit area + visible arrow.
    // arrow-group-<matchType> lets CSS target groups by match type,
    // e.g. .fade-exact .arrow-group-exact { opacity: 0.25 }.
    const group = document.createElementNS(SVG_NS, "g");
    group.classList.add("arrow-group", `arrow-group-${conn.matchType || "default"}`);

    // Wide invisible path for easier hover targeting
    const hitArea = document.createElementNS(SVG_NS, "path");
    hitArea.classList.add("arrow-hit");
    hitArea.setAttribute("d", d);
    hitArea.setAttribute("stroke", "transparent");
    hitArea.setAttribute("stroke-width", "14");
    hitArea.setAttribute("fill", "none");
    group.appendChild(hitArea);

    // Visible arrow path — stroke color and weight come from CSS.
    // The single #arrowhead marker uses fill="context-stroke" so it
    // automatically matches whatever stroke color CSS assigns to this path.
    const arrowPath = document.createElementNS(SVG_NS, "path");
    arrowPath.classList.add("arrow", `arrow-${conn.matchType || "default"}`);
    arrowPath.setAttribute("d", d);
    arrowPath.setAttribute("stroke-width", "2");
    arrowPath.setAttribute("fill", "none");
    arrowPath.setAttribute("marker-end", "url(#arrowhead)");
    group.appendChild(arrowPath);

    svg.appendChild(group);

    // Hover: thicken + brighten arrow, show version tooltip for mismatches.
    // Tooltip color is read from the element's computed stroke so it stays
    // in sync with whatever CSS class was applied.
    group.addEventListener("mouseenter", () => {
      arrowPath.setAttribute("stroke-width", "4");
      arrowPath.style.filter = "brightness(1.4)";

      if (isMismatch) {
        const strokeColor = getComputedStyle(arrowPath).stroke;
        const totalLen = arrowPath.getTotalLength();
        const mid = arrowPath.getPointAtLength(totalLen / 2);

        tooltip.textContent = conn.requestedVersion;
        tooltip.style.color = strokeColor;
        tooltip.style.borderColor = strokeColor;
        tooltip.style.left = `${mid.x}px`;
        tooltip.style.top = `${mid.y - 6}px`;
        tooltip.classList.remove("opacity-0");
        tooltip.classList.add("opacity-100");
      }
    });

    group.addEventListener("mouseleave", () => {
      arrowPath.setAttribute("stroke-width", "2");
      arrowPath.style.filter = "";

      tooltip.classList.remove("opacity-100");
      tooltip.classList.add("opacity-0");
    });
  }

}

// --- FLIP Animation for artifact boxes ---
// The draw-arrows plugin's apply() is called by Datastar after each DOM morph,
// making it the reliable signal that layout has changed. No MutationObserver needed.

const FLIP_DURATION = 500;
const FLIP_EASING = "ease-in-out";
const ARROW_FADE_MS = 100;

// Snapshot of box positions from the previous render.
let boxSnapshot = new Map();
let isFirstRender = true;
let sequenceAbort = null;   // AbortController for the current animation sequence
let activeAnimations = [];  // Web Animation objects for FLIP moves

// Deferred arrow state — arrows are only drawn when no animation is active.
// Updated each time draw-arrows apply runs; the ResizeObserver and
// afterBoxesSettle always use these to get the latest data.
let arrowContainer = null;
let arrowConnections = null;
let arrowsDirty = false;     // true if arrows need redrawing after animation

function drawArrowsIfIdle() {
  if (sequenceAbort) {
    // Animation in progress — mark dirty so afterBoxesSettle redraws.
    arrowsDirty = true;
    return;
  }
  if (arrowContainer && arrowConnections) {
    drawArrows(arrowContainer, arrowConnections);
    arrowsDirty = false;
  }
}

// Snapshot positions of all artifact boxes.
function snapshotBoxPositions() {
  const positions = new Map();
  document.querySelectorAll('[id^="box-"]').forEach((el) => {
    const rect = el.getBoundingClientRect();
    positions.set(el.id, { top: rect.top, left: rect.left, bottom: rect.bottom });
  });
  return positions;
}

// Cancel any in-flight animation sequence.
// Aborts the AbortController (which auto-removes transitionend listeners),
// cancels any active Web Animations, and clears inline FLIP styles so
// boxes snap to their current DOM positions cleanly.
function cancelPendingFlip() {
  if (sequenceAbort) {
    sequenceAbort.abort();
    sequenceAbort = null;
  }
  for (const anim of activeAnimations) {
    anim.cancel();
  }
  activeAnimations = [];
  removeFlipLayer();
  // Clear any lingering inline styles from applyFlipOffsets
  document.querySelectorAll('[id^="box-"]').forEach((el) => {
    el.style.transform = "";
    el.style.opacity = "";
  });
}

// Compute FLIP offsets between old and new box positions.
// Returns a Map of element id → { el, dx, dy } for moved boxes, or
// { el, isNew: true } for boxes that weren't in the previous snapshot.
//
// The columns hold every box, so only boxes that are on screen before or after
// the change (inside `viewRect`, the dep-viewer's rectangle) are animated;
// animating hundreds of off-screen elements would be wasted work.
function computeFlipOffsets(oldPositions, viewRect) {
  const inView = (top, bottom) => bottom >= viewRect.top && top <= viewRect.bottom;
  const offsets = new Map();
  document.querySelectorAll('[id^="box-"]').forEach((el) => {
    const newRect = el.getBoundingClientRect();
    const newVisible = inView(newRect.top, newRect.bottom);
    const old = oldPositions.get(el.id);
    if (old) {
      if (!newVisible && !inView(old.top, old.bottom)) return;
      const dx = old.left - newRect.left;
      const dy = old.top - newRect.top;
      if (Math.abs(dx) > 1 || Math.abs(dy) > 1) {
        offsets.set(el.id, { el, dx, dy });
      }
    } else if (newVisible) {
      offsets.set(el.id, { el, isNew: true });
    }
  });
  return offsets;
}

// Boxes that move are animated as copies in an overlay layer above the columns.
// The side columns are scrollers, which clip their contents, so a real box
// sliding between columns (say, from the center into a side column) would be
// clipped by the scroller until it arrived. The copies are only clipped by the
// dep-viewer itself; the real boxes are invisible until the animation is done.
//
// The server can send another render within milliseconds of the first, and
// Datastar morphs the page to match it. A morph removes any node that isn't in
// the server's markup (data-ignore-morph doesn't protect such nodes from being
// removed), and resets attributes that aren't in it either. So the layer is a
// child of <body>, outside the morphed #hyper-app, positioned over the
// dep-viewer (and clipped to it). The real boxes are hidden by a CSS rule inside
// the layer (body:has(> .flip-layer)) rather than by inline styles, so the rule
// goes away with the layer. opacity (not visibility) is used so a box can still
// be clicked, for quick consecutive navigation.
let flipLayer = null;

function removeFlipLayer() {
  if (flipLayer) {
    flipLayer.remove();
    flipLayer = null;
  }
}

// A copy of a box for the overlay layer. All data-* attributes are removed so
// Datastar doesn't wire up (or re-process) the copy; ids are removed so box ids
// stay unique.
function cloneBoxForFlip(el) {
  const clone = el.cloneNode(true);
  for (const node of [clone, ...clone.querySelectorAll("*")]) {
    node.removeAttribute("id");
    for (const name of node.getAttributeNames()) {
      if (name.startsWith("data-")) node.removeAttribute(name);
    }
  }
  return clone;
}

// Apply FLIP offsets so boxes visually stay at their old positions. This must
// run synchronously before the browser paints to prevent a flash of the final
// layout. Moved boxes are hidden and replaced by copies, in the overlay layer,
// translated back to their old positions; new boxes start transparent.
function applyFlipOffsets(offsets, container) {
  removeFlipLayer();

  const containerRect = container.getBoundingClientRect();
  const layer = document.createElement("div");
  layer.className = "flip-layer";
  layer.style.cssText =
    `position:fixed;left:${containerRect.left}px;top:${containerRect.top}px;` +
    `width:${containerRect.width}px;height:${containerRect.height}px;` +
    "overflow:hidden;pointer-events:none;z-index:10";

  const hideRealBoxes = document.createElement("style");
  hideRealBoxes.textContent =
    'body:has(> .flip-layer) #dep-viewer [id^="box-"] { opacity: 0; }';
  layer.appendChild(hideRealBoxes);

  let copies = 0;

  for (const [, entry] of offsets) {
    if (entry.isNew) {
      entry.el.style.opacity = "0";
      continue;
    }

    const rect = entry.el.getBoundingClientRect();
    const clone = cloneBoxForFlip(entry.el);
    // Positioned at the box's final location, relative to the layer
    clone.style.position = "absolute";
    clone.style.margin = "0";
    clone.style.boxSizing = "border-box";
    clone.style.width = `${rect.width}px`;
    clone.style.height = `${rect.height}px`;
    clone.style.left = `${rect.left - containerRect.left}px`;
    clone.style.top = `${rect.top - containerRect.top}px`;
    clone.style.transform = `translate(${entry.dx}px, ${entry.dy}px)`;
    layer.appendChild(clone);

    entry.clone = clone;
    copies++;
  }

  if (copies > 0) {
    document.body.appendChild(layer);
    flipLayer = layer;
  }
}

// Animate boxes from their FLIP offsets to their final positions.
// Returns array of Animation objects.
function animateBoxes(offsets) {
  const anims = [];
  for (const [, entry] of offsets) {
    if (entry.isNew) {
      // Clear the inline hide so the animation can control opacity
      entry.el.style.opacity = "";
      anims.push(
        entry.el.animate(
          [{ opacity: 0, transform: "scale(0.95)" }, { opacity: 1, transform: "scale(1)" }],
          { duration: FLIP_DURATION, easing: FLIP_EASING }
        )
      );
    } else if (entry.clone) {
      // The copy slides from the old position to the box's final position
      // (where the real, hidden box is).
      entry.clone.style.transform = "";
      anims.push(
        entry.clone.animate(
          [{ transform: `translate(${entry.dx}px, ${entry.dy}px)` }, { transform: "translate(0, 0)" }],
          { duration: FLIP_DURATION, easing: FLIP_EASING }
        )
      );
    }
  }
  return anims;
}

// Ends the box animation: removes the copies (and with them the rule hiding the
// real boxes).
function finishFlip() {
  removeFlipLayer();
}

// --- Scrollbar width ---
// The side columns reserve a gutter for their (thin) scrollbar outside the
// 280px column, so boxes stay as wide as the selected box. The width is
// browser- and OS-specific (0 for overlay scrollbars), so measure it once and
// publish it as --sbw for the columns' CSS.
function publishScrollbarWidth() {
  const probe = document.createElement("div");
  probe.style.cssText =
    "position:absolute;visibility:hidden;width:100px;height:100px;" +
    "overflow:scroll;scrollbar-width:thin;scrollbar-gutter:stable";
  document.body.appendChild(probe);
  const width = probe.offsetWidth - probe.clientWidth;
  probe.remove();
  document.documentElement.style.setProperty("--sbw", `${width}px`);
}

publishScrollbarWidth();

// --- Column scroll memory ---
// Each side column has a data-scroll-key naming its tab, selection and side.
// The scroll position of every key is remembered, so navigating Back restores
// where you were, while a newly selected artifact starts at the top.

const scrollMemory = new Map();

// Called after each morph, before any positions are measured. When a column's
// key has changed (a different selection), switches to that key's position.
function syncColumnScroll(container) {
  container.querySelectorAll("[data-scroll-key]").forEach((column) => {
    const key = column.dataset.scrollKey;
    if (column.__scrollKey === key) return;
    column.__scrollKey = key;
    column.scrollTop = scrollMemory.get(key) ?? 0;
  });
}

let scrollRedrawPending = false;

// Scroll events don't bubble, so this is registered once, with capture, on the
// document (see below). It must not be registered from the draw-arrows plugin's
// apply(): Datastar runs the previous apply's cleanup after the next apply, which
// would remove an identical listener that had just been re-added.
// Remembers the position and redraws the arrows, which depend on which boxes are
// visible, once per frame.
function onColumnScroll(e) {
  const column = e.target;
  if (!column.dataset || !column.dataset.scrollKey) return;

  if (column.__scrollKey) {
    scrollMemory.set(column.__scrollKey, column.scrollTop);
  }

  if (!scrollRedrawPending) {
    scrollRedrawPending = true;
    requestAnimationFrame(() => {
      scrollRedrawPending = false;
      drawArrowsIfIdle();
    });
  }
}

document.addEventListener("scroll", onColumnScroll, { capture: true, passive: true });

// Datastar attribute plugin: data-draw-arrows="<json: {tab, selected, connections}>"
// Called by Datastar after each DOM morph. Orchestrates:
// 1. Arrow fade-out (waits for transitionend)
// 2. FLIP animation of boxes (waits for all Animation.finished promises)
// 3. Arrow redraw at final positions → fade-in
attribute({
  name: "draw-arrows",
  keyReq: "denied",
  valReq: "must",
  apply: ({ el, value }) => {
    // The value is {tab, selected, connections}. Only `connections` is used here;
    // `tab` and `selected` exist so that the value changes, and so this callback
    // runs, with every navigation, even between views whose connections are
    // identical (Datastar applies an attribute only when its value changes).
    let connections;
    try {
      connections = JSON.parse(value).connections;
    } catch (e) {
      console.warn("draw-arrows: invalid JSON:", e);
      return () => {};
    }

    // Update deferred arrow state with latest connections data.
    // The SVG has data-ignore-morph so its children (arrow paths) survive
    // the morph — old arrows can be faded out without redrawing.
    arrowContainer = el;
    arrowConnections = connections;

    // Restore (or reset) column scroll positions before measuring anything.
    syncColumnScroll(el);

    const svg = el.querySelector("#arrow-overlay");

    if (isFirstRender) {
      // First render: just draw arrows immediately, take initial snapshot
      isFirstRender = false;
      requestAnimationFrame(() => {
        drawArrowsIfIdle();
        boxSnapshot = snapshotBoxPositions();
      });
    } else {
      // Cancel any in-flight animation from a previous rapid click
      cancelPendingFlip();

      // Capture old positions, then snapshot current (new) positions.
      // snapshotBoxPositions() forces a reflow so getBoundingClientRect
      // returns the post-morph layout.
      const oldPositions = boxSnapshot;
      boxSnapshot = snapshotBoxPositions();

      // Compute FLIP offsets and apply them as inline styles immediately
      // (before the browser paints) so boxes visually stay at their old
      // positions. This prevents a flash of the final layout.
      const flipOffsets = computeFlipOffsets(oldPositions, el.getBoundingClientRect());
      applyFlipOffsets(flipOffsets, el);

      // Create an AbortController for this sequence. Its signal is passed
      // to addEventListener (auto-removes listeners on abort) and checked
      // between async steps to bail out if a new click has cancelled us.
      const abort = new AbortController();
      const { signal } = abort;
      sequenceAbort = abort;

      // --- Step 1: Fade out old arrows ---
      if (svg) {
        svg.style.transition = `opacity ${ARROW_FADE_MS}ms ease-in-out`;
        svg.style.opacity = "0";
      }

      // Wait for the CSS transition to finish, then run steps 2–3.
      // If svg is absent or already invisible, skip straight to boxes.
      const needsFade = svg && getComputedStyle(svg).opacity !== "0";

      const afterFadeOut = () => {
        if (signal.aborted) return;

        // --- Step 2: FLIP animate boxes from old to new positions ---
        activeAnimations = animateBoxes(flipOffsets);

        if (activeAnimations.length === 0) {
          afterBoxesSettle();
          return;
        }

        Promise.all(activeAnimations.map((a) => a.finished))
          .then(afterBoxesSettle)
          .catch(() => {}); // animations were cancelled — ignore
      };

      const afterBoxesSettle = () => {
        if (signal.aborted) return;
        sequenceAbort = null;
        activeAnimations = [];
        finishFlip();

        // --- Step 3: Draw arrows at final positions with latest data ---
        drawArrowsIfIdle();
        if (svg) {
          svg.style.opacity = "1";
        }
        boxSnapshot = snapshotBoxPositions();
      };

      if (needsFade) {
        svg.addEventListener("transitionend", afterFadeOut, { once: true, signal });
      } else {
        requestAnimationFrame(afterFadeOut);
      }
    }

    // Redraw on window resize (no animation needed).
    // drawArrowsIfIdle is a no-op during animation sequences, and
    // afterBoxesSettle will redraw with latest data when the sequence ends.
    const resizeObserver = new ResizeObserver(() => {
      requestAnimationFrame(drawArrowsIfIdle);
    });
    resizeObserver.observe(el);

    return () => {
      resizeObserver.disconnect();
    };
  },
});

/**
 * Datastar plugin: data-arrow-nav
 *
 * Adds arrow-key navigation to a container's focusable children
 * (elements with tabindex). ArrowDown/ArrowUp move focus between
 * siblings; Home/End jump to first/last. Focus wraps around at
 * the edges.
 *
 * When the focused element is an input/textarea, arrow keys are
 * not intercepted (to allow normal cursor movement in the field).
 * ArrowDown from an input moves focus to the first list item.
 *
 * Usage in Hiccup:
 *   [:ul {:data-arrow-nav "true"} ...]
 */
attribute({
  name: 'arrow-nav',
  requirement: { key: 'denied', value: 'must' },
  apply: ({ el }) => {
    const handler = (e) => {
      const isInput = e.target.matches('input, textarea');
      const items = [...el.querySelectorAll('[tabindex]')];
      if (!items.length) return;

      let idx = items.indexOf(document.activeElement);

      // Find the search input (if any) for ArrowUp-back-to-search
      const input = el.querySelector('input[type="text"]');

      const focusItem = (item) => {
        item.focus();
        item.scrollIntoView({ block: 'nearest' });
      };

      if (e.key === 'ArrowDown') {
        e.preventDefault();
        // From input or before list → first item; otherwise next (wrapping)
        if (isInput || idx < 0) { focusItem(items[0]); }
        else { focusItem(items[(idx + 1) % items.length]); }
      } else if (e.key === 'ArrowUp') {
        if (isInput) return; // allow normal cursor movement in the field
        e.preventDefault();
        // At first item with a search field → return focus to it
        if (idx === 0 && input) { input.focus(); }
        else if (idx <= 0) { focusItem(items[items.length - 1]); }
        else { focusItem(items[idx - 1]); }
      } else if (e.key === 'Home') {
        e.preventDefault();
        focusItem(items[0]);
      } else if (e.key === 'End') {
        e.preventDefault();
        focusItem(items[items.length - 1]);
      }
    };

    el.addEventListener('keydown', handler);
    return () => el.removeEventListener('keydown', handler);
  },
});

/**
 * Datastar plugin: data-accel
 *
 * Declares a keyboard accelerator (Cmd on Mac, Ctrl on Windows/Linux) that
 * triggers a click on the element. The key character comes from the attribute
 * key, and the __shift modifier requires Shift to be held.
 *
 * Suppressed when a modal is open or the element has the disabled attribute.
 *
 * Requires the classes 'tooltip' and the attribute
 * 'data-preserve-attr' as 'data-tip' (because client-side modification
 * would get overwritten). 
 *
 * Usage in Hiccup:
 *   :data-accel "s"           ;; Cmd/Ctrl+S triggers el.click() or el.focus()
 *   :data-accel "z"           ;; Cmd/Ctrl+Z
 *   :data-accel__shift "z"    ;; Cmd/Ctrl+Shift+Z
 */
const isMac = navigator.platform.startsWith('Mac') || navigator.userAgent.includes('Mac');
const modSymbol = isMac ? '⌘' : 'Ctrl+';

attribute({
  name: 'accel',
  requirement: { key: 'denied', value: 'must' },
  apply({ el, value, mods }) {
    const accelKey = value;
    const needsShift = mods.has('shift');
    
    // Set DaisyUI tooltip showing the shortcut, e.g. "⌘S" or "Ctrl+Shift+Z"
    const label = modSymbol + (needsShift ? (isMac ? '⇧' : 'Shift+') : '') + accelKey.toUpperCase();
    el.setAttribute('data-tip', label);
   
    const handler = (e) => {
      if (!(e.metaKey || e.ctrlKey)) return;
      if (e.key !== accelKey) return;
      if (!!e.shiftKey !== needsShift) return;
      if (el.hasAttribute('disabled')) return;
      if (document.querySelector('.modal.modal-open')) return;
      e.preventDefault();
       
      if (el.type === "text") 
        { el.focus(); }
      else 
        { el.click(); }
    };

    window.addEventListener('keydown', handler, true);
    return () => window.removeEventListener('keydown', handler, true);
  }
});

// --- Server Disconnect Detection ---
// Datastar dispatches "datastar-fetch" custom events on document with
// detail.type indicating the lifecycle stage. When the server stops,
// Datastar retries the SSE connection with exponential backoff. We show
// the disconnect modal on the first retry attempt rather than waiting
// for all 10 retries to exhaust (~3 minutes).
//
// The modal markup lives in the Hiccup template (views.clj) inside
// #modal-container. The data-accel plugin already checks for
// '.modal.modal-open' to suppress keyboard shortcuts when any modal is
// visible (both server-rendered popups and client-side modals).

//
// When the server exits cleanly, Hyper's event stream (the one attached to
// <body>) simply ends: Datastar reports "finished" for it, and does not retry,
// so no "retrying" event follows until the user next triggers an action. So
// the end of the event stream is treated as a hint, confirmed by probing the
// server: if the probe can't connect, the server is gone. (Hyper may also end
// the stream for benign reasons and reconnect, so "finished" alone isn't enough.)
// The stream closes slightly before the server's listening socket does, so the
// probe is repeated a few times; a healthy server answers every one of them.

function showDisconnectModal() {
  document.getElementById("disconnect-modal")?.classList.add("modal-open");
}

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function serverIsGone() {
  try {
    await fetch("/favicon.svg", {
      method: "HEAD",
      cache: "no-store",
      signal: AbortSignal.timeout(2000),
    });
    return false;
  } catch (_) {
    return true; // connection refused, or no answer in time
  }
}

async function showModalIfServerGone() {
  for (const delay of [0, 500, 1500]) {
    await sleep(delay);
    if (await serverIsGone()) {
      showDisconnectModal();
      return;
    }
  }
}

document.addEventListener("datastar-fetch", (e) => {
  const { type, el } = e.detail;

  if (type === "retrying" || type === "retries-failed") {
    showDisconnectModal();
  } else if (type === "finished" && el === document.body) {
    showModalIfServerGone();
  }
});

console.log("DEX Frontend Loaded");
