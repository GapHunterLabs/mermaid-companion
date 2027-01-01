#!/usr/bin/env python3
"""Tests of the export check for CI, run as a CI runs it: a process, its exit code and what it prints.

    python3 .github/ci/test_check_mermaid_exports.py
"""
import json
import pathlib
import struct
import subprocess
import sys
import tempfile
import unittest
import zlib

SCRIPT = pathlib.Path(__file__).resolve().parents[2] / "src/main/resources/ci/check_mermaid_exports.py"
sys.dont_write_bytecode = True
sys.path.insert(0, str(SCRIPT.parent))
import check_mermaid_exports as check  # noqa: E402

OLD, NOW = "flowchart TD\n  A --> B\n", "flowchart TD\n  A --> C\n"
THEME = ".mermaid-theme.json"
SVG_WANTED = json.dumps({"exports": {"formats": ["svg"]}})
DOCS_WANTED = json.dumps({"exports": {"formats": ["svg"], "folders": ["docs"]}})


def svg(source):
    return f'<svg data-mermaid-source="{check.stamp_of(source)}" id="x"><g/></svg>'


def chunk(kind, data):
    return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))


def png(source, before=b""):
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", b"\0" * 13) + before
            + chunk(b"tEXt", b"mermaid-source\0" + check.stamp_of(source).encode()) + chunk(b"IEND", b""))


class RunTest(unittest.TestCase):
    def check(self, files, code, *expected, args=(), absent=(), links=()):
        with tempfile.TemporaryDirectory() as name:
            root = pathlib.Path(name)
            for path, content in files.items():
                target = root / path
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(content if isinstance(content, bytes) else content.encode("utf-8"))
            for link in links:
                try:
                    (root / link).symlink_to(root / "nowhere")
                except OSError:
                    self.skipTest("this system doesn't let me create links")
            done = subprocess.run([sys.executable, str(SCRIPT), *args], cwd=root, capture_output=True, timeout=60)
        out = (done.stdout + done.stderr).decode("utf-8", "replace")
        self.assertNotIn("Traceback", out)
        self.assertEqual(code, done.returncode, out)
        for text in expected:
            self.assertIn(text, out)
        for text in absent:
            self.assertNotIn(text, out)

    def test_up_to_date(self):
        self.check({"docs/flow.mmd": NOW, "docs/flow.svg": svg(NOW), "docs/flow.png": png(NOW)}, 0, "2 exports up to date, 0 stale")

    def test_a_stale_export_fails_and_names_both_files(self):
        self.check({"docs/flow.mmd": NOW, "docs/flow.svg": svg(OLD)}, 1, "stale    docs/flow.svg: drawn from an earlier version of docs/flow.mmd")
        self.check({"flow.mermaid": NOW, "flow.png": png(OLD)}, 1, "stale    flow.png")
        self.check({"ñandú ☕.mmd": NOW, "ñandú ☕.svg": svg(OLD)}, 1, "1 stale")

    def test_what_git_or_an_editor_changes_does_not_count(self):
        self.check({"flow.mmd": b"\xef\xbb\xbf" + NOW.replace("\n", "\r\n").encode() + b"\r\n", "flow.svg": svg(NOW)}, 0, "1 exports up to date")
        self.check({"flow.mmd": NOW.encode("utf-16"), "flow.svg": svg(NOW)}, 0, "1 exports up to date")

    def test_what_does_not_say_is_never_called_stale(self):
        self.check({"flow.mmd": NOW, "flow.svg": "<svg id='x'/>", "flow.png": b"not a png"}, 0, "2 can't be told")
        self.check({"flow.mmd": "", "flow.svg": "", "flow.png": b""}, 0, "2 can't be told")
        self.check({"flow.mmd": b"flowchart TD\n A[\xf1]", "flow.svg": svg(OLD)}, 0, "skipped  flow.mmd")

    def test_nothing_to_compare(self):
        self.check({}, 0, "0 Mermaid")
        self.check({"flow.mmd": NOW}, 0, "1 Mermaid and Markdown files looked at: 0 exports")
        self.check({"README.rendered.md": "x"}, 0, "0 Mermaid")
        self.check({"node_modules/a/flow.mmd": NOW, "node_modules/a/flow.svg": svg(OLD)}, 0, "0 Mermaid")

    def test_markdown_blocks(self):
        text = f"a\n```mermaid\n{OLD}```\n~~~ Mermaid {{x}}\n{NOW}~~~\n"
        self.check({"README.md": text, "README-mermaid-1.svg": svg(OLD), "README-mermaid-2.svg": svg(OLD)}, 1,
                   "stale    README-mermaid-2.svg", "1 exports up to date, 1 stale", absent=["README-mermaid-1.svg"])
        self.check({"R.md": b"\xef\xbb\xbf" + f"```mermaid\n{NOW}```".encode(), "R-mermaid-1.svg": svg(OLD)}, 1, "stale    R-mermaid-1.svg")
        self.check({"R.md": f"```mermaid\n{NOW}", "R-mermaid-1.svg": svg(NOW)}, 0, "1 exports up to date")

    def test_two_sources_of_one_export(self):
        files = {"flow.mmd": NOW, "flow.mermaid": OLD, "flow.svg": svg(OLD)}
        self.check(files, 0, "1 exports up to date", "1 can't be told")
        self.check({**files, THEME: SVG_WANTED}, 1, "rename one of the two")

    def test_a_link_to_nowhere_does_not_stop_the_check(self):
        self.check({"flow.mmd": NOW, "flow.svg": svg(OLD)}, 1, "skipped  a.md", "stale    flow.svg", links=["a.md"])

    def test_a_source_that_can_not_be_read_has_no_text(self):
        self.assertIsNone(check.read_text(str(SCRIPT) + ".nowhere"))

    def test_the_profile_asks_for_exports(self):
        self.check({"docs/flow.mmd": NOW, THEME: SVG_WANTED}, 1, "missing  docs/flow.svg: docs/flow.mmd has no such export")
        self.check({"docs/flow.mmd": NOW, "docs/flow.svg": svg(NOW), THEME: SVG_WANTED}, 0, "1 exports up to date")
        self.check({"flow.mmd": NOW, "flow.svg": "<svg/>", THEME: SVG_WANTED}, 1, "unknown  flow.svg")
        self.check({"flow.mmd": b"\xf1", THEME: SVG_WANTED}, 1, "skipped  flow.mmd")
        self.check({"README.md": f"```mermaid\n{OLD}```\n", THEME: SVG_WANTED}, 0, "0 missing")
        self.check({"flow.mmd": NOW, THEME: b"\xef\xbb\xbf" + SVG_WANTED.encode()}, 1, "missing  flow.svg")
        self.check({"flow.mmd": NOW, THEME: '{"themeVariables": {"primaryColor": "#fff"}}'}, 0, "0 missing")

    def test_the_profile_asks_only_in_its_folders(self):
        self.check({"a/flow.mmd": NOW, "docs/x.txt": "", "docs2/f.mmd": NOW, THEME: DOCS_WANTED}, 0, "0 missing")
        self.check({"a/flow.mmd": NOW, "a/flow.svg": svg(OLD), "docs/x.txt": "", THEME: DOCS_WANTED}, 1, "stale    a/flow.svg")
        self.check({"docs/b/flow.mmd": NOW, THEME: DOCS_WANTED.replace('"docs"', '"docs/"')}, 1, "missing  docs/b/flow.svg")

    def test_a_profile_that_is_not_valid_stops_the_check(self):
        """The rules of "exports" itself are compared with the plugin's by ExportCheckScriptTest."""
        for text, words in [
            ('{"exports": ', "not valid JSON"), (b'{"a":"\xf1"}', "not valid JSON"), ("[" * 30000, "not valid JSON"), ("[]", "must be a JSON object"),
            ('{"a": "' + "x" * 70000 + '"}', "larger than 64 KB"), ('{"exports": null}', '"exports"'), ('{"exports": {"formats": ["pdf"]}}', '"formats"'),
            ('{"exports": {"formats": ["svg"], "folders": ["../x"]}}', '"folders"'),
            ('{"exports": {"formats": ["svg"], "folders": ["./"]}}', "folders inside the project"),
            ('{"exports": {"formats": ["svg"], "folders": ["dosc"]}}', "doesn't exist: dosc"),
        ]:
            with self.subTest(text[:60]):
                self.check({"flow.mmd": NOW, THEME: text}, 2, "The exports weren't checked", words)

    def test_arguments(self):
        self.check({}, 2, "no folder called nowhere", args=["nowhere"])
        self.check({}, 2, "Use:", args=["--unknown"])
        self.check({}, 2, "Use:", args=["a", "b"])
        self.check({}, 0, "Exit code", args=["--help"])

    def test_a_file_name_can_not_forge_a_line(self):
        self.assertEqual("a?stale b.svg", check.shown("a\nstale b.svg"))


