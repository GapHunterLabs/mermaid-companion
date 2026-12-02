package dev.gaphunter.mermaidcompanion.preview

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The configuration the preview hands to mermaid.js beyond themes and looks: the layout engine,
 * the size limits and a project theme. Runs the real `companion-preview.js` in Node; skipped, not
 * failed, on a machine without Node.
 */
class PreviewConfigScriptTest {

    private val script = File("src/main/resources/preview/companion-preview.js").absoluteFile

    private fun nodeAvailable(): Boolean = try {
        ProcessBuilder("node", "--version").redirectErrorStream(true).start().waitFor(20, TimeUnit.SECONDS)
    } catch (e: Exception) {
        false
    }

    private fun jsString(path: String) = "'" + path.replace("\\", "\\\\").replace("'", "\\'") + "'"

    private fun runNode(body: String) {
        assumeTrue("node is not installed", nodeAvailable())
        val harness = File.createTempFile("companion-config-test", ".js").apply { deleteOnExit() }
        harness.writeText("const assert = require('assert');\nconst p = require(${jsString(script.path)});\n$body\nconsole.log('OK');\n")
        val process = ProcessBuilder("node", harness.path).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor(30, TimeUnit.SECONDS)
        assertEquals(output, "OK", output.trim().lines().last())
    }

    @Test
    fun layoutDefaultsToDagreAndAcceptsOnlyKnownEngines() = runNode(
        """
        assert.deepStrictEqual(p.LAYOUTS, ['dagre', 'elk', 'layered']);
        for (const id of p.LAYOUTS) assert.strictEqual(p.layoutConfig(id).layout, id);
        // mermaid 12 defaults to ELK: anything unknown must stay on dagre, never fall through to ELK.
        for (const bad of [undefined, null, '', 'ELK', 'Dagre', ' elk', 'elk ', 'grid', 'tidy-tree', 42, {}, [], 'constructor', '__proto__'])
            assert.strictEqual(p.layoutConfig(bad).layout, 'dagre', JSON.stringify(bad));
        """,
    )

    @Test
    fun limitsAcceptWholeNumbersInsideTheirRangeOnly() = runNode(
        """
        const d = p.limitsConfig(null);
        assert.deepStrictEqual(d, { maxTextSize: 50000, maxEdges: 500 });
        assert.deepStrictEqual(p.limitsConfig({}), d);
        assert.deepStrictEqual(p.limitsConfig(undefined), d);

        // Boundaries: below, at and above each end.
        const t = (v) => p.limitsConfig({ maxTextSize: v }).maxTextSize;
        assert.strictEqual(t(999), 50000); assert.strictEqual(t(1000), 1000); assert.strictEqual(t(1001), 1001);
        assert.strictEqual(t(999999), 999999); assert.strictEqual(t(1000000), 1000000); assert.strictEqual(t(1000001), 50000);
        const e = (v) => p.limitsConfig({ maxEdges: v }).maxEdges;
        assert.strictEqual(e(49), 500); assert.strictEqual(e(50), 50); assert.strictEqual(e(5000), 5000); assert.strictEqual(e(5001), 500);

        // Not a whole number, or not a number: the default, never "no limit".
        for (const bad of [0, -1, 1500.5, NaN, Infinity, -Infinity, '', ' ', 'abc', '1e4', '0x400', '2000px', true, null, {}, []])
            assert.strictEqual(e(bad), 500, JSON.stringify(bad));
        // Digits as text (from a settings field) are read.
        assert.strictEqual(e('800'), 800); assert.strictEqual(e(' 800 '), 800); assert.strictEqual(t('20000'), 20000);
        // One limit wrong leaves the other alone.
        assert.deepStrictEqual(p.limitsConfig({ maxTextSize: 'x', maxEdges: 900 }), { maxTextSize: 50000, maxEdges: 900 });
        """,
    )

