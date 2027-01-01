package dev.gaphunter.mermaidcompanion.preview

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Runs the real `preview/companion-preview.js` in Node against a minimal fake
 * DOM and a mermaid stub whose renders the test resolves by hand, and checks
 * the messages the page sends to the plugin: which render finished, failed or
 * was replaced, and whether an export is a manual one (save dialog) or one the
 * plugin asked for itself (Export on Save). This is the page half of the
 * protocol BridgeMessage parses; the real browser can't run headless, but the
 * order and the wording of these messages can be checked exactly.
 * Skipped, not failed, on a machine without Node.
 */
class PreviewProtocolTest {

    private val script = File("src/main/resources/preview/companion-preview.js").absoluteFile

    private fun nodeAvailable(): Boolean = try {
        ProcessBuilder("node", "--version").redirectErrorStream(true).start().waitFor(20, TimeUnit.SECONDS)
    } catch (e: Exception) {
        false
    }

    @Test
    fun pageProtocolBehavesInNode() {
        assumeTrue("node is not installed", nodeAvailable())
        val harness = File.createTempFile("companion-preview-protocol", ".js").apply { deleteOnExit() }
        harness.writeText(HARNESS.replace("__SCRIPT_PATH__", jsString(script.path)))
        val process = ProcessBuilder("node", harness.path).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor(60, TimeUnit.SECONDS)
        assertEquals(output, "ALL OK", output.trim())
    }

    private fun jsString(path: String) = "'" + path.replace("\\", "\\\\").replace("'", "\\'") + "'"

