"""Checks the Pro render settings against the real bundled mermaid.js, in headless Chromium, through the plugin's
own preview page (bundled mermaid.min.js + companion-preview.js):

  layout    dagre, elk and layered each render a flowchart, and give different drawings; an unknown id is dagre
  limits    a 600-edge flowchart fails with the default maxEdges (500) and renders with 1000;
            a 60,000-character diagram fails with the default maxTextSize and renders with 100,000
  theme     a project theme recolors the diagram; an invalid one leaves the selected theme
  export    an SVG export uses the same layout as the preview

Exit code 0 when every check passes. Needs Python 3 with Playwright and its Chromium.

Usage: python -I tools/pro-config-check.py <repo-dir>
"""
import pathlib
import re
import sys
import time

from playwright.sync_api import sync_playwright

repo = pathlib.Path(sys.argv[1])
mermaid_js = (repo / "src/main/resources/mermaid/mermaid.min.js").read_text(encoding="utf-8")
companion_js = (repo / "src/main/resources/preview/companion-preview.js").read_text(encoding="utf-8")
html = ("<html><body><div id=\"error\"></div><div id=\"viewport\"><div id=\"stage\"></div></div>"
        "<script id=\"mermaid-lib\">" + mermaid_js + "</script><script>" + companion_js + "</script></body></html>")

FLOW = "flowchart TD\n  a --> b\n  a --> c\n  b --> d\n  c --> d\n  d --> e\n  b --> e\n  subgraph g\n    x --> y\n  end\n  e --> x\n"
failures = []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (" -- " + detail if detail else ""))
    if not ok:
        failures.append(name)


with sync_playwright() as pw:
    browser = pw.chromium.launch()
    page = browser.new_page(viewport={"width": 1280, "height": 800})
    page.set_content(html)
    page.evaluate("window.__msgs = []; window.gapHunterBridge = (p) => { const s = /^(\\w+:)@(\\d+)@/.exec(p); window.__msgs.push(s ? s[1] + p.slice(s[0].length + Number(s[2])) : p); };")
    state = {"token": 0}

    def render(text):
        state["token"] += 1
        k = state["token"]
        start = page.evaluate("window.__msgs.length")
        page.evaluate("([t, k]) => window.gapHunterRender(t, k)", [text, k])
        deadline = time.time() + 60
        while time.time() < deadline:
            for m in page.evaluate(f"window.__msgs.slice({start})"):
                if isinstance(m, str) and (m.startswith(f"rendered:{k}") or m.startswith(f"renderfailed:{k}")):
                    return m.startswith("rendered:"), page.evaluate("document.getElementById('stage').innerHTML")
            page.wait_for_timeout(25)
        return False, ""

    def positions(svg):
        return re.findall(r'transform="translate\(([-\d.]+), ?([-\d.]+)\)"', svg)[:12]

    drawings = {}
    for layout in ["dagre", "elk", "layered"]:
        page.evaluate("(l) => window.gapHunterSetLayout(l)", layout)
        ok, svg = render(FLOW)
        check(f"layout {layout} renders", ok and "<svg" in svg)
        drawings[layout] = positions(svg)
    check("elk draws differently from dagre", drawings["elk"] != drawings["dagre"])
    check("layered draws differently from dagre", drawings["layered"] != drawings["dagre"])
    page.evaluate("window.gapHunterSetLayout('no-such-layout')")
    ok, svg = render(FLOW)
    check("an unknown layout is dagre", ok and positions(svg) == drawings["dagre"])

    # Export follows the preview's layout.
    page.evaluate("window.gapHunterSetLayout('elk')")
    render(FLOW)
    start = page.evaluate("window.__msgs.length")
    page.evaluate("window.gapHunterExportSvg('sync')")
    exported = None
    deadline = time.time() + 30
    while time.time() < deadline and exported is None:
        for m in page.evaluate(f"window.__msgs.slice({start})"):
            if isinstance(m, str) and m.startswith("syncsvg:"):
                exported = m
        page.wait_for_timeout(25)
    check("SVG export uses the selected layout", exported is not None and positions(exported) == drawings["elk"])
    page.evaluate("window.gapHunterSetLayout('dagre')")

    edges = "flowchart LR\n" + "".join(f"  n{i} --> n{i + 1}\n" for i in range(600))
    ok, _ = render(edges)
    check("600 edges fail with the default limit", not ok)
    page.evaluate("window.gapHunterSetLimits({ maxEdges: 1000 })")
    ok, _ = render(edges)
    check("600 edges render with maxEdges 1000", ok)
    page.evaluate("window.gapHunterSetLimits({ maxEdges: 'oops' })")
    ok, _ = render(edges)
    check("an invalid limit falls back to the default", not ok)

    long_text = "flowchart TD\n  a[\"" + "x" * 60000 + "\"] --> b\n"
    page.evaluate("window.gapHunterSetLimits(null)")
    ok, svg = render(long_text)
    stand_in = "Maximum text size" in svg
    check("60,000 characters do not render with the default length limit", not ok or stand_in)
    page.evaluate("window.gapHunterSetLimits({ maxTextSize: 100000 })")
    ok, svg = render(long_text)
    check("60,000 characters render with maxTextSize 100000", ok and "Maximum text size" not in svg)
    page.evaluate("window.gapHunterSetLimits(null)")

    ok, plain = render(FLOW)
    page.evaluate("(j) => window.gapHunterSetProjectTheme(j)", '{"themeVariables": {"primaryColor": "#ff00aa"}}')
    ok, themed = render(FLOW)
    check("a project theme recolors the diagram", ok and "#ff00aa" in themed.lower() and "#ff00aa" not in plain.lower())
    page.evaluate("(j) => window.gapHunterSetProjectTheme(j)", "{not json")
    ok, back = render(FLOW)
    check("an invalid project theme leaves the selected theme", ok and "#ff00aa" not in back.lower())
    # Compare Diagram: marked nodes get their outline class, others don't.
    page.evaluate("window.gapHunterSetProjectTheme('')")
    page.evaluate("(j) => window.gapHunterSetMarks(j)", '{"b": "added", "c": "changed"}')
    ok, svg = render("flowchart TD\n  a --> b\n  a --> c\n")
    marked = page.evaluate("""() => Array.from(document.querySelectorAll('#stage [class*="gh-diff-"]')).map(n => n.id + ' ' + n.getAttribute('class'))""")
    check("added and changed nodes are outlined, others aren't",
          ok and len(marked) == 2 and any("flowchart-b-" in m and "gh-diff-added" in m for m in marked)
          and any("flowchart-c-" in m and "gh-diff-changed" in m for m in marked), str(marked))
    page.evaluate("window.gapHunterSetMarks('')")
    ok, svg = render("flowchart TD\n  a --> b\n")
    check("clearing the marks removes the outlines", ok and "gh-diff-" not in svg)
    ok, _ = render("sequenceDiagram\n  Alice->>Bob: hi\n")
    page.evaluate("(j) => window.gapHunterSetMarks(j)", '{"Bob": "removed"}')
    page.wait_for_timeout(1500)
    seq = page.evaluate("""() => Array.from(document.querySelectorAll('#stage .gh-diff-removed')).length""")
    check("a sequence participant can be outlined", seq >= 1, str(seq))
    browser.close()

print(f"{len(failures)} failed" if failures else "all checks passed")
sys.exit(1 if failures else 0)
