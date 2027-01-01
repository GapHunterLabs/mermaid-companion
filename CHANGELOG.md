<!-- Keep a Changelog guide -> https://keepachangelog.com -->

# Mermaid Companion Changelog

## [Unreleased]

## [2027.1.0]

### Changed

- **Expect one diff in Git for each exported image.** The first time this
  version writes an SVG or PNG you already had, the file changes even if
  the diagram didn't: it gains a fingerprint of the diagram text, which
  is what the new check for stale exports reads. The fingerprint doesn't
  change what the image shows. It happens once per file. To have it all
  in a single commit, run "Export Mermaid Diagrams..." on the folders
  where you keep exports.
- **Export on Save works without the Preview (Pro).** It no longer needs
  the Preview tab to have been opened: a hidden page draws the diagram.

### Added

- **Compare a diagram with any branch, tag or commit (Pro).** "Compare
  Diagram with Branch or Revision..." draws the two versions side by side,
  with a list of the branches, the tags and the last commits of the file.
  Pick another one and it is drawn in the same dialog, with added, removed
  and changed nodes outlined. "Other Revision..." takes any name Git knows,
  such as `v1.2` or `HEAD~3`. When the file isn't in the version you pick,
  the whole diagram is shown as new; a file that had another name then counts
  as not being there. It uses the Git plugin and the Git executable of the
  IDE.
- **Find the exports a diagram left behind (Pro).** When an SVG or PNG was
  exported from an earlier version of a diagram, a line on top of the
  `.mmd` or Markdown file names it, with a link that exports it again.
  Nothing is drawn to know it: each exported file now carries a
  fingerprint (SHA-256) of the text it was drawn from, never the text. An
  export without a fingerprint can't be told, so nothing is said about it.
- **Check every diagram of a project (Pro).** Tools | "Check Mermaid
  Diagrams" draws every `.mmd` and `.mermaid` file and every mermaid
  block of the Markdown files with the bundled mermaid.js, all 32 types,
  and lists the ones that can't be drawn. Double-click one to open its
  line. In the Project view it checks only what you selected. It writes
  no files.
- **The stale export check in CI (Pro).** Tools | "Add Mermaid Export Check for
  CI..." saves `check_mermaid_exports.py`, a script that fails when an
  export is behind its diagram. It needs Python 3.8 and nothing else.
- **A project can ask for its exports (Pro).** With
  `"exports": { "formats": ["svg"], "folders": ["docs"] }` in
  `.mermaid-theme.json`, every `.mmd` and `.mermaid` file in those folders
  is exported on save, and the check for CI also fails when one is
  missing. An image without a fingerprint is never overwritten on the
  project's account: export it once by hand, and it is kept up to date
  from then on.

### Fixed

- **The error bar names the right line.** In a diagram with comments,
  directives or a front matter, the preview named a line above the one
  that fails, because mermaid.js counts the lines after taking those out.
  The same goes for the messages of an export that fails, which in a
  Markdown file count from the start of the block.

## [2026.5.2]

### Fixed

- **An IDE error when another Mermaid plugin is installed.** This plugin
  named its editor colors `MERMAID_DIAGRAM_TYPE`, `MERMAID_ARROW` and so
  on. Those names are shared by the whole IDE, and other Mermaid plugins
  use some of them with other defaults, so the IDE reported
  "was already registered with the other fallback attribute key". The names
  now carry the name of this plugin. If you had changed a color under
  Settings | Editor | Color Scheme | Mermaid Companion, set it again.

## [2026.5.1]

### Fixed

- **A diagram could name a resource on the web and have the preview request
  it.** The page that the preview, the exports and the compare dialog render
  in now blocks every network request, so an image shape, an `<img>` in a
  label, a `url()` in the theme CSS or a `<video>` element is never fetched.
  A remote image shows as missing.
- **Two files that export to the same file no longer overwrite each
  other.** `flow.mmd` and `flow.mermaid` both export to `flow.svg`, and
  `doc.md` and `doc.markdown` both to `doc-mermaid-1.svg` and
  `doc.rendered.md`. A batch export now gives the file to the first source
  and lists the other in its summary, and a Markdown copy only links to
  the images of its own blocks. Export on Save writes neither file's export
  and says which other file is in the way.
