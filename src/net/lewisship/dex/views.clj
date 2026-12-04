(ns net.lewisship.dex.views
  "Hiccup rendering functions for the dependency explorer UI.

  Produces the page layout, artifact boxes, columns, toolbar, and
  connection data for the client-side arrow overlay."
  (:require [cheshire.core :as json]
            [clojure.string :as string]
            [hyper.core :as h]
            [net.lewisship.dex.deps :as deps]
            [net.lewisship.dex.layout :as layout]
            [net.lewisship.dex.pom :as pom]
            [net.lewisship.dex.size :as size]))

;; --- Tab & View State Helpers ---

(defn- active-view
  "Returns the view map for the currently active tab."
  [state]
  (get-in state [:views (:active-tab state)]))

(defn- update-active-view
  "Applies f to the active tab's view map within the full state."
  [state f]
  (update-in state [:views (:active-tab state)] f))

(defn- active-tab-root
  "Returns the root artifact key for the active tab."
  [state]
  (let [active-id (:active-tab state)]
    (:root (some #(when (= (:id %) active-id) %) (:tabs state)))))

(defn- tab-root-set
  "Returns a set of all artifact keys that are roots of open tabs."
  [state]
  (into #{} (map :root) (:tabs state)))

;; --- Navigation History ---

(defn- last-visible-in-history
  "Searches nav-history from most recent to oldest for an entry whose
  :selected artifact is present in db. Returns [entry trimmed-history]
  where trimmed-history contains only entries before the found one, or
  nil if no visible entry exists."
  [nav-history db]
  (loop [h nav-history]
    (when (seq h)
      (let [entry (peek h)
            h' (pop h)]
        (if (deps/artifact-info db (:selected entry))
          [entry h']
          (recur h'))))))

(def ^:private visible-db
  "Returns the db for a tab's visibility settings: the dependency data minus
  hidden libs, or the full data when show-hidden? is true.

  Memoized, so rendering stays a pure function of state (the db is derived, not
  stored in the view cursor) while the db is still only built once per distinct
  combination of dependency data and hidden libs."
  (memoize
   (fn [dependency-data hidden-libs show-hidden?]
     (deps/filter-db dependency-data (if show-hidden? #{} hidden-libs)))))

(defn- update-visibility!
  "Applies f (view -> view) to the active tab's view to change :hidden-libs or
  :show-hidden?. If the selected artifact is no longer visible afterwards, walks
  nav-history backwards to the most recent visible artifact, falling back to ROOT.

  Called from actions (never from render), so it may write to the cursor."
  [cursor dependency-data f]
  (swap! cursor update-active-view
         (fn [view]
           (let [{:keys [hidden-libs show-hidden? selected nav-history] :as view'} (f view)
                 db (visible-db dependency-data hidden-libs show-hidden?)]
             (cond
               (deps/artifact-info db selected)
               view'

               :else
               (if-let [[entry trimmed] (last-visible-in-history nav-history db)]
                 (assoc view'
                        :selected (:selected entry)
                        :nav-history trimmed)
                 (assoc view'
                        :selected 'ROOT
                        :nav-history [])))))))

(defn- navigate!
  "Pushes the current selection onto :nav-history, then navigates to the
  given artifact key. No-op if already viewing the target artifact. Operates
  on the active tab's view. (Column scroll positions live in the browser, which
  remembers them per selection.)"
  [cursor artifact-key]
  (let [view (active-view @cursor)]
    (when (not= (:selected view) artifact-key)
      (swap! cursor update-active-view
             (fn [view]
               (-> view
                   (update :nav-history (fnil conj [])
                           {:selected (:selected view)})
                   (assoc :selected artifact-key)))))))

(defn- navigate-back!
  "Pops the most recent entry from :nav-history and restores its selection.
  No-op if history is empty. Operates on the active tab's view."
  [cursor]
  (let [view (active-view @cursor)]
    (when (seq (:nav-history view))
      (swap! cursor update-active-view
             (fn [view]
               (let [prev (peek (:nav-history view))]
                 (-> view
                     (assoc :selected (:selected prev))
                     (update :nav-history pop))))))))

;; --- Tab Management ---

(defn- open-tab!
  "Creates a new tab rooted at the given artifact, switches to it."
  [cursor db artifact-key]
  (swap! cursor
         (fn [state]
           (let [id (:next-id state)
                 label (:label (deps/artifact-info db artifact-key))]
             (-> state
                 (update :tabs conj {:id id :root artifact-key :label label})
                 (assoc-in [:views id] {:selected artifact-key
                                        :nav-history []
                                        :hidden-libs (:hidden-libs (active-view state))
                                        :show-hidden? (:show-hidden? (active-view state))})
                 (assoc :active-tab id)
                 (update :next-id inc)
                 (update :tab-history conj id))))))

(defn- close-tab!
  "Closes a tab (must not be the ROOT tab, id 0). Selects the most
  recently viewed remaining tab."
  [cursor tab-id]
  (swap! cursor
         (fn [state]
           (let [history' (into [] (remove #{tab-id}) (:tab-history state))
                 new-active (or (peek history') 0)]
             (-> state
                 (update :tabs (fn [tabs] (into [] (remove #(= (:id %) tab-id)) tabs)))
                 (update :views dissoc tab-id)
                 (assoc :tab-history history'
                        :active-tab new-active))))))

(defn- select-tab!
  "Switches to the given tab, updating the tab-history for recency tracking."
  [cursor tab-id]
  (swap! cursor
         (fn [state]
           (-> state
               (assoc :active-tab tab-id)
               (update :tab-history
                       (fn [h] (conj (into [] (remove #{tab-id}) h) tab-id)))))))

;; --- Size Bars ---

(defn- percent-width
  "CSS width style for `n` bytes on a scale of `max-bytes`. Non-zero sizes get
  at least a sliver, so tiny artifacts remain visible."
  [n max-bytes]
  (let [pct (if (pos? n)
              (max 0.5 (* 100.0 (/ (double n) max-bytes)))
              0.0)]
    (str "width: " (/ (Math/round (* 10 pct)) 10.0) "%")))

(defn- size-description
  "Tooltip text describing an artifact's own size and footprint."
  [size footprint]
  (str "Size: " (or (size/format-size size) "unknown")
       " · With dependencies: " (size/format-size footprint)))

(defn- render-size-bar
  "Renders a two-tone horizontal bar: the light bar is the artifact's footprint
  (its own size plus all transitive dependencies), the dark bar over it is the
  artifact's own size. Both use the same scale, the largest footprint in the
  database, so bars are comparable between artifacts.

  When `selected?` is true, a more saturated palette is used, so the bar
  stands out against the selected box's blue background.

  Returns nil when sizes are unknown."
  ([box]
   (render-size-bar box false))
  ([{:keys [size footprint max-footprint]} selected?]
   (when (and footprint max-footprint (pos? max-footprint))
     [:div {:class (str "relative h-1.5 w-full rounded-full overflow-hidden "
                        (if selected? "bg-blue-200" "bg-slate-100"))
            :title (size-description size footprint)}
      [:div {:class (str "absolute inset-y-0 left-0 "
                         (if selected? "bg-indigo-400" "bg-sky-300"))
             :style (percent-width footprint max-footprint)}]
      [:div {:class (str "absolute inset-y-0 left-0 "
                         (if selected? "bg-indigo-800" "bg-sky-600"))
             :style (percent-width (or size 0) max-footprint)}]])))

;; --- Box Rendering ---

(defn- render-box
  "Renders a single artifact box as a Tailwind-styled div.
  select-action is a Datastar expression string returned by h/action.
  Leaf nodes (no dependencies) are annotated with a grey right border marker.
  Dependencies with version mismatches get a colored right border.
  When sizes are known, a bar at the bottom shows the artifact's size and its
  footprint (including all dependencies)."
  [{:keys [key name version leaf? version-color] :as box} selected? select-action]
  [:div {:id (str "box-" key)
         :class (str "w-full rounded-lg border-2 cursor-pointer "
                     "transition-colors duration-150 "
                     (if selected?
                       "border-blue-500 bg-blue-50 shadow-md"
                       "border-slate-300 bg-white hover:border-blue-300 hover:bg-blue-50")
                     (cond
                       ;; Version mismatch takes priority — wide colored right border
                       version-color " border-r-[10px]"
                       ;; Leaf node — wide grey right border
                       leaf? " border-r-[10px] border-r-slate-400"))
         :style (when version-color
                  (str "border-right-color: " version-color))
         :data-on:click select-action}
   [:div {:class (str "pl-4 py-2 "
                      (if (or version-color leaf?) "pr-4" "pr-6"))}
    [:div {:class "font-semibold text-sm text-slate-800 truncate" :title name} name]
    ;; The "version" of a local dependency is a path, which may be long: clip it
    ;; to the box (the full text is in the tooltip), as for the name.
    [:div {:class "text-xs text-slate-500 truncate" :title version} version]
    (when-let [bar (render-size-bar box selected?)]
      [:div {:class "mt-1.5"} bar])]])

(def ^:private long-list-threshold
  "Columns with more boxes than this get a count label, since they may scroll."
  8)

(def ^:private scrollbar-clearance
  "Pixels between a side column's boxes and its scrollbar. Arrows between boxes
  in the same column bow outward up to about 30px from the box edge, so the
  scrollbar is kept clear of them."
  36)

(defn- render-column
  "Renders a side column of artifact boxes. Every box is rendered and the column
  scrolls natively (wheel, trackpad, touch and scrollbar), so long lists of
  dependants or dependencies need no paging.

  The left column's scrollbar is on its outer (left) edge, using `direction: rtl`
  on the scroller and `ltr` on the content, so it never sits between the boxes
  and the arrows, which attach to the inner edges. The scrollbar's gutter, plus
  `scrollbar-clearance` (room for arrows that bow outward from boxes in the same
  column), lies outside the column's 280px, so boxes stay the same width as the
  selected box.

  The scroller carries `data-scroll-key`, which identifies the tab, selection and
  side. The client remembers each key's scroll position, so navigating Back
  restores it while a new selection starts at the top.

  Short columns stay vertically centered (aligned with the selected box); the
  content's `min-h-full` + `justify-center` never clips the top when it overflows."
  [{:keys [boxes total]} column selected-key cursor]
  (let [left? (= column :left)
        long? (> total long-list-threshold)
        scroll-key (str (:active-tab @cursor) "|" selected-key "|" (name column))]
    [:div {:class "relative w-[280px] shrink-0 h-full min-h-0"}
     ;; Count label overlaid at the top, fading out the boxes scrolling beneath it
     (when long?
       [:div {:class "absolute inset-x-0 top-0 z-10 h-7 pt-1 text-center text-xs text-slate-400 pointer-events-none"
              :style "background: linear-gradient(to bottom, #f1f5f9 60%, rgba(241, 245, 249, 0))"}
        (str total (if left? " dependants" " dependencies"))])
     [:div {:id (str "column-" (name column))
            :class (str "dep-column h-full overflow-y-auto overscroll-contain "
                        "[scrollbar-width:thin] [scrollbar-gutter:stable]"
                        (when left? " [direction:rtl]"))
            ;; --sbw is the scrollbar width, measured by main.js (0 for overlay
            ;; scrollbars). The scroller extends outward by that much plus the
            ;; clearance, so the scrollbar sits outside the column, beyond any
            ;; arrows, and the boxes keep their position and width.
            :style (str "width: calc(100% + var(--sbw, 0px) + " scrollbar-clearance "px);"
                        (when left?
                          (str " margin-left: calc(-1 * (var(--sbw, 0px) + " scrollbar-clearance "px));")))
            :data-scroll-key scroll-key}
      [:div {:class (str "min-h-full flex flex-col justify-center gap-3 py-3"
                         (when left? " [direction:ltr]")
                         (when long? " pt-8"))
             ;; The clearance, on the side facing the scrollbar
             :style (str (if left? "padding-left: " "padding-right: ")
                         scrollbar-clearance "px")}
       (for [box boxes]
         (render-box box (= (:key box) selected-key)
                     (h/action (navigate! cursor (:key box)))))]]]))

;; --- Connection Data ---

(defn- exact-connection?
  "Returns true when the requested and resolved versions are an exact match."
  [{:keys [requested-version resolved-version]}]
  (= :exact (layout/version-match requested-version resolved-version)))

(defn- connections->json
  "Converts layout connection data to the JSON value of the `data-draw-arrows`
  attribute, for client-side arrow rendering:

      {\"tab\": id, \"selected\": box-id, \"connections\": [...]}

  Each connection includes from/to element IDs, version info, and connection type.
  Bypass connections also include the center box ID for routing around it.

  The client does its work (redrawing arrows, animating boxes, restoring scroll
  positions) only when Datastar applies the attribute, which it does only when the
  attribute's *value* changes. Two views can have identical connections (say, two
  artifacts that depend only on each other) but different layouts, so the value also
  carries the active tab and the selected box, which change with every navigation.

  Exact connections are sorted first so they render behind non-exact arrows.
  Fading is handled entirely client-side via a CSS class on the dep-viewer
  container driven by a Datastar signal."
  [connections center-id tab-id]
  (let [sorted (sort-by #(if (exact-connection? %) 0 1) connections)]
    (json/generate-string
     {:tab tab-id
      :selected center-id
      :connections
      (mapv (fn [{:keys [from-id to-id requested-version resolved-version connection-type]}]
              (cond-> {:fromId from-id
                       :toId to-id
                       :requestedVersion requested-version
                       :resolvedVersion resolved-version
                       :type (name connection-type)
                       :matchType (name (layout/version-match requested-version resolved-version))}
                (= :bypass connection-type) (assoc :centerId center-id)))
            sorted)})))

;; --- Footer ---

(def ^:private category-config
  "Display configuration for each version-match category."
  {:compatible {:label "compatible"
                :title "Compatible Dependencies"
                :text-class "text-green-600"
                :badge-class "badge-success"}
   :incompatible {:label "incompatible"
                  :title "Incompatible Dependencies"
                  :text-class "text-red-600 font-semibold"
                  :badge-class "badge-error"}
   :unknown {:label "unknown"
             :title "Unknown Compatibility"
             :text-class "text-yellow-600"
             :badge-class "badge-warning"}})

(defn- render-footer-popup
  "Renders a modal popup listing artifacts for a version-match category.
  Includes a search field to filter the list and clickable artifact names
  that navigate to the artifact and close the popup."
  [cursor db category]
  (let [{:keys [title badge-class]} (category-config category)
        search (h/tab-cursor :footer-search "")
        search-text (string/lower-case (str @search))
        all-artifacts (get (layout/artifacts-by-match db) category)
        artifacts (if (seq search-text)
                    (filterv #(string/includes?
                               (string/lower-case (:label %))
                               search-text)
                             all-artifacts)
                    all-artifacts)
        close-action (h/action
                      (swap! cursor assoc :footer-popup nil)
                      (reset! search ""))]
    [:div {:class "modal modal-open"
           :data-on:keydown__window
           (str "if (evt.key === 'Escape') { evt.preventDefault(); "
                (h/action (swap! cursor assoc :footer-popup nil)
                          (reset! search ""))
                " }")}
     [:div {:class "modal-box max-w-md flex flex-col max-h-[80vh]"
            :data-arrow-nav "true"}
      ;; Header with title, count badge, and close button
      [:div {:class "flex items-center justify-between mb-3"}
       [:h3 {:class "font-bold text-lg flex items-center gap-2"}
        title
        [:span {:class (str "badge badge-sm " badge-class)}
         (count all-artifacts)]]
       [:button {:class "btn btn-sm btn-circle btn-ghost"
                 :data-on:click close-action}
        "✕"]]
      ;; Search field (shown when enough items to warrant filtering)
      (when (> (count all-artifacts) 8)
        [:input {:class "input input-bordered input-sm w-full mb-3"
                 :type "text"
                 :placeholder "Filter..."
                 :value @search
                 :data-init "el.focus()"
                 :data-on:input
                 (str (h/action (reset! search $value)))
                 ;; Enter navigates to the first visible match
                 :data-on:keydown
                 (when-let [first-key (:key (first artifacts))]
                   (str "if (evt.key === 'Enter') { evt.preventDefault(); "
                        (h/action (navigate! cursor first-key)
                                  (swap! cursor assoc :footer-popup nil)
                                  (reset! search ""))
                        "; el.value = ''; el.blur() }"))}])
      ;; Scrollable, keyboard-navigable artifact list.
      ;; Each item is focusable (tabindex) so Tab cycles through matches.
      ;; Enter or click on a focused item navigates to it.
      (let [has-search? (> (count all-artifacts) 8)]
        [:ul {:class "overflow-y-auto flex-1 min-h-0"}
         (if (seq artifacts)
           (map-indexed
            (fn [idx {:keys [key label]}]
              (let [select-action (h/action
                                   (navigate! cursor key)
                                   (swap! cursor assoc :footer-popup nil)
                                   (reset! search ""))]
                [:li {:class "py-1.5 px-2 rounded cursor-pointer text-sm truncate
                                 transition-colors outline-none
                                 hover:bg-base-200 focus:bg-base-200 focus:ring-1 focus:ring-blue-400"
                      :tabindex "0"
                      :title label
                      ;; Auto-focus first item when there's no search field
                      :data-init (when (and (zero? idx) (not has-search?))
                                   "el.focus()")
                      :data-on:click (str select-action)
                      :data-on:keydown
                      (str "if (evt.key === 'Enter') { evt.preventDefault(); "
                           (h/action (navigate! cursor key)
                                     (swap! cursor assoc :footer-popup nil)
                                     (reset! search ""))
                           " }")}
                 label]))
            artifacts)
           [:li {:class "py-4 text-center text-sm text-slate-400"}
            "No matches"])])]
     ;; Backdrop closes the popup
     [:div {:class "modal-backdrop"
            :data-on:click close-action}]]))

(def ^:private category-accel
  "Keyboard accelerator keys for each category."
  {:compatible "1" :incompatible "2" :unknown "3"})

(defn- render-footer-indicator
  "Renders a single clickable footer indicator for a version-match category.
  Also registers a keyboard accelerator (Cmd/Ctrl+1/2/3) via data-accel."
  [cursor category count]
  (let [{:keys [label text-class]} (category-config category)
        accel (category-accel category)]
    [:button {:class (str "tooltip tooltip-top " text-class
                          " hover:underline cursor-pointer bg-transparent border-none p-0")
              :data-accel accel
              :data-preserve-attr "data-tip"
              :data-on:click (h/action (swap! cursor assoc :footer-popup category))}
     (str count " " label)]))

(defn- render-footer
  "Renders a footer bar with summary statistics about the dependency graph.
  The colored indicators are clickable and open a popup listing the matching
  artifacts."
  [cursor db]
  (let [{:keys [artifact-count dep-count compatible incompatible unknown]}
        (layout/summary-stats db)
        summary (str artifact-count " artifacts; " dep-count " dependencies")
        popup-cat (:footer-popup @cursor)
        parts (cond-> []
                (pos? (or compatible 0))
                (conj (render-footer-indicator cursor :compatible compatible))
                (pos? (or incompatible 0))
                (conj (render-footer-indicator cursor :incompatible incompatible))
                (pos? (or unknown 0))
                (conj (render-footer-indicator cursor :unknown unknown)))]
    (list
     [:div {:class "bg-white border-t border-slate-200 px-4 py-1.5 text-xs text-slate-500 shrink-0"}
      (if (seq parts)
        (str summary " — ")
        summary)
      (for [[i part] (map-indexed vector parts)]
        (if (zero? i)
          part
          [:span " · " part]))]
     ;; Render popup when a category is selected
     (when popup-cat
       (render-footer-popup cursor db popup-cat)))))

;; --- Properties Panel ---

(def ^:private match-order
  "Display order for version-match categories in the properties panel."
  [:exact :compatible :incompatible :unknown])

(def ^:private match-labels
  "Human-readable labels for each version-match category."
  {:exact "Exact"
   :compatible "Compatible"
   :incompatible "Incompatible"
   :unknown "Unknown"})

(def ^:private match-text-classes
  "Tailwind text color classes for each version-match category."
  {:exact "text-slate-800"
   :compatible "text-green-600"
   :incompatible "text-red-600"
   :unknown "text-yellow-600"})

(defn- count-by-match
  "Counts connections by version-match category.
  Returns a map of category keyword to count."
  [connections]
  (frequencies
   (map (fn [{:keys [requested-version resolved-version]}]
          (layout/version-match requested-version resolved-version))
        connections)))

(defn- render-match-counts
  "Renders a compact list of non-zero version-match category counts."
  [counts-by-match]
  [:div {:class "space-y-1"}
   (for [match match-order
         :let [n (get counts-by-match match 0)]
         :when (pos? n)]
     [:div {:class (str "text-sm " (match-text-classes match))}
      (str n " " (string/lower-case (match-labels match)))])])

(defn- repository-link
  "The link to the artifact's page in its package repository, as {:title :label :url}."
  [name version]
  (let [[group artifact] (string/split name #"/" 2)]
    {:title "Maven Repository"
     :label "mvnrepository.com"
     :url   (str "https://mvnrepository.com/artifact/" group "/" (or artifact group) "/" version)}))

(defn- artifact-details
  "Descriptive details of an artifact for the properties panel: :description, :url, :licenses,
  :jar-size, and :link (see repository-link).

  A reader may supply :metadata and :link with the artifact (npm does); otherwise the
  artifact is assumed to be a Maven artifact, described by its POM in the local repository."
  [db key name version]
  (let [{:keys [metadata link]} (deps/artifact-info db key)]
    (if (or metadata link)
      (cond-> (or metadata {})
        link (assoc :link link))
      (let [{:keys [description url] :as pom-metadata} (pom/pom-metadata key version)]
        (cond-> pom-metadata
          (or description url) (assoc :link (repository-link name version)))))))

(defn- render-properties-panel
  "Renders an overlay panel on the right side of the dep-viewer showing
  details for the currently selected artifact: full name, version, and
  dependencies/dependants broken down by version-match category.
  db should be the already-filtered active database.
  tab-roots is a set of artifact keys that already have open tabs.
  hidden-libs is the current tab's set of hidden artifact keys.
  dependency-data is the full (unfiltered) data, needed by Hide/Show."
  [cursor db selected-box tab-roots hidden-libs dependency-data]
  (let [{:keys [key name version]} selected-box
        dependencies (deps/dependencies db key)
        dependants (deps/dependants db key)
        has-tab? (contains? tab-roots key)
        {:keys [description url jar-size licenses link]} (artifact-details db key name version)]
    [:div {:class "w-80 shrink-0 bg-white border-l border-slate-200
                   flex flex-col overflow-hidden"}
     ;; Header
     [:div {:class "flex items-center justify-between px-4 py-3 border-b border-slate-100 shrink-0"}
      [:h3 {:class "font-semibold text-sm text-slate-700"} "Properties"]]
     ;; Scrollable content
     [:div {:class "px-4 py-3 space-y-4 overflow-y-auto flex-1 min-h-0"}
      ;; Full artifact name — no truncation
      [:div
       [:div {:class "text-xs font-medium text-slate-400 uppercase tracking-wide mb-1"}
        "Artifact"]
       (let [[group artifact] (string/split name #"/" 2)]
         (if artifact
           [:div {:class "text-sm break-all"}
            [:span {:class "text-slate-500"} group]
            [:span {:class "text-slate-400"} " / "]
            [:span {:class "text-slate-800 font-semibold"} artifact]]
           [:div {:class "text-sm text-slate-800 font-semibold break-all"} name]))]
      ;; Version
      [:div
       [:div {:class "text-xs font-medium text-slate-400 uppercase tracking-wide mb-1"}
        "Version"]
       [:div {:class "text-sm text-slate-800 font-mono break-all"} version]]
      ;; Size: the artifact's own size and its footprint (with all transitive
      ;; dependencies). Falls back to the JAR size from the local Maven repo
      ;; when the dependency data carries no sizes.
      (if (:footprint selected-box)
        [:div
         [:div {:class "text-xs font-medium text-slate-400 uppercase tracking-wide mb-1"}
          "Size"]
         [:div {:class "text-sm text-slate-800"}
          (or (size/format-size (:size selected-box)) "unknown")
          [:span {:class "text-xs text-slate-400 ml-1"}
           (if (= key 'ROOT) "project files" "this artifact")]]
         ;; With no visible dependencies the footprint is just the size, so omit it
         (when (seq dependencies)
           [:div {:class "text-sm text-slate-800"}
            (size/format-size (:footprint selected-box))
            [:span {:class "text-xs text-slate-400 ml-1"} "with dependencies"]])
         [:div {:class "mt-1.5"} (render-size-bar selected-box)]]
        (when jar-size
          [:div
           [:div {:class "text-xs font-medium text-slate-400 uppercase tracking-wide mb-1"}
            "JAR Size"]
           [:div {:class "text-sm text-slate-800"} jar-size]]))
      ;; Description from POM
      (when description
        [:div
         [:div {:class "text-xs font-medium text-slate-400 uppercase tracking-wide mb-1"}
          "Description"]
         [:div {:class "text-sm text-slate-600"} description]])
      ;; License from POM
      (when (seq licenses)
        [:div
         [:div {:class "text-xs font-medium text-slate-400 uppercase tracking-wide mb-1"}
          "License"]
         (for [{:keys [name url]} licenses]
           (if url
             [:div
              [:a {:class "text-sm text-blue-600 hover:text-blue-800 hover:underline"
                   :href url
                   :target "_blank"
                   :rel "noopener noreferrer"}
               name]]
             [:div {:class "text-sm text-slate-800"} name]))])
      ;; Homepage URL from POM
      (when url
        [:div
         [:div {:class "text-xs font-medium text-slate-400 uppercase tracking-wide mb-1"}
          "Homepage"]
         [:a {:class "text-sm text-blue-600 hover:text-blue-800 hover:underline break-all"
              :href url
              :target "_blank"
              :rel "noopener noreferrer"}
          url]])
      ;; Link to the package repository (Maven Repository, npm)
      (when link
        [:div
         [:div {:class "text-xs font-medium text-slate-400 uppercase tracking-wide mb-1"}
          (:title link)]
         [:a {:class "text-sm text-blue-600 hover:text-blue-800 hover:underline"
              :href (:url link)
              :target "_blank"
              :rel "noopener noreferrer"}
          (:label link)]])
      ;; Action buttons row
      [:div {:class "flex gap-2"}
       ;; Open in new tab
       [:button {:class (str "btn btn-sm btn-outline gap-1 "
                             (when has-tab? "btn-disabled"))
                 :disabled has-tab?
                 :data-on:click (when-not has-tab?
                                  (h/action (open-tab! cursor db key)))}
        [:svg {:class "w-4 h-4" :viewBox "0 0 12 12" :fill "none"
               :stroke "currentColor" :stroke-width "1.5" :stroke-linecap "round"
               :xmlns "http://www.w3.org/2000/svg"}
         [:path {:d "M6 2v8M2 6h8"}]]
        "Open in new tab"]
       ;; Hide/Show button — not shown for ROOT
       (when (not= key 'ROOT)
         (let [is-hidden? (contains? hidden-libs key)]
           [:button {:class "btn btn-sm btn-outline gap-1"
                     :data-on:click
                     (h/action
                      (update-visibility!
                       cursor dependency-data
                       (fn [{:keys [hidden-libs] :as view}]
                         (assoc view
                                :hidden-libs (if (contains? hidden-libs key)
                                               (disj hidden-libs key)
                                               (conj hidden-libs key))))))}
            (if is-hidden?
              ;; Eye icon — show / unhide
              (list [:svg {:class "w-4 h-4" :viewBox "0 0 20 20" :fill "currentColor"
                           :xmlns "http://www.w3.org/2000/svg"}
                     [:path {:d "M10 12.5a2.5 2.5 0 100-5 2.5 2.5 0 000 5z"}]
                     [:path {:fill-rule "evenodd" :clip-rule "evenodd"
                             :d "M.664 10.59a1.651 1.651 0 010-1.186A10.004 10.004 0 0110 3c4.257 0 7.893 2.66 9.336 6.41.147.381.146.804 0 1.186A10.004 10.004 0 0110 17c-4.257 0-7.893-2.66-9.336-6.41z"}]]
                    "Show")
              ;; Eye-slash icon — hide
              (list [:svg {:class "w-4 h-4" :viewBox "0 0 20 20" :fill "currentColor"
                           :xmlns "http://www.w3.org/2000/svg"}
                     [:path {:fill-rule "evenodd" :clip-rule "evenodd"
                             :d "M3.28 2.22a.75.75 0 00-1.06 1.06l14.5 14.5a.75.75 0 101.06-1.06l-1.745-1.745a10.029 10.029 0 003.3-4.38 1.651 1.651 0 000-1.185A10.004 10.004 0 009.999 3a9.956 9.956 0 00-4.744 1.194L3.28 2.22zM7.752 6.69l1.092 1.092a2.5 2.5 0 013.374 3.373l1.091 1.092a4 4 0 00-5.557-5.557z"}]
                     [:path {:d "M10.748 13.93l2.523 2.523a9.987 9.987 0 01-3.27.547c-4.258 0-7.512-2.687-8.777-6.061a1.651 1.651 0 010-1.184A9.95 9.95 0 015.748 5.37L7.133 6.755c-.346.069-.679.171-.99.302a2.5 2.5 0 01-.663 3.469 2.5 2.5 0 012.5 2.5c0 .173-.017.342-.05.506l1.818 1.818z"}]]
                    "Hide"))]))]
      ;; Dependencies section
      [:div
       [:div {:class "text-xs font-medium text-slate-400 uppercase tracking-wide mb-2"}
        (str "Dependencies (" (count dependencies) ")")]
       (if (seq dependencies)
         (render-match-counts (count-by-match dependencies))
         [:div {:class "text-sm text-slate-400 italic"} "None"])]
      ;; Dependants section
      [:div
       [:div {:class "text-xs font-medium text-slate-400 uppercase tracking-wide mb-2"}
        (str "Dependants (" (count dependants) ")")]
       (if (seq dependants)
         (render-match-counts (count-by-match dependants))
         [:div {:class "text-sm text-slate-400 italic"} "None"])]]]))

;; --- Page Rendering ---

(defn- render-tab
  "Renders a single tab button. The ROOT tab (id 0) has no close button."
  [cursor {:keys [id label]} active?]
  [:div {:class (str "flex items-center gap-1 px-3 py-1 text-sm rounded-t border-b-2 "
                     "whitespace-nowrap cursor-pointer select-none "
                     (if active?
                       "border-blue-500 bg-blue-50 text-blue-700 font-semibold"
                       "border-transparent text-slate-500 hover:text-blue-500 hover:bg-slate-50"))
         :data-on:click (h/action (select-tab! cursor id))}
   [:span label]
   ;; Close button (not for root tab)
   (when (pos? id)
     [:button {:class (str "ml-1 w-4 h-4 rounded-full text-xs leading-none "
                           "flex items-center justify-center "
                           "hover:bg-red-100 hover:text-red-600 transition-colors")
               :title "Close tab"
               :data-on:click__stop (h/action (close-tab! cursor id))}
      "×"])])

(defn- render-toolbar
  "Renders the top toolbar with navigation controls, tabs, and artifact search."
  [cursor db]
  (let [state @cursor
        view (active-view state)
        tab-root (active-tab-root state)
        selected (:selected view)
        tabs (:tabs state)
        active-id (:active-tab state)]
    [:div {:class "bg-white border-b border-slate-200 shadow-sm px-4 py-2 flex items-center gap-3 shrink-0 z-20 relative"}
     ;; Home button — navigates to the root artifact of the active tab
     [:button.btn.btn-square.btn-sm.tooltip.tooltip-bottom
      {:disabled (= selected tab-root)
       :data-accel "h"
       :data-preserve-attr "data-tip"
       :data-on:click (h/action
                       (let [root (active-tab-root @cursor)]
                         (navigate! cursor root)))}
      ;; Home icon (SVG)
      [:svg {:class "w-5 h-5" :viewBox "0 0 20 20" :fill "currentColor"
             :xmlns "http://www.w3.org/2000/svg"}
       [:path {:fill-rule "evenodd" :clip-rule "evenodd"
               :d "M9.293 2.293a1 1 0 011.414 0l7 7A1 1 0 0117 11h-1v6a1 1 0 01-1 1h-2a1 1 0 01-1-1v-3a1 1 0 00-1-1H9a1 1 0 00-1 1v3a1 1 0 01-1 1H5a1 1 0 01-1-1v-6H3a1 1 0 01-.707-1.707l7-7z"}]]]
     ;; Back button — per-tab navigation history
     [:button.btn.btn-square.btn-sm.tooltip.tooltip-bottom
      {:disabled (empty? (:nav-history view))
       :data-accel "b"
       :data-preserve-attr "data-tip"
       :data-on:click (h/action
                       (navigate-back! cursor))}
      ;; Back arrow icon (SVG)
      [:svg {:class "w-5 h-5" :viewBox "0 0 20 20" :fill "currentColor"
             :xmlns "http://www.w3.org/2000/svg"}
       [:path {:fill-rule "evenodd" :clip-rule "evenodd"
               :d "M17 10a.75.75 0 01-.75.75H5.612l4.158 3.96a.75.75 0 11-1.04 1.08l-5.5-5.25a.75.75 0 010-1.08l5.5-5.25a.75.75 0 111.04 1.08L5.612 9.25H16.25A.75.75 0 0117 10z"}]]]

     ;; Separator
     [:div {:class "w-px h-6 bg-slate-200"}]

     ;; Tabs — ROOT tab is fixed, others scroll horizontally
     [:div {:class "flex items-center gap-1 min-w-0 flex-1"}
      ;; ROOT tab (always visible, never scrolls)
      (render-tab cursor (first tabs) (zero? active-id))
      ;; Other tabs in a scrollable container
      (when (> (count tabs) 1)
        [:div {:class "flex items-center gap-1 overflow-x-auto min-w-0"}
         (for [tab (rest tabs)]
           (render-tab cursor tab (= (:id tab) active-id)))])]

     ;; Artifact search
     (let [search (h/tab-cursor :search "")]
       [:div.relative.shrink-0
        ;; NOTE: No accelerator tooltip for the text field because it would be active
        ;; anytime the field was focused, which is too much.
        [:input {:id "artifact-search"
                 :class "w-64 px-3 py-1.5 text-sm border border-slate-300 rounded-lg
                         focus:outline-none focus:ring-2 focus:ring-blue-300 focus:border-blue-400"
                 :type "text"
                 :placeholder "Search..."
                 :data-accel "f"
                 :list "artifact-list"
                 :value @search
                 ;; Idiomorph preserves focused input values, so we need both:
                 ;; - server-side reset! to keep cursor state clean
                 ;; - client-side el.value/blur to clear the visible input immediately
                 :data-on:change (str (h/action
                                       (when-let [k (deps/find-artifact db $value)]
                                         (navigate! cursor k))
                                       (reset! search ""))
                                      "; el.value = ''; el.blur()")
                 ;; Enter: find first substring match and navigate to it
                 :data-on:keydown
                 (str "if (evt.key === 'Enter') { evt.preventDefault(); "
                      (h/action (when-let [found (deps/find-artifact db $value)]
                                  (navigate! cursor found))
                                (reset! search ""))
                      "; el.value = ''; el.blur() }")}]
        ;; Datalist provides browser-native autocomplete using artifact labels
        [:datalist {:id "artifact-list"}
         (for [k (sort (deps/artifact-keys db))
               :let [label (:label (deps/artifact-info db k))]]
           [:option {:value label}])]])]))

;; --- Floating Action Button (Settings) ---

(defn- render-fab
  "Renders a floating action button in the bottom-right corner that opens a
  settings menu with display option toggles.

  'View Hidden' is a per-tab server-side toggle. Flipping it changes which db
  the tab renders (see `visible-db`) and, via `update-visibility!`, falls back
  to the most recent visible artifact if the selection would no longer be visible.

  'Fade Exact Connections' is a client-side toggle bound to a Datastar signal
  that adds a CSS class to dim exact-match arrows — no server round-trip."
  [cursor dependency-data]
  (let [show-hidden? (:show-hidden? (active-view @cursor))]
    [:div {:class "fixed bottom-6 right-6 z-30"}
     [:div {:class "dropdown dropdown-top dropdown-end"}
      [:div {:tabindex "0"
             :role "button"
             :class "btn btn-circle btn-primary shadow-lg"}
     ;; Settings gear icon
       [:svg {:class "w-5 h-5" :viewBox "0 0 20 20" :fill "currentColor"
              :xmlns "http://www.w3.org/2000/svg"}
        [:path {:fill-rule "evenodd" :clip-rule "evenodd"
                :d "M11.49 3.17c-.38-1.56-2.6-1.56-2.98 0a1.532 1.532 0 01-2.286.948c-1.372-.836-2.942.734-2.106 2.106.54.886.061 2.042-.947 2.287-1.561.379-1.561 2.6 0 2.978a1.532 1.532 0 01.947 2.287c-.836 1.372.734 2.942 2.106 2.106a1.532 1.532 0 012.287.947c.379 1.561 2.6 1.561 2.978 0a1.533 1.533 0 012.287-.947c1.372.836 2.942-.734 2.106-2.106a1.533 1.533 0 01.947-2.287c1.561-.379 1.561-2.6 0-2.978a1.532 1.532 0 01-.947-2.287c.836-1.372-.734-2.942-2.106-2.106a1.532 1.532 0 01-2.287-.947zM10 13a3 3 0 100-6 3 3 0 000 6z"}]]]
      [:div {:tabindex "0"
             :class "dropdown-content z-[1] menu mb-2 p-3 shadow-lg bg-base-100 rounded-box w-64 border border-base-300"}
       [:div {:class "text-xs font-semibold text-slate-400 uppercase tracking-wide mb-2 px-1"}
        "Display Options"]
     ;; View Hidden — server-side toggle, per-tab.
       [:label {:class "label cursor-pointer gap-3 px-1 py-2 rounded hover:bg-base-200"}
        [:span {:class "label-text text-sm"} "View Hidden"]
        [:input {:type "checkbox"
                 :class "toggle toggle-primary toggle-sm"
                 :checked show-hidden?
                 :data-on:change
                 (h/action
                  (update-visibility!
                   cursor dependency-data
                   (fn [{:keys [show-hidden?] :as view}]
                     (assoc view :show-hidden? (not show-hidden?)))))}]]
       ;; Fade exact connections — purely client-side signal
       [:label {:class "label cursor-pointer gap-3 px-1 py-2 rounded hover:bg-base-200"}
        [:span {:class "label-text text-sm"} "Fade Exact Connections"]
        [:input {:type "checkbox"
                 :class "toggle toggle-primary toggle-sm"
                 :data-bind "fadeExactConnections"}]]]]]))

(defn home-page [req]
  (let [dependency-data (:dependency-data @(:hyper/app-state req))
        root-label (or (get-in dependency-data ['ROOT :label]) "ROOT")
        view-cursor (h/tab-cursor :view
                                  {:tabs [{:id 0 :root 'ROOT :label root-label}]
                                   :active-tab 0
                                   :next-id 1
                                   :tab-history [0]
                                   :views {0 {:selected 'ROOT
                                              :nav-history []
                                              :hidden-libs layout/default-hidden-libs
                                              :show-hidden? false}}
                                   :footer-popup nil})
        state @view-cursor
        view (active-view state)
        {:keys [selected hidden-libs show-hidden?]} view
        ;; Derived (memoized), not stored in the cursor: render must stay pure.
        active-db (visible-db dependency-data hidden-libs show-hidden?)
        tab-roots (tab-root-set state)
        ;; Every box is laid out; the side columns scroll natively in the browser.
        layout-data (layout/compute-layout active-db selected)]
    ;; Full-viewport flex column: toolbar on top, content fills the rest
    [:div {:class "h-screen flex flex-col bg-slate-100"}
     ;; Toolbar with nav buttons, tabs, and search
     (render-toolbar view-cursor active-db)

     ;; Content area fills remaining space; dep-viewer and properties panel sit side by side.
     [:div {:class "flex-1 min-h-0 flex"}

      ;; Dependency graph — fills available width next to properties panel.
      ;; data-draw-arrows passes connection JSON to the client-side arrow plugin.
      ;; The padding leaves room, outside the columns, for their scrollbars (see
      ;; render-column). Columns keep their 280px; the spacers between them are
      ;; what shrinks (from 120px to 40px) when the window is narrow.
      [:div {:id "dep-viewer"
             :class "flex-1 min-w-0 relative flex justify-center overflow-auto"
             :style (str "padding-left: calc(var(--sbw, 0px) + " scrollbar-clearance "px);"
                         " padding-right: calc(var(--sbw, 0px) + " scrollbar-clearance "px)")
             :data-class "{'fade-exact': $fadeExactConnections}"
             :data-draw-arrows (connections->json (:connections layout-data)
                                                  (:id (:selected-box layout-data))
                                                  (:active-tab state))}
       ;; Empty SVG container — client-side JS populates arrow paths
       [:svg {:id "arrow-overlay"
              :class "absolute inset-0 pointer-events-none"
              :width "100%"
              :height "100%"
              :xmlns "http://www.w3.org/2000/svg"
              :data-ignore-morph true}]

       ;; Left column: dependants
       (render-column (:left layout-data) :left selected view-cursor)

       [:div {:class "shrink basis-[120px] min-w-[40px]"}]

       ;; Center: selected artifact
       [:div {:class "relative flex flex-col justify-center w-[280px] shrink-0 h-full"}
        (render-box (:selected-box layout-data) true (h/action))]

       [:div {:class "shrink basis-[120px] min-w-[40px]"}]

       ;; Right column: dependencies
       (render-column (:right layout-data) :right selected view-cursor)]

      ;; Properties panel — fixed-width sidebar on the right
      (render-properties-panel view-cursor active-db (:selected-box layout-data) tab-roots hidden-libs
                               dependency-data)]

     ;; Footer with summary statistics and optional category popup
     (render-footer view-cursor active-db)

     ;; Floating action button — settings menu (bottom-right corner)
     (render-fab view-cursor dependency-data)

     ;; Disconnect modal — invisible by default, revealed by client-side JS.
     ;; data-ignore-morph prevents Datastar's DOM morph from reverting the
     ;; visibility change after a server re-render.
     ;; data-signals__ifmissing declares the fadeExactConnections signal only
     ;; on first mount; subsequent renders leave the current value untouched.
     ;; data-ignore-morph gives an extra guarantee that this element is never
     ;; re-processed by Datastar's morph pass.
     [:div {:id "modal-container" :data-ignore-morph true
            :data-signals__ifmissing "{fadeExactConnections: false}"}
      [:div {:id "disconnect-modal" :class "modal"}
       [:div {:class "modal-box text-center"}
        [:p {:class "text-lg"} "You may close this window now."]]
       [:div {:class "modal-backdrop"}]]]]))