    private companion object {
        // No dollar signs in here: this is a Kotlin raw string.
        val HARNESS = """
            const assert = require('assert');
            const fs = require('fs');
            const vm = require('vm');
            const code = fs.readFileSync(__SCRIPT_PATH__, 'utf8');

            function makeSvg(markup) {
                const attrs = {};
                const svg = {
                    _markup: markup,
                    viewBox: { baseVal: { width: 100, height: 50 } },
                    style: {},
                    getAttribute(n) { return attrs[n] === undefined ? null : attrs[n]; },
                    setAttribute(n, v) { attrs[n] = String(v); },
                    cloneNode() { return svg; }
                };
                return svg;
            }

            function makeEl(id) {
                const el = {
                    id, style: {}, textContent: '', clientWidth: 800, clientHeight: 600, _svg: null, _html: '',
                    addEventListener() {},
                    getBoundingClientRect() { return { left: 0, top: 0 }; },
                    querySelector(sel) { return sel === 'svg' ? this._svg : null; }
                };
                Object.defineProperty(el, 'innerHTML', {
                    get() { return this._html; },
                    set(v) { this._html = v; this._svg = v && v.indexOf('<svg') >= 0 ? makeSvg(v) : null; }
                });
                return el;
            }

            // A fresh page: its own bridge log and its own queue of pending mermaid renders.
            // opts.noLib: the page lost its bundled script; opts.brokenLib: the copy does not start mermaid.
            function loadPage(opts) {
                opts = opts || {};
                const sent = [];
                const pending = [];
                const configs = [];
                const strays = {};
                const frames = [];
                const els = { viewport: makeEl('viewport'), stage: makeEl('stage'), error: makeEl('error') };
                if (!opts.noLib) els['mermaid-lib'] = { textContent: '/* bundled mermaid.js */' };
                const body = { style: {}, appendChild(f) { f.parentNode = body; }, removeChild(f) { f.parentNode = null; } };
                // An export's own page, with its own mermaid: its renders queue up in frame.pending.
                function makeFrame() {
                    const win = {};
                    const frame = { style: {}, parentNode: null, pending: [], configs: [], setAttribute() {}, contentWindow: win };
                    frame.contentDocument = { createElement: () => ({}), head: { appendChild(s) {
                        if (s.text && !opts.brokenLib) win.mermaid = {
                            initialize(c) { frame.configs.push(c); },
                            render(id, text) { return new Promise((resolve, reject) => frame.pending.push({ id, text, resolve, reject })); },
                            mermaidAPI: { getConfig: () => ({ maxTextSize: 50000 }) }
                        };
                    } } };
                    frames.push(frame);
                    return frame;
                }
                const sandbox = {
                    document: {
                        body,
                        getElementById(id) { return els[id] || strays[id] || null; },
                        createElement(tag) { return tag === 'iframe' ? makeFrame() : makeEl('x'); }
                    },
                    mermaid: {
                        initialize(config) { configs.push(config); },
                        render(id, text) { return new Promise((resolve, reject) => pending.push({ id, text, resolve, reject })); }
                    },
                    XMLSerializer: class { serializeToString(n) { return '<svg xmlns="http://www.w3.org/2000/svg">' + n._markup + '</svg>'; } },
                    Image: class {},
                    setImmediate, console, Promise, Math, unescape, encodeURIComponent, btoa: (s) => Buffer.from(s, 'binary').toString('base64')
                };
                sandbox.window = { addEventListener() {} };
                sandbox.gapHunterBridge = (p) => sent.push(p);
                vm.createContext(sandbox);
                vm.runInContext(code, sandbox);
                return {
                    root: sandbox, els, pending, configs, strays, frames,
                    // Everything the page told the plugin except the constant zoom chatter and "shown".
                    messages() { return sent.filter((m) => m.indexOf('zoom:') !== 0 && m !== 'shown'); },
                    // How many times a render put a diagram on screen.
                    shown() { return sent.filter((m) => m === 'shown').length; },
                    clear() { sent.length = 0; }
                };
            }

            const tick = () => new Promise((r) => setImmediate(r));
            const okSvg = (label) => ({ svg: '<svg id="gap-hunter-mermaid-svg-x">' + label + '</svg>' });

            (async () => {
                // 1. A render the plugin asked for reports back with its token.
                let page = loadPage();
                page.root.gapHunterRender('graph TD\nA-->B', 5);
                page.pending[0].resolve(okSvg('one'));
                await tick();
                assert.deepStrictEqual(page.messages(), ['rendered:5']);

                // 2. An ordinary (debounced) render says nothing: only asked-for renders are reported.
                page.clear();
                page.root.gapHunterRender('graph TD\nA-->C');
                page.pending[1].resolve(okSvg('two'));
                await tick();
                assert.deepStrictEqual(page.messages(), []);

                // 3. A diagram that does not parse: keeps the reason (one line), shows the error bar.
                page = loadPage();
                page.root.gapHunterRender('graph TD\nA--', 6);
                page.pending[0].reject(new Error('Parse error on line 2\nExpecting SEMI'));
                await tick();
                assert.deepStrictEqual(page.messages(), ['renderfailed:6:Parse error on line 2 Expecting SEMI']);
                assert.ok(page.els.error.textContent.indexOf('Diagram error') === 0);

                // 3b. The line named is the one of the text, not the one of what mermaid.js keeps of it.
                async function named(line, text, word) {
                    const p = loadPage();
                    p.root.gapHunterRender(text, 1);
                    p.pending[0].reject(new Error('Error ' + (word || 'on') + ' line ' + line + ': x'));
                    await tick();
                    const sent = p.messages()[0];
                    assert.ok(p.els.error.textContent.endsWith(sent.slice('renderfailed:1:'.length)), 'the bar says the same');
                    const m = / (?:on|at) line (\d+): x$/.exec(sent);
                    return m ? Number(m[1]) : sent;
                }
                const gone = 'renderfailed:1:Error: x';
                const big = 'a'.repeat(200000);
                for (const [expected, line, text, word] of [
                    [2, 2, 'sequenceDiagram\nbad'],
                    [2, 2, 'usecase\nbad', 'at'],
                    [5, 2, '---\ntitle: a\n---\nsequenceDiagram\nbad'],
                    [6, 2, '---\r\ntitle: a\r\n---\r\n\r\nsequenceDiagram\r\nbad\r\n'],
                    [3, 2, '%%{init: {}}%%\nsequenceDiagram\nbad'],
                    [5, 2, "%%{init: {\n'theme': 'dark'\n}}%%\nsequenceDiagram\nbad"],
                    [5, 2, '%% one\nsequenceDiagram\n\n  %% two\nbad\nmore'],
                    [6, 3, '%% one\nsequenceDiagram\n\n  %% two\nbad\nmore'],
                    [3, 2, '%%{init: {' + big + '}}%%\npie\nbad'],
                    [1, 1, '%%{init: {' + big],
                    [4, 4, '%% one\nagentflow TD\n%% two\nbad'],
                    [3, 3, 'eventmodeling\n%% two\nbad'],
                    [3, 2, 'agentflows\n%% two\nbad'],
                    [4, 2, '%% one\nflowchart TD\n%% two\nbad'],
                    [4, 2, 'sankey-beta\n\n\nbad'],
                    [4, 4, 'pie\n\n\nbad'],
                    [4, 1, '---\na: b\n---\ngraph TD\nbad'],
                    [2, 3, 'pie\na\n'],
                    [2, 3, 'pie\na'],
                    [gone, 4, 'pie\na'],
                    [3, 2, 'usecase\n%% one\nbad', 'at'],
                    [1, 1, '---\na: b'],
                    [gone, 0, 'pie'],
                    [gone, 9, 'pie\na'],
                    [gone, '99999999999999', 'pie']
                ]) {
                    assert.strictEqual(await named(line, text, word), expected, JSON.stringify(text.slice(0, 60)));
                }

                // 4. A newer render replaces a slow asked-for one: the old one is reported as superseded,
                //    whether it would have succeeded or failed.
                page = loadPage();
                page.root.gapHunterRender('first', 7);
                page.root.gapHunterRender('second');
                page.pending[0].resolve(okSvg('stale'));
                await tick();
                assert.deepStrictEqual(page.messages(), ['rendersuperseded:7']);

                page.clear();
                page.root.gapHunterRender('third', 8);
                page.root.gapHunterRender('fourth');
                page.pending[2].reject(new Error('late failure'));
                await tick();
                assert.deepStrictEqual(page.messages(), ['rendersuperseded:8']);

                // 5. Exports: an asked-for export (sync) and a manual one differ only in their message kind.
                page = loadPage();
                page.root.gapHunterRender('graph TD\nA-->B', 9);
                page.pending[0].resolve(okSvg('diagram'));
                await tick();
                page.clear();
                page.root.gapHunterExportSvg('sync');
                page.root.gapHunterExportSvg();
                assert.strictEqual(page.frames.length, 2, 'each export renders in a page of its own');
                await tick();
                page.frames.forEach((f) => f.pending[0].resolve(okSvg('diagram')));
                await tick();
                const exported = page.messages();
                assert.strictEqual(exported.length, 2);
                const drawn = '@14@graph TD\nA-->B';
                assert.ok(exported[0].indexOf('syncsvg:' + drawn + '<svg') === 0, exported[0]);
                assert.ok(exported[1].indexOf('svg:' + drawn + '<svg') === 0, exported[1]);
                assert.ok(exported[0].indexOf('diagram') > 0);

                // 6. Nothing rendered yet: both kinds say so, each in its own kind.
                page = loadPage();
                page.root.gapHunterExportSvg('sync');
                page.root.gapHunterExportSvg();
                page.root.gapHunterExportPng('sync');
                page.root.gapHunterExportPng();
                const early = page.messages();
                assert.strictEqual(early.length, 4);
                assert.ok(early[0].indexOf('syncerror:Nothing to export yet') === 0, early[0]);
                assert.ok(early[1].indexOf('error:Nothing to export yet') === 0, early[1]);
                assert.ok(early[2].indexOf('syncerror:Nothing to export yet') === 0, early[2]);
                assert.ok(early[3].indexOf('error:Nothing to export yet') === 0, early[3]);

                // 7. A failed render must leave nothing of mermaid's own error graphic in the page: mermaid is
                //    told not to draw it, and the scratch element it may leave behind ("d" + render id) is removed.
                page = loadPage();
                let removed = false;
                const stray = makeEl('stray');
                stray.remove = () => { removed = true; };
                page.root.gapHunterRender('broken', 10);
                page.strays['dgap-hunter-mermaid-svg-1'] = stray;
                page.pending[0].reject(new Error('Parse error'));
                await tick();
                assert.ok(removed, 'the scratch element left by a failed render is removed');
                assert.ok(page.configs.length > 0, 'mermaid was configured');
                assert.ok(page.configs.every((c) => c.suppressErrorRendering === true), 'mermaid never draws its own error graphic');

                // 8. An export exports the last diagram that rendered, not text that is broken while typing.
                page = loadPage();
                page.root.gapHunterRender('graph TD\nA-->Good', 11);
                page.pending[0].resolve(okSvg('good'));
                await tick();
                page.root.gapHunterRender('graph TD\nA--', 12);
                page.pending[1].reject(new Error('Parse error'));
                await tick();
                page.root.gapHunterExportSvg('sync');
                page.root.gapHunterExportPng('sync');
                await tick();
                assert.deepStrictEqual(page.frames.map((f) => f.pending[0].text), ['graph TD\nA-->Good', 'graph TD\nA-->Good']);
                assert.ok(page.frames.every((f) => f.pending[0].id === 'mermaid-diagram'), 'the export id is the stable one');
                page.clear();
                page.frames[0].pending[0].resolve(okSvg('good'));
                await tick();
                // It says the text it drew, not the broken one the editor holds.
                assert.ok(page.messages()[0].indexOf('syncsvg:@17@graph TD\nA-->Good<svg') === 0, page.messages().join(' | '));

                // 9. The export's page is removed whether its render succeeds or fails; a failure says why, in its kind.
                page = loadPage();
                page.root.gapHunterRender('graph TD\nA-->B', 13);
                page.pending[0].resolve(okSvg('b'));
                await tick();
                page.clear();
                page.root.gapHunterExportSvg('sync');
                page.root.gapHunterExportSvg();
                assert.ok(page.frames.every((f) => f.parentNode !== null), 'attached while rendering');
                await tick();
                page.frames[0].pending[0].reject(new Error('boom\nsecond line'));
                page.frames[1].pending[0].resolve(okSvg('fine'));
                await tick();
                assert.ok(page.frames.every((f) => f.parentNode === null), 'every export page is removed');
                const nine = page.messages();
                assert.ok(nine.includes('syncerror:SVG export failed: boom second line'), nine.join(' | '));
                assert.ok(nine.some((m) => m.indexOf('svg:@14@graph TD\nA-->B<svg') === 0), nine.join(' | '));

                // 10. Without the bundled script, an export fails with a reason and opens nothing.
                page = loadPage({ noLib: true });
                page.root.gapHunterRender('graph TD\nA-->B', 14);
                page.pending[0].resolve(okSvg('b'));
                await tick();
                page.clear();
                page.root.gapHunterExportSvg('sync');
                page.root.gapHunterExportPng();
                await tick();
                assert.strictEqual(page.frames.length, 0);
                assert.deepStrictEqual(page.messages(), [
                    'syncerror:SVG export failed: the bundled mermaid.js is missing from the preview page',
                    'error:PNG export failed: the bundled mermaid.js is missing from the preview page']);

                // 11. A copy of the script that does not start mermaid: a reason, and the page is removed.
                page = loadPage({ brokenLib: true });
                page.root.gapHunterRender('graph TD\nA-->B', 15);
                page.pending[0].resolve(okSvg('b'));
                await tick();
                page.clear();
                page.root.gapHunterExportSvg('sync');
                await tick();
                assert.ok(page.frames.length === 1 && page.frames[0].parentNode === null);
                assert.deepStrictEqual(page.messages(), ['syncerror:SVG export failed: the bundled mermaid.js did not start in the separate page']);

                // 12. The PNG's settings (no HTML labels) stay in its own page; the preview's mermaid is not reconfigured.
                page = loadPage();
                page.root.gapHunterSetTheme('forest');
                page.root.gapHunterRender('graph TD\nA-->B', 16);
                page.pending[page.pending.length - 1].resolve(okSvg('b'));
                await tick();
                const before = page.configs.length;
                page.root.gapHunterExportPng('sync');
                await tick();
                assert.strictEqual(page.configs.length, before, 'the preview page is not reconfigured by an export');
                const pngConfig = page.frames[0].configs[0];
                assert.strictEqual(pngConfig.htmlLabels, false);
                assert.strictEqual(pngConfig.theme, 'forest', 'the export uses the preview theme');
                assert.strictEqual(pngConfig.handDrawnSeed, 1);
                assert.strictEqual(pngConfig.suppressErrorRendering, true);

                // 13. A stand-in "too large" diagram from the export page is an error, never an export.
                page.clear();
                page.root.gapHunterExportSvg('sync');
                await tick();
                page.frames[1].pending[0].resolve({ svg: '<svg><text>Maximum text size in diagram exceeded</text></svg>' });
                await tick();
                assert.deepStrictEqual(page.messages(), ['syncerror:SVG export failed: the diagram is longer than the 50000 characters mermaid.js renders.']);

                // 14. A render that puts a diagram on screen says "shown" once, asked-for or not. One that fails,
                //     is replaced before it finishes, or gets mermaid's too-large stand-in says nothing of the kind.
                page = loadPage();
                page.root.gapHunterRender('graph TD\nA-->B');
                page.pending[0].resolve(okSvg('ordinary'));
                await tick();
                assert.strictEqual(page.shown(), 1, 'an ordinary render that shows a diagram');
                page.root.gapHunterRender('graph TD\nA--');
                page.pending[1].reject(new Error('Parse error'));
                await tick();
                assert.strictEqual(page.shown(), 1, 'a render that fails');
                page.root.gapHunterRender('old');
                page.root.gapHunterRender('new');
                page.pending[2].resolve(okSvg('stale'));
                await tick();
                assert.strictEqual(page.shown(), 1, 'a render replaced before it finished');
                page.pending[3].resolve(okSvg('replacement'));
                await tick();
                assert.strictEqual(page.shown(), 2, 'the render that replaced it');
                page.root.gapHunterRender('graph TD\nA-->Big');
                page.pending[4].resolve({ svg: '<svg><text>Maximum text size in diagram exceeded</text></svg>' });
                await tick();
                assert.strictEqual(page.shown(), 2, 'the too-large stand-in');
                page.root.gapHunterRender('graph TD\nA-->D', 15);
                page.pending[5].resolve(okSvg('asked'));
                await tick();
                assert.strictEqual(page.shown(), 3, 'an asked-for render');
                assert.deepStrictEqual(page.messages(), ['rendered:15']);
                page.root.gapHunterSetTheme('dark');
                page.pending[6].resolve(okSvg('same text, new theme'));
                await tick();
                assert.strictEqual(page.shown(), 3, 'the same text drawn again for a theme change');
                page.root.gapHunterRender('graph TD\nA-->D', 16);
                page.pending[7].resolve(okSvg('same text, asked for'));
                await tick();
                assert.strictEqual(page.shown(), 3, 'the same text asked for again');
                assert.deepStrictEqual(page.messages(), ['rendered:15', 'rendered:16']);
                page.root.gapHunterRender('graph TD\nA-->E');
                page.pending[8].resolve(okSvg('edited'));
                await tick();
                assert.strictEqual(page.shown(), 4, 'an edit after that');
                page.root.gapHunterRender('graph TD\nA-->D');
                page.pending[9].resolve(okSvg('back'));
                await tick();
                assert.strictEqual(page.shown(), 5, 'going back to an earlier text');

                // Compare Diagram empties the page between two versions: a version that doesn't draw never leaves the
                // previous one on screen, and a render that was still running doesn't come back.
                page = loadPage();
                page.root.gapHunterSetMarks('{"A":"added"}');
                page.root.gapHunterRender('graph TD\nA-->B');
                page.pending[0].resolve(okSvg('version one'));
                await tick();
                assert.ok(page.els.stage.innerHTML.indexOf('version one') >= 0);
                page.root.gapHunterRender('graph TD\nA-->Late');
                page.root.gapHunterClear();
                assert.strictEqual(page.els.stage.innerHTML, '', 'nothing is left of the version before');
                page.pending[1].resolve(okSvg('late'));
                await tick();
                assert.strictEqual(page.els.stage.innerHTML, '', 'a render that was running is dropped');
                page.root.gapHunterSetMarks('{"B":"removed"}');
                assert.strictEqual(page.pending.length, 2, 'there is no diagram to draw again');
                page.root.gapHunterRender('graph TD\nA--');
                page.pending[2].reject(new Error('Parse error'));
                await tick();
                assert.strictEqual(page.els.stage.innerHTML, '', 'a version that does not draw shows no diagram');
                assert.ok(page.els.error.textContent.indexOf('Diagram error') === 0, 'and says why');
                page.root.gapHunterClear();
                assert.strictEqual(page.els.error.textContent, '', 'the error goes with its version');
                page.root.gapHunterRender('graph TD\nA-->B');
                page.pending[3].resolve(okSvg('version two'));
                await tick();
                assert.ok(page.els.stage.innerHTML.indexOf('version two') >= 0);

                console.log('ALL OK');
            })().catch((e) => { console.log(e && e.stack || e); process.exit(1); });
        """.trimIndent()
    }
}
