# Mermaid Companion

Mermaid diagrams in JetBrains IDEs, treated as code: a live preview, real syntax checks, and SVG/PNG exports that don't churn your git history.

![Mermaid Companion: live preview for Mermaid diagrams, and SVG/PNG exports that update on every save](docs/media/hero.gif)

## The problem it solves

A Mermaid diagram in a README or a design doc is source code. When it breaks, you usually find out in a pull request or on a published page. When you keep an exported image next to it, every re-export tends to rewrite the file even if nothing changed, and the diff becomes noise.

I built this plugin to close both gaps inside the IDE:

- errors show up in the editor as you type, and the preview keeps the last good diagram while you fix them;
- exports are rendered in a clean page every time, so the same diagram gives the same bytes (two exceptions are below), and saving an unchanged diagram leaves your git history alone.

## Install

In any IntelliJ-based IDE from 2024.3 on (IntelliJ IDEA, PyCharm, WebStorm, GoLand and the others): Settings | Plugins | Marketplace, search for "Mermaid Companion", then Install. The plugin page is at https://plugins.jetbrains.com/plugin/33340-mermaid-companion.

Open a `.mmd` or `.mermaid` file and click the "Preview" tab. To start from scratch, use File | New | Mermaid Diagram.

The preview needs the IDE's embedded browser (JCEF). Where it isn't available, the tab says so and highlighting, validation and completion keep working.

## What you get for free

- **Live preview** rendered by a bundled copy of mermaid.js 12.4.1: zoom with Ctrl+wheel or pinch, drag to pan, double-click to fit.
- **Click a shape to jump to its line:** flowchart nodes and subgraphs, classes, states, ER entities, requirements, mindmap nodes and sequence participants.
- **Real syntax validation** for flowchart, sequence and class diagrams: unterminated strings, unmatched or mismatched brackets, and subgraphs without `end`. Other diagram types get the preview with mermaid.js's own error message, and never a false error from the editor.
- **Colors for every diagram type**, completion (diagram types, keywords, node ids, the 53 node shapes, configuration keys), a structure view, Highlight Usages, and Rename for node ids that never touches labels.
- **Mermaid blocks in Markdown** get the same colors, validation and completion, and "Open Mermaid Block in Preview" shows one in the preview.
- **A template for each of the 32 diagram types** mermaid.js draws. I rendered every template with the bundled mermaid.js before shipping it.
- **Copy and export as PNG** at 1x or 2x, and copy as a Markdown code block ready to paste into a README.
- **Links stay closed.** A diagram can contain links; the preview never opens them, never leaves its page and never opens a window.

## Mermaid Companion Pro

An optional paid tier, with a free trial on JetBrains Marketplace.

- **Export on Save:** turn on SVG and/or PNG for a diagram, and each save writes `order-flow.svg` / `order-flow.png` next to `order-flow.mmd`. A diagram that doesn't render leaves the existing exports alone.
- **Stale exports, found:** when an exported image is behind its diagram, a line on top of the file names it and exports it again with one click. `check_mermaid_exports.py`, which the Tools menu adds to your project, fails a CI job for the same reason, with Python alone.
- **Export every diagram at once** from the Project view: each `.mmd` next to itself, each Markdown block as `<file>-mermaid-<n>.svg`, and optionally `<file>.rendered.md`, a copy of the document with images, for places that don't draw Mermaid (a PDF, a wiki). The summary lists what it couldn't do, by file.
- **Check every diagram of the project:** one action draws every `.mmd` file and Markdown block with the bundled mermaid.js, in all 32 types, and lists the ones that can't be drawn. Double-click one to open its line.
- **Compare two versions** of a diagram side by side: with any branch, tag or commit, or with another file. Added, removed and changed nodes are outlined.
- **A project theme** in `.mermaid-theme.json`, so a team shares one look in the preview and in every export. The same file can say which diagrams must have an export (below).
- **SVG export and copy**, 13 diagram themes and 3 looks independent of the IDE theme, the layout engine (Dagre, ELK or Layered), higher size limits, and PNG at 3x or with a transparent background.

## How it behaves: evidence and limits

- **Exports that don't churn.** Every export is rendered in a fresh page of its own. Two cases are up to mermaid.js:
  - a gitGraph whose commits have no `id:` gets random commit names on every render, so give each commit an `id:`;
  - a gantt chart draws a "today" line. In an export that line sits at the start of the day, so it moves once a day instead of on every save. Add `todayMarker off` to leave it out.
