#!/usr/bin/env python3
"""Fails when an exported Mermaid diagram was drawn from an earlier version of its source.

Mermaid Companion, a plugin for JetBrains IDEs, leaves in each SVG and PNG it exports the fingerprint of the diagram
text. This script compares them: it draws nothing, writes nothing, connects to nothing, and needs only Python 3.8.

    python3 check_mermaid_exports.py [FOLDER]

FOLDER is the project's root (the current folder when left out). In a GitHub Actions workflow, after the checkout:

    - run: python3 .github/scripts/check_mermaid_exports.py

What is compared: flow.svg and flow.png with the flow.mmd or flow.mermaid next to them, and README-mermaid-2.svg with
the second mermaid block of README.md. An export without a fingerprint can't be told and doesn't fail the check,
unless the project asks for its exports in .mermaid-theme.json:

    "exports": { "formats": ["svg"], "folders": ["docs"] }

Then every Mermaid file in those folders needs an up-to-date export in each of those formats ("folders" can be left
out: the whole project).

The fingerprint is of the diagram text: a new theme, or a new version of Mermaid, doesn't make an export old.

Exit code: 0, nothing to do; 1, something has to be exported again; 2, the check couldn't run.
"""
import hashlib
import json
import os
import re
import sys

PROFILE = ".mermaid-theme.json"
FORMATS = ("svg", "png")
SKIPPED_FOLDERS = {".git", ".hg", ".svn", "node_modules", ".venv", "venv"}
MAX_SOURCE_BYTES = 1_000_000
MAX_PROFILE_BYTES = 64 * 1024
HEAD_BYTES = 256 * 1024

CURRENT, STALE, UNKNOWN, SHARED, MISSING = "current", "stale", "unknown", "shared", "missing"
STAMP = re.compile(r"sha256-[0-9a-f]{64}")
OPENING = re.compile(r" {0,3}(`{3,}|~{3,})[ \t]*([^\r\n]*)")


class Problem(Exception):
    """The check can't run; the message says why."""


# ---- The fingerprint ----

def stamp_of(text):
    """What an editor or Git changes around the text doesn't count: see the docstring of the plugin's ExportStamp."""
    lines = re.split(r"\r\n|\r|\n", text.lstrip("\ufeff"))
    clean = "\n".join(line.rstrip(" \t") for line in lines).rstrip("\n")
    return "sha256-" + hashlib.sha256(clean.encode("utf-8")).hexdigest()


def read_svg(svg):
    """The fingerprint on the root tag, read one attribute at a time so that no other text passes for it."""
    at = -1
    while True:
        at = svg.find("<svg", at + 1)
        if at < 0:
            return None
        after = svg[at + 4:at + 5]
        if after and (after.isspace() or after in "/>"):
            break
    i, size = at + 4, len(svg)
    while True:
        while i < size and (svg[i].isspace() or svg[i] == "/"):
            i += 1
        if i >= size or svg[i] == ">":
            return None
        start = i
        while i < size and not svg[i].isspace() and svg[i] not in "=/>":
            i += 1
        name = svg[start:i]
        while i < size and svg[i].isspace():
            i += 1
        if svg[i:i + 1] != "=":
            return None
        i += 1
        while i < size and svg[i].isspace():
            i += 1
        quote = svg[i:i + 1]
        end = svg.find(quote, i + 1) if quote and quote in "\"'" else -1
        if end < 0:
            return None
        if name == "data-mermaid-source":
            # The plugin reads the whole root tag before it trusts it; so does this.
            value = svg[i + 1:end]
            return value if STAMP.fullmatch(value) and root_ends(svg, end + 1) else None
        i = end + 1


def root_ends(svg, i):
    """Whether the rest of the root tag is well formed."""
    return re.compile(r"(?:[\s/]*[^\s=/>]+\s*=\s*(?:\"[^\"]*\"|'[^']*'))*[\s/]*>").match(svg, i) is not None


def read_png(data):
    """The fingerprint in the tEXt chunk the plugin writes."""
    if len(data) < 33 or data[:8] != b"\x89PNG\r\n\x1a\n" or data[8:16] != b"\x00\x00\x00\rIHDR":
        return None
    at = 33
    while at + 12 <= len(data):
        length = int.from_bytes(data[at:at + 4], "big")
        if length > len(data) - at - 12 or data[at + 4:at + 8] == b"IEND":
            return None
        if data[at + 4:at + 8] == b"tEXt":
            keyword, _, value = data[at + 8:at + 8 + length].partition(b"\0")
            if keyword == b"mermaid-source":
                value = value.decode("latin-1")
                return value if STAMP.fullmatch(value) else None
        at += 12 + length
    return None


