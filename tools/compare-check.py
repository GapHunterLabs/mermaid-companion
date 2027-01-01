"""Checks the two pages of the compare dialog in headless Chromium, with the plugin's real page script and mermaid.js,
when another version of the diagram is picked without closing the dialog:

  - the nodes outlined are the ones of the version on screen, and none of the version before stays outlined;
  - outlining other nodes on the same diagram doesn't move it (zoom and pan are kept);
  - a version that doesn't draw leaves the page empty, with the error, and never the version before it;
  - another version is fitted to the page again.

Exits 1 on any failure.

Usage: python -I tools/compare-check.py <repo-dir> [picture.png]
"""
import json
import pathlib
import sys
import time

from playwright.sync_api import sync_playwright

sys.stdout.reconfigure(encoding="utf-8")
repo = pathlib.Path(sys.argv[1])
picture = sys.argv[2] if len(sys.argv) > 2 else None
lib = (repo / "src/main/resources/mermaid/mermaid.min.js").read_text(encoding="utf-8")
js = (repo / "src/main/resources/preview/companion-preview.js").read_text(encoding="utf-8")
html = ('<html><head><style>html, body { margin: 0; height: 100%; overflow: hidden; }'
        '#viewport { position: absolute; inset: 0; overflow: hidden; } #stage { position: absolute; left: 0; top: 0; }'
        '</style></head><body><div id="error"></div><div id="viewport"><div id="stage"></div></div>'
        '<script id="mermaid-lib">' + lib + '</script><script>' + js + '</script></body></html>')

NOW = "flowchart TD\n  A[Order] --> B{Valid?}\n  B -->|Yes| D[Reserve]\n  D --> E[Express checkout]\n  E --> F[Ship]"
MAIN = "flowchart TD\n  A[Order] --> B{Valid?}\n  B -->|Yes| D[Reserve]\n  D --> X[Manual review]\n  X --> F[Ship]"
V1 = "flowchart LR\n  A[Order] --> F[Ship]"
BROKEN = "flowchart TD\n  A[Order --> B"

OUTLINED = """() => {
  const out = {};
  for (const kind of ['added', 'removed', 'changed'])
    for (const n of document.querySelectorAll('#stage .gh-diff-' + kind))
      (out[kind] = out[kind] || []).push((n.textContent || '').trim());
  for (const k in out) out[k] = Array.from(new Set(out[k])).filter(Boolean).sort();
  return out;
}"""
failures = []


def check(what, actual, expected):
    ok = actual == expected
    print("%s %s%s" % ("OK  " if ok else "FAIL", what, "" if ok else ": %r, expected %r" % (actual, expected)))
    if not ok:
        failures.append(what)


def settle(page):
    """Until the page says nothing new is being drawn: the last render finished or failed."""
    last, same = None, 0
    for _ in range(400):
        now = page.evaluate("document.getElementById('stage').innerHTML.length + ':' + document.getElementById('error').textContent"
                            " + ':' + document.getElementById('stage').style.transform")
        same = same + 1 if now == last else 0
        last = now
        if same >= 15:
            return
        time.sleep(0.02)


def draw(page, text, marks):
    """What the dialog does to draw another version."""
    page.evaluate("([t, m]) => { gapHunterClear(); gapHunterSetMarks(m); gapHunterRender(t); }", [text, json.dumps(marks)])
    settle(page)


def view(page):
    return page.evaluate("document.getElementById('stage').style.transform")


with sync_playwright() as pw:
    browser = pw.chromium.launch()
    before = browser.new_page(viewport={"width": 640, "height": 700})
    after = browser.new_page(viewport={"width": 640, "height": 700})
    for page in (before, after):
        page.set_content(html)
        page.evaluate("window.gapHunterBridge = () => {};")

    # Opened against the last commit: the same diagram on both sides.
    draw(before, NOW, {})
    draw(after, NOW, {})
    check("nothing is outlined when nothing changed", [before.evaluate(OUTLINED), after.evaluate(OUTLINED)], [{}, {}])

    # main is picked.
    after.evaluate("gapHunterZoom(1.3)")
    kept = view(after)
    draw(before, MAIN, {"X": "removed", "D": "changed", "F": "changed"})
    after.evaluate("(m) => gapHunterSetMarks(m)", json.dumps({"E": "added", "D": "changed", "F": "changed"}))
    settle(after)
    check("main, older side", before.evaluate(OUTLINED), {"removed": ["Manual review"], "changed": ["Reserve", "Ship"]})
    check("main, newer side", after.evaluate(OUTLINED), {"added": ["Express checkout"], "changed": ["Reserve", "Ship"]})
    check("the newer side keeps its zoom", view(after), kept)
    if picture:
        for name, page in (("before", before), ("after", after)):
            page.screenshot(path=str(pathlib.Path(picture).with_name(pathlib.Path(picture).stem + "-" + name + ".png")))

    # v1 is picked: a smaller diagram, in another direction.
    was = view(before)
    draw(before, V1, {"A": "changed", "F": "changed"})
    check("v1, older side", before.evaluate(OUTLINED), {"changed": ["Order", "Ship"]})
    check("v1 is fitted again", view(before) != was, True)

    # A version that doesn't draw.
    draw(before, BROKEN, {"A": "changed"})
    check("a version that doesn't draw shows no diagram", before.evaluate("document.querySelectorAll('#stage svg').length"), 0)
    check("and says why", before.evaluate("document.getElementById('error').textContent").startswith("Diagram error"), True)

    # Back to one that does, and then to none.
    draw(before, MAIN, {"X": "removed"})
    check("main again", before.evaluate(OUTLINED), {"removed": ["Manual review"]})
    check("without the error", before.evaluate("document.getElementById('error').textContent"), "")
    before.evaluate("gapHunterClear()")
    settle(before)
    check("emptied for a message", before.evaluate("document.getElementById('stage').innerHTML"), "")
    browser.close()

print("%d failure(s)" % len(failures))
sys.exit(1 if failures else 0)