- **Two files, one export.** `flow.mmd` and `flow.mermaid` both export to `flow.svg`. The batch export gives the file to the first one and names the other in its summary, and Export on Save writes neither and says which file is in the way.
- **Network.** The plugin makes no network calls of its own, and the bundled mermaid.js is never fetched. The preview page also blocks every remote resource a diagram asks for (an image shape, an `<img>` in a label, a `url()` in `themeCSS`), so opening a diagram from someone else's repository never reaches the network. A remote image shows as missing.
- **Size.** By default mermaid.js renders diagrams of up to 50,000 characters and flowcharts of up to 500 edges. A PNG, copied or exported, is limited to 40 million pixels: past that the message suggests 1x when it fits, and SVG (Pro) has no such limit. The batch export leaves out files over 1 MB and names them in its summary.
- **What the check of every diagram covers.** It tells whether mermaid.js can draw a diagram with the settings of your preview, not whether the drawing says what you meant. It uses the text in the editor, saved or not. Folders excluded from the project, `.rendered.md` copies and files over 1 MB are left out, and the last ones are named. One run takes up to 2,000 diagrams and says how many it left. The line is the one where mermaid.js stopped reading, which for a bracket that was never closed can be further down; when it gives no line, the list points to the first line of the diagram.
- **How a stale export is found.** Each exported file carries the SHA-256 of the diagram text it was drawn from: an attribute in an SVG, a text chunk in a PNG. Line breaks, trailing spaces and empty lines at the end don't count. An image you already had gains its fingerprint the next time it is exported, so its file changes once in Git.
- **What the stale export check doesn't detect:**
  - a change of theme, look, layout or mermaid.js version: the fingerprint is only of the diagram text;
  - orphaned images: when you remove a mermaid block from a Markdown file, the image it left behind isn't reported;
  - images without a fingerprint, from another tool or from a version before this check. The script for CI counts them as "can't be told", and they fail it only when the project asks for that export.
- **Exports a project asks for.** Add this to `.mermaid-theme.json`:

  ```json
  { "exports": { "formats": ["svg"], "folders": ["docs"] } }
  ```

  Every `.mmd` and `.mermaid` file in those folders (the whole project without `folders`) is then exported on save for everyone with a Pro license, and the check for CI fails when an export is missing. Images without a fingerprint are never overwritten that way: export them once with "Export Mermaid Diagrams...".
- **In GitHub Actions**, after the checkout: `- run: python3 .github/scripts/check_mermaid_exports.py`, with the path where you saved the script. It exits with 1 when something has to be exported again, and with 2 when it couldn't check.
- **JetBrains's own Mermaid plugin** can be installed next to this one. You're asked once which editor should own `.mmd`/`.mermaid` files, and you can switch any time from the Tools menu.

Details on what is stored and what is sent are in [PRIVACY.md](PRIVACY.md). How I test each part is in [docs/TESTING.md](docs/TESTING.md).

## For teams

Pro licenses, for one developer or a whole team, are sold through JetBrains Marketplace, which handles checkout and license management: open the [Pricing tab](https://plugins.jetbrains.com/plugin/33340-mermaid-companion/pricing). For questions before buying, write to me at contact@gaphunterlabs.com.

## Support

- **Bugs and feature requests:** [GitHub Issues](https://github.com/GapHunterLabs/mermaid-companion/issues)
- **Security vulnerabilities:** report them privately as described in [SECURITY.md](SECURITY.md), not in a public issue.

## Development

```
./gradlew test           # unit tests
./gradlew test -Pstress=true --tests '*StressTest'   # stress tests, off by default
./gradlew buildPlugin    # generates build/distributions/*.zip
./gradlew verifyPlugin   # checks compatibility against real IDEs
```

## Support this project

If this tool saved you time, a star on GitHub helps other developers find it: https://github.com/GapHunterLabs/mermaid-companion

## License

The source code is licensed under the Apache License 2.0. See `LICENSE`.

The plugin published on JetBrains Marketplace is distributed under the [Gap Hunter Labs End User License Agreement](https://gaphunterlabs.com/eula/) ([Spanish](https://gaphunterlabs.com/es/eula/)). The EULA covers the paid license for the Pro features, warranty, liability and support. It does not restrict any right the Apache License gives you over the source code.

Bundles [mermaid.js](https://github.com/mermaid-js/mermaid) 12.4.1, MIT-licensed: see `src/main/resources/mermaid/LICENSE-mermaid.txt`.