    @Test
    fun themeVariablesKeepOnlyPlainNamesAndShortValues() = runNode(
        """
        const c = p.cleanThemeVariables;
        assert.deepStrictEqual(c({ primaryColor: '#ff0000', fontSize: 14, darkMode: true }),
            { primaryColor: '#ff0000', fontSize: 14, darkMode: true });
        // Not an object.
        for (const bad of [null, undefined, 'primaryColor', 42, [], ['#fff']]) assert.deepStrictEqual(c(bad), {});
        // Names that aren't plain identifiers, or that would reach the prototype.
        assert.deepStrictEqual(c({ 'primary-color': '#f00', '1x': 'a', '': 'a', 'a b': 'a', ['x'.repeat(65)]: 'a' }), {});
        assert.deepStrictEqual(c(JSON.parse('{"__proto__": {"polluted": 1}}')), {});
        assert.strictEqual({}.polluted, undefined);
        // Values that could close a style rule or open markup, objects, functions, non-finite numbers.
        assert.deepStrictEqual(c({ a: 'red; } body { display:none', b: '<script>', c: '{', d: { x: 1 }, e: [1], f: NaN, g: Infinity, h: null }), {});
        // Length boundary of a value: 200 kept, 201 dropped.
        assert.strictEqual(c({ v: 'a'.repeat(200) }).v.length, 200);
        assert.deepStrictEqual(c({ v: 'a'.repeat(201) }), {});
        // At most 200 keys.
        const many = {}; for (let i = 0; i < 250; i++) many['k' + i] = 'x';
        assert.strictEqual(Object.keys(c(many)).length, 200);
        // Fonts with commas and quotes are legitimate.
        assert.strictEqual(c({ fontFamily: '"Inter", Arial, sans-serif' }).fontFamily, '"Inter", Arial, sans-serif');
        """,
    )

    @Test
    fun projectThemeStartsFromBaseOrAPresetAndPicksItsBackground() = runNode(
        """
        const pt = p.projectThemeConfig;
        // Nothing usable: no project theme at all (the selected theme stays).
        for (const none of [null, undefined, 'x', 3, {}, { themeVariables: {} }, { themeVariables: { 'bad-name': 1 } }, { extends: 'blueprint' }])
            assert.strictEqual(pt(none), null, JSON.stringify(none));

        let r = pt({ themeVariables: { primaryColor: '#123456' } });
        assert.deepStrictEqual(r.config, { theme: 'base', themeVariables: { primaryColor: '#123456' } });
        assert.strictEqual(r.background, '#ffffff');

        // Extends a preset: its variables first, the project's win, and the preset's background.
        r = pt({ extends: 'blueprint', themeVariables: { primaryColor: '#ff0000' } });
        assert.strictEqual(r.config.theme, 'base');
        assert.strictEqual(r.config.themeVariables.primaryColor, '#ff0000');
        assert.strictEqual(r.config.themeVariables.lineColor, p.THEME_PRESETS['blueprint'].vars.lineColor);
        assert.strictEqual(r.background, '#0b2545');
        // The preset itself is never modified.
        assert.strictEqual(p.THEME_PRESETS['blueprint'].vars.primaryColor, '#13315c');

        // A background the project sets is used when it is a hex color; anything else falls back.
        assert.strictEqual(pt({ themeVariables: { background: '#222222' } }).background, '#222222');
        assert.strictEqual(pt({ themeVariables: { background: '#abc' } }).background, '#abc');
        assert.strictEqual(pt({ themeVariables: { background: 'red', primaryColor: '#000' } }).background, '#ffffff');
        assert.strictEqual(pt({ extends: 'blueprint', themeVariables: { background: 'url(x)' } }).background, '#0b2545');
        // Unknown or built-in names in "extends" start from base.
        assert.strictEqual(pt({ extends: 'dark', themeVariables: { a: 'b' } }).background, '#ffffff');
        assert.strictEqual(pt({ extends: '__proto__', themeVariables: { a: 'b' } }).config.themeVariables.a, 'b');
        """,
    )

    @Test
    fun diffMarksAcceptOnlyTheThreeKindsAndPlainObjects() = runNode(
        """
        assert.strictEqual(p.diffClass('added'), 'gh-diff-added');
        assert.strictEqual(p.diffClass('removed'), 'gh-diff-removed');
        assert.strictEqual(p.diffClass('changed'), 'gh-diff-changed');
        for (const bad of [undefined, null, '', 'Added', 'moved', 'added ', 1, {}]) assert.strictEqual(p.diffClass(bad), null);
        assert.deepStrictEqual(p.parseMarks('{"a":"added","b":"removed","c":"changed"}'), { a: 'added', b: 'removed', c: 'changed' });
        // Unknown kinds, over-long names, non-objects and broken JSON mark nothing.
        assert.deepStrictEqual(p.parseMarks('{"a":"zzz","b":1,"c":null}'), {});
        assert.deepStrictEqual(p.parseMarks(JSON.stringify({ ['x'.repeat(257)]: 'added', ok: 'added' })), { ok: 'added' });
        for (const bad of ['', null, undefined, '[]', '"x"', '42', '{', '{"a":"added"} x']) assert.deepStrictEqual(p.parseMarks(bad), {});
        assert.deepStrictEqual(p.parseMarks('{"__proto__":"added"}'), {});
        assert.strictEqual({}.polluted, undefined);
        """,
    )
}