- **Exports are readable like any other new file on Linux and macOS.**
  Export on Save and the batch export wrote through a temporary file that
  only its owner could read, and the export kept that mode. A new export
  now gets the folder's usual permissions, and a rewritten one keeps its
  own.
- **Compare Diagram checks for JCEF before it opens**, as the preview and
  the batch export already did, and says so in an IDE build without it.
- **The compare dialog and the hidden page that renders exports block new
  windows**, as the preview does.
- **Copy as SVG checks the license when the SVG arrives**, as saving an
  SVG already did, and not only when the toolbar button is pressed.
- **A PNG export stops at 40 million pixels**, as a copied PNG already
  did. A larger one was drawn on a canvas of up to about 1 GB. The message
  now says why, and suggests 1x in PNG Options when 1x would fit.
- **An unchanged gantt chart exports the same way all day.** Its
  "today" line was drawn at the current time, so every export differed
  and Export on Save rewrote the file on each save. In an export the line
  now sits at the start of the day; add `todayMarker off` to leave it
  out.
- **The batch export no longer holds up the IDE while it looks for
  files.** It walks the selection in the background, with a progress bar
  that can cancel it, and its summary names the files it leaves out for
  being over 1 MB, which it used to skip without a word.

### Changed

- **The rating prompt counts diagrams shown, not render attempts.** A
  diagram that fails to render, or the same diagram drawn again for a new
  theme, look or layout, no longer counts toward it.

## [2026.5.0]

### Added