# ---- The sources ----

def extension(name):
    return name.rpartition(".")[2].lower() if "." in name else ""


def is_mermaid(name):
    return extension(name) in ("mmd", "mermaid")


def is_markdown(name):
    return extension(name) in ("md", "markdown") and not name.endswith(".rendered.md")


def base(name):
    return name.rpartition(".")[0] if "." in name else name


def blocks(markdown):
    """The text of each ```mermaid (or ~~~mermaid) block, with the fences read as CommonMark does."""
    lines, start = [], 0  # (start, end) of each line, without its line break
    while start < len(markdown):
        end = markdown.find("\n", start)
        if end < 0:
            lines.append((start, len(markdown)))
            break
        lines.append((start, end - 1 if end > start and markdown[end - 1] == "\r" else end))
        start = end + 1
    found, i = [], 0
    while i < len(lines):
        opening = OPENING.fullmatch(markdown[lines[i][0]:lines[i][1]])
        if not opening or (opening[1][0] == "`" and "`" in opening[2]):
            i += 1
            continue
        j = i + 1
        while j < len(lines) and not closes(markdown[lines[j][0]:lines[j][1]], opening[1]):
            j += 1
        if re.split(r"[\s{]", opening[2].strip(), flags=re.ASCII)[0].lower() == "mermaid":
            first = lines[i + 1][0] if i + 1 < len(lines) else len(markdown)
            last = lines[j][0] if j < len(lines) else len(markdown)
            found.append(markdown[first:max(first, last)])
        i = j + 1
    return found


def closes(line, fence):
    line = line.rstrip(" \t\r")
    body = line.lstrip(" ")
    return len(line) - len(body) <= 3 and len(body) >= len(fence) and set(body) == {fence[0]}


def read_text(path):
    """The text of a source, or None when it can't be read as the plugin does."""
    try:
        if os.path.getsize(path) > MAX_SOURCE_BYTES:
            return None
        with open(path, "rb") as file:
            data = file.read()
    except OSError:  # a link to nowhere, say
        return None
    for mark, encoding in ((b"\xff\xfe", "utf-16-le"), (b"\xfe\xff", "utf-16-be"), (b"", "utf-8")):
        if data.startswith(mark):
            try:
                text = data.decode(encoding)
                return text[1:] if text.startswith("\ufeff") else text
            except UnicodeDecodeError:
                return None


# ---- The check ----

def state_of(target, kind, text, other_text=None):
    """[other_text]: of another source that exports to the same file; its export isn't an old one of this source."""
    if not os.path.isfile(target):
        return MISSING
    with open(target, "rb") as file:
        head = file.read(HEAD_BYTES)
    found = read_png(head) if kind == "png" else read_svg(head.decode("utf-8", "replace"))
    if found is None:
        return UNKNOWN
    if found == stamp_of(text):
        return CURRENT
    return SHARED if other_text is not None and stamp_of(other_text) == found else STALE


def check(folder, name, names):
    """(export, state) for each export of the file [name], one of [names]; None when the source can't be read."""
    text = read_text(os.path.join(folder, name))
    if text is None:
        return None
    if is_markdown(name):
        targets = [(f"{base(name)}-mermaid-{n}.{kind}", kind, block, None)
                   for n, block in enumerate(blocks(text), 1) for kind in FORMATS]
    else:
        twins = sorted(other for other in names
                       if other != name and is_mermaid(other) and base(other).lower() == base(name).lower())
        other_text = read_text(os.path.join(folder, twins[0])) if twins else None
        targets = [(f"{base(name) or 'diagram'}.{kind}", kind, text, other_text) for kind in FORMATS]
    return [(target, kind, state_of(os.path.join(folder, target), kind, block, other))
            for target, kind, block, other in targets]