class FingerprintTest(unittest.TestCase):
    STAMP = check.stamp_of(OLD)

    def test_only_the_root_of_an_svg_counts(self):
        s = self.STAMP
        self.assertEqual(s, check.read_svg(f'<?xml version="1.0"?><svg id="a" data-mermaid-source="{s}">'))
        for text in [
            f"<svg id='data-mermaid-source=\"{s}\"'></svg>", f'<svg id="a"><g data-mermaid-source="{s}"/></svg>',
            f'<svgx data-mermaid-source="{s}"/><svg id="a"/>', f'<svg data-mermaid-source="{s}" id="a', f'<svg data-mermaid-source="{s}" hidden>',
            f'<svg data-mermaid-source="{s[:-1]}">', f'<svg data-mermaid-source="{s}\n">', f'<svg data-mermaid-source="{s.upper()}">', "", "<svg",
        ]:
            with self.subTest(text[:70]):
                self.assertIsNone(check.read_svg(text))

    def test_a_png_that_is_cut_or_lies_about_its_size(self):
        self.assertEqual(self.STAMP, check.read_png(png(OLD)))
        self.assertEqual(self.STAMP, check.read_png(png(OLD, chunk(b"tEXt", b"Software\0x"))))
        self.assertIsNone(check.read_png(png(OLD)[:60]))
        self.assertIsNone(check.read_png(png(OLD, b"\xff\xff\xff\xfftEXt" + b"\0" * 8)))

    def test_what_changes_the_text_counts(self):
        self.assertEqual(self.STAMP, check.stamp_of(OLD.replace("\n", " \t\n") + "\n\n"))
        self.assertNotEqual(self.STAMP, check.stamp_of(OLD.replace("  A", "   A")))


if __name__ == "__main__":
    unittest.main()