- **Mermaid blocks in Markdown:** ```` ```mermaid ```` blocks get colors,
  syntax validation and completion, and "Open Mermaid Block in Preview" in
  the editor's context menu shows a block in the preview.
- **Completion:** the diagram type, the keywords of the current type, the
  ids already used, the 53 node shapes of mermaid.js and configuration keys
  and values.
- **File | New | Mermaid Diagram:** a template for each of the 32 diagram
  types, each one rendered with the bundled mermaid.js before release.
- **Structure view, Highlight Usages and Rename** for node ids. Labels,
  messages and styling statements are never touched.
- **Ten newer diagram types** are recognized and colored: use case, Venn,
  Ishikawa, Wardley map, tree view, railroad, swimlane, Cynefin, event model
  and agent flow.
- **Pro:** a project theme in `.mermaid-theme.json`, the layout engine
  (Dagre, ELK or Layered), higher size limits (up to 5,000 edges and
  1,000,000 characters), "Export Mermaid Diagrams..." for every diagram of a
  selection with optional Markdown copies that show the images, and "Compare
  Diagram" with the last commit or another file, side by side, with added,
  removed and changed nodes outlined.

### Changed

- New plugin icon, in light and dark versions.
- The bundled mermaid.js is now 12.4.1. Diagrams keep the Dagre layout they
  had: mermaid.js 12 would otherwise lay them out with ELK and move every
  existing diagram.

### Fixed

- The rating prompt now really deletes the list of file paths and lines
  that versions before 2026.2.0 kept in the IDE's local settings. 2026.2.0
  to 2026.4.0 said they deleted it, but the call they used doesn't remove a
  list, so it stayed on disk. It never left your machine.
- Findings reported at the same moment from several editors are each
  counted once, the rating prompt shows only once, and after 500 counted
  findings the counter stops instead of starting over.
- A use case diagram's relations were reported as unmatched brackets: a
  diagram type the checker didn't know got the flowchart rules. Every type
  mermaid.js detects is now left unchecked unless the checker knows its
  grammar.

## [2026.4.0]

### Added

- **Click a shape in the preview to jump to its line:** flowchart nodes and
  subgraphs, classes, states and their notes, ER entities, requirements,
  mindmap nodes and sequence participants. A drag still pans; a name that
  can't be found is reported in the status bar.
- **Copy menu:** PNG at 1x or 2x and a Markdown code block (free), PNG at 3x
  and SVG markup (Pro). A PNG over 40 megapixels is refused instead of
  filling the clipboard.
- **PNG Options:** 1x or 2x for export and copy (free); 3x and a transparent
  background (Pro).
- **Keyword colors for every diagram type**, a color for the word that opens
  the diagram, and a "Mermaid Companion" page in the color scheme settings.
  A word is colored only in the diagram types that use it.
- **Pro:** three theme presets (High Contrast, Blueprint, Monochrome), six
  more of mermaid.js's own themes (Neo, Neo Dark, Redux, Redux Dark, Redux
  Color, Redux Dark Color), and diagram looks (Classic, Hand-Drawn, Neo).
  Installations that kept the diagram themes get these too.

### Fixed

- **A link in a diagram (`click A "https://..."`) opened the web page inside
  the preview**, a network request the privacy policy says the plugin never
  makes. The preview now never follows a link, never loads another page and
  never opens a window.
- **Exports of an unchanged diagram could differ between saves.** Every
  export now renders in a page of its own, so Export on Save leaves an
  unchanged diagram's SVG and PNG, and your Git history, alone. The one
  exception is a gitGraph commit without an `id:`.
- Ids that mermaid.js generates for icons are numbered in order in SVG
  exports, so they no longer change from one export to the next.

### Changed

- The plugin description and README list the free and Pro features of this
  version.
- The IDE's standard error reporter is registered: an error or a UI freeze
  in this plugin can be sent to JetBrains Marketplace, only when you choose
  to send it. `PRIVACY.md` describes what such a report contains.

## [2026.3.0]

### Changed

- **SVG export is now part of Mermaid Companion Pro; PNG export is free
  again.** Any installation that runs this version or a later one before
  November 9, 2026 keeps SVG export without a license. Diagram themes
  keep their own existing date (November 2, 2026, set in 2026.2.0) and
  stay unaffected by this change. Syntax validation, the preview with
  zoom and pan, and PNG export stay free.
- The plugin description and `PRIVACY.md` reflect both dates.

## [2026.2.0]

### Changed

- **PNG export and diagram themes are now part of Mermaid Companion Pro.** Any
  installation that runs this version or a later one before November 2, 2026
  keeps both without a license. Syntax validation, the preview with zoom and
  pan, and SVG export stay free.
- The plugin description lists the free and the Pro features separately.
- The rating prompt's local counter keeps one-way fingerprints of findings
  instead of their file paths, and deletes the list that earlier versions
  kept.
- `PRIVACY.md` describes the values the plugin keeps in the IDE's local
  settings.

## [2026.1.1]

### Changed

- Build hardening for the Pro license check: code used only to test the
  Pro features during development is no longer part of the published
  plugin. Nothing changes in how the plugin works.

## [2026.1.0]

### Added

- **Mermaid Companion Pro** (optional paid tier; everything that was free
  stays free): **Export on Save** keeps a diagram's SVG and/or PNG export
  up to date every time you save the file, written next to it under the
  same name the manual export suggests. A diagram that doesn't render
  leaves the existing exports untouched, and an unchanged diagram leaves
  the files alone. "Sync Now" in the Preview toolbar updates them on
  demand.

### Fixed

- Review/star CTA now links to this plugin's own Marketplace reviews page
  instead of the vendor's generic plugin list.
- A diagram that doesn't parse no longer leaves mermaid's own "Syntax error"
  graphic behind in the Preview -- one more for every pause while typing an
  invalid diagram. The error is shown in the bar above the last good render,
  as before.
- The Export on Save message ("Turn on SVG or PNG first", "Pro feature") no
  longer stays in the toolbar after you turn a format on or off.

## [0.2.0]

### Added

- Zoom and pan in the Preview tab: Ctrl+mouse wheel (or trackpad pinch)
  zooms around the cursor, dragging or scrolling pans, double-click or
  "Fit Diagram" shows the whole diagram, and "Actual Size" goes back to
  100%. The current zoom level is shown in the toolbar, and editing the
  diagram keeps your zoom and position.
- Diagram theme picker in the Preview toolbar -- Default, Neutral
  (printable), Forest, Dark -- independent of the IDE's editor theme,
  remembered across sessions.
- Export the rendered diagram as SVG or PNG (2x resolution), saved next to
  the source file by default.
- A diagram that stops parsing while you type no longer blanks the
  preview: the last good render stays on screen, with the error shown
  above it.
- Works alongside JetBrains's own Mermaid plugin (bundled with IntelliJ
  IDEA from 2026.2). When both are installed, the platform gives
  .mmd/.mermaid files to this plugin, which can hide the bundled editor's
  completion, formatting and rename. Mermaid Companion now asks once which
  editor should own those files; nothing changes without your click, and
  Tools | "Edit Mermaid Files with ..." switches back and forth at any
  time. The Preview tab (zoom, themes, export) stays available with either
  editor.

### Fixed

- On IntelliJ IDEA 2026.2 and later the Preview tab didn't open at all:
  2026.2 moved the embedded browser (JCEF) into its own bundled plugin,
  which Mermaid Companion now declares as a dependency. If the embedded
  browser still can't be reached, the tab now shows a message instead of
  silently not appearing.
- Opening a .mmd file could freeze the IDE for several seconds: the
  preview's embedded browser was started, and mermaid.js read, as soon as
  the file opened, even with the Text tab in front. The browser now starts
  the first time you open the Preview tab, and mermaid.js is read in the
  background.
- The README said the preview needed no custom pan/zoom because
  "mermaid.js already has its own". It doesn't -- the preview had no zoom
  or pan at all until this release.

## [0.1.3]

### Added

- Review/star CTA: after 10 distinct real signals of use -- either a
  real syntax error found by the annotator, or a successful diagram
  render in the Preview tab -- a one-time notification asks whether to
  rate the plugin on Marketplace, with a permanent "Don't ask again"
  option.

## [0.1.2] - 2026-08-09

### Fixed

- Plugin crashed on load in IntelliJ 2026.2+ (build 262.9437.65 and
  newer): JetBrains now bundles native Mermaid support using the same
  `Mermaid` Language ID this plugin used, causing an
  `ImplementationConflictException` the moment both were installed
  together. The internal Language ID (and matching FileType name) is
  now `MermaidCompanion`, with no user-visible change (file associations,
  extensions, and the Preview tab all work exactly as before).

## [0.1.1]

### Added

- Visual diagram preview: a "Preview" tab next to the text editor renders
  the diagram live via bundled mermaid.js 11.16.1 (MIT, pinned, never
  fetched at runtime) inside a `JBCefBrowser`. Debounced re-render
  (~300ms) on edit; falls back to a plain message on IDE builds without
  JCEF support, with the rest of the plugin (lexer, highlighting, syntax
  validation) unaffected either way.

### Fixed

- Preview showing blank on first open: now waits for the `JBCefBrowser`
  page load to finish before executing the render script.

## [0.1.0]

### Added

- Syntax highlighting for Mermaid flowchart/sequence/class diagrams via a
  hand-rolled, Unicode-aware lexer.
- Known-keyword highlighting (`flowchart`, `subgraph`, `sequenceDiagram`,
  `classDiagram`, etc.).
- Real syntax validation: unterminated string literals,
  unmatched/mismatched node-shape brackets, and `subgraph` blocks missing
  their `end`.

[Unreleased]: https://github.com/GapHunterLabs/mermaid-companion/compare/2027.1.0...HEAD
[2027.1.0]: https://github.com/GapHunterLabs/mermaid-companion/compare/2026.5.2...2027.1.0
[2026.5.2]: https://github.com/GapHunterLabs/mermaid-companion/compare/2026.5.1...2026.5.2
[2026.5.1]: https://github.com/GapHunterLabs/mermaid-companion/compare/2026.5.0...2026.5.1
[2026.5.0]: https://github.com/GapHunterLabs/mermaid-companion/compare/2026.4.0...2026.5.0
[2026.4.0]: https://github.com/GapHunterLabs/mermaid-companion/compare/2026.3.0...2026.4.0
[2026.3.0]: https://github.com/GapHunterLabs/mermaid-companion/compare/2026.2.0...2026.3.0
[2026.2.0]: https://github.com/GapHunterLabs/mermaid-companion/compare/2026.1.1...2026.2.0
[2026.1.1]: https://github.com/GapHunterLabs/mermaid-companion/compare/2026.1.0...2026.1.1
[2026.1.0]: https://github.com/GapHunterLabs/mermaid-companion/compare/0.2.0...2026.1.0
[0.2.0]: https://github.com/GapHunterLabs/mermaid-companion/compare/0.1.3...0.2.0
[0.1.3]: https://github.com/GapHunterLabs/mermaid-companion/compare/0.1.2...0.1.3
[0.1.2]: https://github.com/GapHunterLabs/mermaid-companion/commits/0.1.2
[0.1.1]: https://github.com/GapHunterLabs/mermaid-companion/commits/0.1.2
[0.1.0]: https://github.com/GapHunterLabs/mermaid-companion/commits/0.1.2