def load_profile(root):
    """(formats, folders) every Mermaid file must have, or None when the project doesn't say."""
    path = os.path.join(root, PROFILE)
    if not os.path.isfile(path):
        return None
    if os.path.getsize(path) > MAX_PROFILE_BYTES:
        raise Problem(f"{PROFILE} is larger than {MAX_PROFILE_BYTES // 1024} KB")
    try:
        with open(path, encoding="utf-8-sig") as file:
            data = json.load(file)
    except (ValueError, RecursionError):
        raise Problem(f"{PROFILE} is not valid JSON") from None
    if not isinstance(data, dict):
        raise Problem(f"{PROFILE} must be a JSON object")
    if "exports" not in data:
        return None
    exports = data["exports"]
    if not isinstance(exports, dict):
        raise Problem(f'"exports" in {PROFILE} must be an object')
    if set(exports) - {"formats", "folders"}:
        raise Problem(f'"exports" in {PROFILE} can only have "formats" and "folders"')
    formats = exports.get("formats")
    if not isinstance(formats, list) or not formats or any(f not in FORMATS for f in formats if isinstance(f, str)) \
            or not all(isinstance(f, str) for f in formats):
        raise Problem(f'"formats" in {PROFILE} must be a list with "svg", "png" or both')
    folders = exports.get("folders", ["."])
    if not isinstance(folders, list) or not folders or not all(isinstance(f, str) and is_inside(f) for f in folders):
        raise Problem(f'"folders" in {PROFILE} must be a list of folders inside the project, written with /')
    for folder in folders:
        if not os.path.isdir(os.path.join(root, folder)):
            raise Problem(f'"folders" in {PROFILE} names a folder that doesn\'t exist: {shown(folder)}')
    return [f for f in FORMATS if f in formats], [f.strip("/") for f in folders]


def is_inside(folder):
    parts = folder.rstrip("/").split("/")
    return folder == "." or not (set(parts) & {"", ".", ".."} or "\\" in folder or ":" in folder)


def shown(path):
    """A file name can hold anything, a line break too: nothing in it can look like another line of this report."""
    return "".join(c if c.isprintable() else "?" for c in path.replace(os.sep, "/"))


def run(root):
    if not os.path.isdir(root):
        raise Problem(f"there is no folder called {shown(root)}")
    profile = load_profile(root)
    counts = dict.fromkeys((CURRENT, STALE, UNKNOWN, SHARED, MISSING), 0)
    sources = failures = 0

    def fail_on_error(error):
        raise Problem(f"can't read {shown(os.path.relpath(error.filename, root))}")

    for folder, folders, names in os.walk(root, onerror=fail_on_error):
        folders[:] = sorted(f for f in folders if f not in SKIPPED_FOLDERS)
        relative = os.path.relpath(folder, root).replace(os.sep, "/")
        required = ()
        if profile and any(f == "." or relative == f or relative.startswith(f + "/") for f in profile[1]):
            required = profile[0]
        for name in sorted(n for n in names if is_mermaid(n) or is_markdown(n)):
            source = shown(os.path.normpath(os.path.join(relative, name)))
            sources += 1
            result = check(folder, name, names)
            if result is None:
                print(f"skipped  {source}: larger than {MAX_SOURCE_BYTES // 1_000_000} MB, not readable, or not UTF-8")
                failures += bool(required and is_mermaid(name))
                continue
            for target, kind, state in result:
                wanted = kind in required and is_mermaid(name)
                if state == MISSING and not wanted:
                    continue
                counts[state] += 1
                if state == STALE or (wanted and state != CURRENT):
                    failures += 1
                    why = {STALE: f"drawn from an earlier version of {source}", MISSING: f"{source} has no such export",
                           UNKNOWN: "it doesn't say which text it was drawn from",
                           SHARED: f"another file next to {source} exports to it too; rename one of the two"}[state]
                    print(f"{state:<8} {shown(os.path.normpath(os.path.join(relative, target)))}: {why}")
    print(f"{sources} Mermaid and Markdown files looked at: {counts[CURRENT]} exports up to date, "
          f"{counts[STALE]} stale, {counts[MISSING]} missing, {counts[UNKNOWN] + counts[SHARED]} can't be told.")
    if failures:
        print("Export them again with Mermaid Companion and commit the result.")
    return 1 if failures else 0


def main(arguments):
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(errors="replace")  # a name the console can't show must not stop the check
    if "-h" in arguments or "--help" in arguments:
        print(__doc__)
        return 0
    if len(arguments) > 1 or any(a.startswith("-") for a in arguments):
        print("Use: check_mermaid_exports.py [FOLDER]", file=sys.stderr)
        return 2
    try:
        return run(arguments[0] if arguments else ".")
    except Problem as problem:
        print(f"The exports weren't checked: {problem}", file=sys.stderr)
    except OSError as error:
        print(f"The exports weren't checked: can't read {shown(str(error.filename))}", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
