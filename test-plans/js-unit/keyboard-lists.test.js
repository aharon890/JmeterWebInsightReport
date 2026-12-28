/**
 * What went with the mouse alone (F-262): a request's chip in the filter bar and its colour, a Requests row's charts, an
 * Errors row's details, and the i beside a name; and the order of the charts, the order and the width of a table's columns (F-286). Each is a real control with its name and its state, and a list that can
 * hold hundreds is one stop of the Tab key with the arrow keys inside it, as in the Live Insight Dashboard.
 * What a browser makes of it (Tab itself, a visible focus) is keyboard.spec.ts.
 *
 * Run: node test-plans/js-unit/keyboard-lists.test.js
 */
'use strict';

const assert = require('assert');
const { reportPage, runOf, run } = require('./chart-page');

const START = Date.UTC(2026, 0, 1, 10, 0, 0);
const NAMES = ['GET /search', 'POST /checkout?a="1"&b=<i>', "it's \\ odd", 'Pay'];

/** A page whose requests are NAMES, 'Pay' inside the transaction 'GET /search'; `rows`: with its Requests and Errors rows. */
function openPage(rows) {
    const data = runOf(START, 20, Object.fromEntries(NAMES.map((n, i) => [n, () => 100 * (i + 1)])));
    data.transactionHierarchy = { 'GET /search': ['Pay'] };
    data.errorRecords = [0, 1, 2].map((i) => ({ timestamp: START + i * 1000, sampler: NAMES[i], code: '500', url: 'http://shop/' + i }));
    const page = reportPage(data), $ = (s) => page.document.querySelector(s), $$ = (s) => page.document.querySelectorAll(s);
    page.showToast = () => { };
    if (rows) {
        for (const [table, names, set] of [['samplerTable', NAMES, (r, i) => r.setAttribute('data-sampler', NAMES[i])],
            ['errorDetailsTable', NAMES.slice(0, 3), (r, i) => { r.setAttribute('data-error-idx', i); r.setAttribute('data-sampler', NAMES[i]); }]]) {
            const body = $('#' + table + ' tbody'), row = body.querySelector('tr').outerHTML;
            body.innerHTML = names.map(() => row).join('');
            body.querySelectorAll('tr').forEach((r, i) => { set(r, i); if (r.querySelector('.sampler-name-text')) r.querySelector('.sampler-name-text').textContent = names[i]; });
        }
        page.initSamplerTable(data);
        page.initErrorTables(data);
    }
    page.initFilterBar(data);
    page.initSummaryResponseTimeChart(data);
    return { page, data, $, $$, at: () => page.document.activeElement,
        chip: (name) => $$('#samplerFilterList label').find((l) => l.getAttribute('data-sampler-name') === name.toLowerCase()),
        stops: (list) => $$(list + ' [tabindex="0"]').filter((e) => /^(BUTTON|INPUT)$/.test(e.nodeName)) };
}

/** An element in words. Compare these and never the elements: a comparison that fails prints both sides, and an element leads
 *  to the whole page and its charts. */
const tag = (e) => e && e.localName + ' ' + e.nth + ' "' + (e.getAttribute('aria-label') || e.className) + '"';

const tests = [];
const test = (name, fn) => tests.push({ name, fn });

test('a chip is a check box with its request\'s name, and Space hides the lines of that request alone', async () => {
    const { page, chip } = openPage();
    const lines = () => page.chart('summary-response-time-chart').getOption().series.map((s) => s.name).filter((n) => NAMES.includes(n));
    for (const name of NAMES.slice(0, 3)) {
        const box = chip(name).querySelector('input[type="checkbox"]');
        assert.deepStrictEqual([box.getAttribute('aria-label'), box.checked], [name, true]);
        assert.strictEqual(chip(name).querySelectorAll('.sampler-checkbox-box').length, 1);
        assert.strictEqual(tag(chip(name).querySelector('.sampler-checkbox-box')), tag(box), 'what is seen is the check box itself');
        box.press(' ');
        await page.settled();
        assert.deepStrictEqual([box.checked, chip(name).classList.contains('checked'), lines().includes(name)], [false, false, false], name);
        box.press(' ');
        await page.settled();
        assert.deepStrictEqual([box.checked, chip(name).classList.contains('checked'), lines().includes(name)], [true, true, true], name);
    }
});

test('the chips are one stop of the Tab key; the arrow keys, Home and End go over what is shown of them', () => {
    const { page, $$, at, stops, chip } = openPage(true);
    const list = '#samplerFilterList', controls = () => $$(list + ' .sampler-checkbox-box, ' + list + ' button.sampler-color-dot');
    assert.strictEqual(controls().length, 9, 'Total has no colour to choose');
    page.toggleTransactionChildrenVisibility(true);
    assert.deepStrictEqual(stops(list).map(tag), [tag(controls()[0])]);
    controls()[0].focus();
    controls().slice(1).forEach((next) => { at().press('ArrowRight'); assert.strictEqual(tag(at()), tag(next)); assert.deepStrictEqual(stops(list).map(tag), [tag(next)]); });
    at().press('ArrowRight');
    assert.strictEqual(tag(at()), tag(controls()[8]));
    at().press('Home');
    at().press('ArrowLeft');
    assert.strictEqual(tag(at()), tag(controls()[0]));
    assert.strictEqual(at().press('End', { ctrlKey: true }), true, 'Ctrl+End is the browser\'s');

    chip('Pay').querySelector('input').focus();
    page.toggleTransactionChildrenVisibility(false);
    assert.strictEqual(chip('Pay').style.display, 'none');
    assert.deepStrictEqual(stops(list).map(tag), [tag(controls()[0])], 'the stop was on a chip that is hidden now');
    at().press('ArrowLeft');
    controls()[0].focus();
    at().press('End');
    assert.deepStrictEqual([at().getAttribute('aria-label'), !at().closest('label').style.display], ['Colour of ' + NAMES[2], true], 'a hidden chip takes no focus');
});

test('a colour dot is a button that opens the picker on the colour in use, and a colour in it closes it', () => {
    const { page, $, at, stops, chip } = openPage(), dot = chip(NAMES[1]).querySelector('.sampler-color-dot');
    assert.deepStrictEqual([dot.nodeName, dot.getAttribute('aria-label')], ['BUTTON', 'Colour of ' + NAMES[1]]);
    dot.focus();
    dot.press('Enter');
    const popup = $('.color-picker-popup.open');
    assert.deepStrictEqual([popup.getAttribute('role'), popup.getAttribute('aria-label')], ['dialog', 'Colour of ' + NAMES[1]]);
    assert.strictEqual(tag(at()), tag(popup.querySelector('.color-swatch.selected')));
    assert.deepStrictEqual([at().getAttribute('aria-pressed'), at().getAttribute('aria-label')], ['true', page.PALETTES['default'][1]]);
    const all = popup.querySelectorAll('.color-swatch');
    assert.ok(all.every((s) => s.nodeName === 'BUTTON'));
    at().press('ArrowDown');
    assert.strictEqual(tag(at()), tag(all[9]), 'a row further down');
    assert.deepStrictEqual(popup.querySelectorAll('.color-swatch').filter((s) => s.tabIndex === 0).map(tag), [tag(all[9])]);
    assert.strictEqual(popup.querySelector('input').getAttribute('aria-label'), 'Custom...');
    at().press('Enter');
    assert.deepStrictEqual([popup.classList.contains('open'), tag(at()), page.customColors[NAMES[1]]], [false, tag(dot), all[9].getAttribute('data-color')]);
    assert.strictEqual(chip(NAMES[1]).querySelector('input').checked, true, 'the chip itself was not pressed');

    dot.press('Enter');
    assert.strictEqual(tag(at()), tag(all[9]), 'opened again: on the colour now in use');
    at().press('Escape');
    assert.deepStrictEqual([popup.classList.contains('open'), tag(at())], [false, tag(dot)]);
    dot.press('Enter');
    $('.tab-btn').focus();
    assert.strictEqual(popup.classList.contains('open'), false, 'the keyboard went on to something else');
    assert.strictEqual(stops('#samplerFilterList').filter((e) => !e.closest('.color-picker-popup')).length, 1);
});

for (const [what, table, wide, detail, name] of [
    ['a request\'s ▼ opens its charts', '#samplerTable', NAMES.length, '.sampler-detail-row', 'Charts of '],
    ['an error\'s ▼ opens its details', '#errorDetailsTable', 3, '.error-detail-row', 'Details of ']]) {
    test(what + ', says whether they are open, and the rows are one stop of the Tab key', () => {
        const { $$, at, stops } = openPage(true), openers = () => $$(table + ' .wir-row-open');
        assert.strictEqual(openers().length, wide);
        openers().forEach((b) => { assert.strictEqual(b.nodeName, 'BUTTON'); assert.ok(b.getAttribute('th:aria-label').startsWith("${'" + name)); assert.strictEqual(b.getAttribute('aria-expanded'), 'false'); });
        const all = openers();
        assert.deepStrictEqual(stops(table).filter((b) => b.matches('.wir-row-open')).map(tag), [tag(all[0])]);
        all[0].focus();
        at().press('ArrowDown');
        assert.strictEqual(tag(at()), tag(all[1]));
        at().press('Enter');
        assert.deepStrictEqual([all[1].getAttribute('aria-expanded'), $$(table + ' ' + detail).length], ['true', 1]);
        assert.strictEqual(tag(at()), tag(all[1]), 'the keyboard stays on it');
        at().press(' ');
        assert.deepStrictEqual([all[1].getAttribute('aria-expanded'), $$(table + ' ' + detail).length], ['false', 0]);
        all[1].closest('tr').cells[1].click();
        assert.deepStrictEqual([all[1].getAttribute('aria-expanded'), $$(table + ' ' + detail).length], ['true', 1], 'a click on the row, as before');
    });
}

test('a request\'s name is text that can be marked and copied: it is in no button', () => {
    const { $$ } = openPage(true), names = $$('#samplerTable .sampler-name-text');
    assert.deepStrictEqual(names.map((n) => n.textContent), NAMES);
    assert.strictEqual(names.filter((n) => n.closest('button')).length, 0);
    assert.ok(names.every((n) => n.parentElement.children.indexOf(n.parentElement.querySelector('.wir-row-open')) < n.parentElement.children.indexOf(n)), 'the ▼ stands before it, which shows a cut name whole');
});

test('after a click the keys are the page\'s: Space and the arrows scroll it, Alt+Left goes back; with the keyboard they are the control\'s', () => {
    const { page, $, $$, at, chip } = openPage(true);
    page.initChartDragDrop();
    page.initColumnDragDrop();
    page.initColumnResize();
    page.initNoteIcons();
    const click = (what, focused) => { what.dispatchEvent({ type: 'pointerdown' }); (focused || what).focus(); what.click(); return focused || what; };
    const isThePages = (el, keys, why) => keys.forEach(([key, more]) => { el.focus(); assert.strictEqual(el.press(key, more), true, why + ': ' + key); });
    const rows = () => $$('#samplerTable .sampler-detail-row').length, charts = () => $$('#timelineChartContainer .timeline-chart-section').map((s) => s.getAttribute('data-chart-id')).join();
    const columns = () => $$('#samplerTable thead th').map((th) => th.getAttribute('data-col-id')).join(), was = [charts(), columns()];

    const opener = click($$('#samplerTable .wir-row-open')[0]);
    assert.strictEqual(rows(), 1);
    assert.strictEqual(opener.press('ArrowDown'), true);
    assert.strictEqual(tag(at()), tag(opener), 'the keyboard stays');
    opener.press(' ');
    assert.deepStrictEqual([rows(), at() === opener], [1, false], 'Space leaves the charts open, and goes to the page');

    const label = chip(NAMES[1]), box = click(label.querySelector('.sampler-name'), label.querySelector('input'));
    assert.strictEqual(box.checked, false, 'the click itself');
    assert.strictEqual(box.press('ArrowRight'), true);
    box.press(' ');
    assert.deepStrictEqual([box.checked, at() === box], [false, false]);

    const handle = click($('#timelineChartContainer .chart-drag-handle'));
    isThePages(handle, [['ArrowDown'], [' ']], 'a chart\'s ☰');
    const heading = click($$('#samplerTable thead .wir-sort-btn')[1]);
    isThePages(heading, [['ArrowLeft', { altKey: true }], ['ArrowRight', { altKey: true, shiftKey: true }]], 'a heading');
    assert.deepStrictEqual([charts(), columns()], was);
    assert.strictEqual($('#samplerTable').classList.contains('cols-frozen'), false);

    const dot = label.querySelector('.sampler-color-dot');
    click(dot);
    const swatch = click($('.color-picker-popup.open .color-swatch'));
    assert.strictEqual(tag($('.color-picker-popup.open')), null);
    assert.deepStrictEqual([at() === dot, swatch.press('ArrowRight')], [false, true], 'a colour clicked on does not leave the arrows with the chips');

    $('.tab-btn').press('Tab');
    handle.focus();
    assert.strictEqual(handle.press('ArrowDown'), false, 'come to with the Tab key it has its keys');
    assert.notStrictEqual(charts(), was[0]);
    handle.dispatchEvent({ type: 'pointerdown' });
    assert.strictEqual(handle.press('ArrowUp'), false, 'and a click on what the keyboard is at leaves them');
});

test('another window in between changes nothing: after a click the keys stay the page\'s, with the keyboard the control\'s', () => {
    const { page, $, $$ } = openPage(true), rows = () => $$('#samplerTable .sampler-detail-row').length;
    page.initColumnDragDrop();
    page.initColumnResize();
    const heading = $$('#samplerTable thead .wir-sort-btn')[1], opener = $$('#samplerTable .wir-row-open')[0];
    const clickAndScroll = (el) => { el.dispatchEvent({ type: 'pointerdown' }); el.focus(); el.click(); el.press('ArrowDown'); };
    const whose = [[opener, ' '], [heading, 'ArrowLeft', { altKey: true }]].map(([el, key, more]) => {
        clickAndScroll(el);
        page.leaveAndReturn();
        return el.press(key, more) ? 'the page\'s' : 'the control\'s';
    });
    assert.deepStrictEqual([whose, rows()], [['the page\'s', 'the page\'s'], 1], 'Space leaves the charts open, Alt+Left goes back');
    $('.tab-btn').focus();
    $('.tab-btn').press('Tab');
    heading.focus();
    page.leaveAndReturn();
    assert.strictEqual(heading.press('ArrowRight', { altKey: true }), false, 'come to with the Tab key it still moves its column');
});

test('a click on the heading the keyboard is at leaves it its keys, after its column has moved too', () => {
    const { page, $$ } = openPage(true), heading = $$('#samplerTable thead .wir-sort-btn')[1];
    page.initColumnDragDrop();
    heading.focus();
    heading.dispatchEvent({ type: 'pointerdown' });
    heading.click();
    assert.deepStrictEqual(['ArrowRight', 'ArrowLeft'].map((key) => heading.press(key, { altKey: true })), [false, false], 'Alt+Left is not the browser\'s Back');
});

test('a colour clicked on leaves the keyboard to the page: the one in use, and where a click gives a button no focus', () => {
    for (const which of ['.color-swatch.selected', '.color-swatch']) {
        const { $, at, chip } = openPage(), dot = chip(NAMES[1]).querySelector('.sampler-color-dot');
        dot.dispatchEvent({ type: 'pointerdown' });
        dot.focus();
        dot.click();
        const popup = $('.color-picker-popup.open'), swatch = popup.querySelector(which);
        swatch.dispatchEvent({ type: 'pointerdown' });
        swatch.dispatchEvent({ type: 'click', detail: 1 });
        assert.deepStrictEqual([popup.classList.contains('open'), at() === dot], [false, false], which + ': Space would open the picker again');
    }
});

test('a search that hides the row the Tab key would come to leaves the table a stop that is shown', () => {
    const { page, $$, stops } = openPage(true), t = page.WIR.table.table('samplerTable');
    const nameOf = (b) => b.closest('tr').getAttribute('data-sampler');
    assert.strictEqual(nameOf(stops('#samplerTable').filter((b) => b.matches('.wir-row-open'))[0]), NAMES[0]);
    t.state.q = 'odd';
    page.WIR.table.applyRows('samplerTable');
    const stop = stops('#samplerTable').filter((b) => b.matches('.wir-row-open'));
    assert.deepStrictEqual(stop.map(nameOf), [NAMES[2]]);
    stop[0].focus();
    stop[0].press('End');
    assert.strictEqual(tag(page.document.activeElement), tag(stop[0]), 'the hidden rows are passed over');
    assert.ok($$('#samplerTable .wir-row-open').length === NAMES.length);
});

test('the i beside a name and a heading: its words show while the keyboard is on it, Escape and leaving close them', () => {
    const { page, $, $$ } = openPage();
    page.initNoteIcons();
    const icons = $$('.sampler-note-icon, .info-icon');
    assert.strictEqual(icons.length, 2);
    for (const icon of icons) {
        const open = () => icon.classList.contains('expanded');
        assert.strictEqual(icon.nodeName, 'BUTTON');
        assert.strictEqual(icon.getAttribute('th:aria-label'), icon.getAttribute('th:title'), 'its name is its words, not "i"');
        icon.focus();
        assert.strictEqual(open(), true);
        $('.tab-btn').focus();
        assert.strictEqual(open(), false);
        icon.focus();
        icon.press('Escape');
        assert.strictEqual(open(), false);
        icon.press('Enter');
        $('.tab-btn').focus();
        assert.strictEqual(open(), true, 'a press keeps it open, as a click always did');
        icon.focus();
        icon.press('Enter');
        assert.strictEqual(open(), false);
        $('.tab-btn').focus();
        icon.focus();
        icon.press('Enter');
        $('.tab-btn').focus();
        assert.strictEqual(open(), true, 'the first press on a note that opened by itself keeps it too');
        icon.press('Enter');
        icon.dispatchEvent({ type: 'pointerdown' });
        icon.focus();
        assert.strictEqual(open(), false, 'the mouse opens it with its click, not by the focus the click gives');
    }
});

test('a note near the edge of the window, or of a table that scrolls, runs left from it', () => {
    const { page, $ } = openPage(true), note = $('.info-icon'), inTable = $('#samplerTable .sampler-note-icon'), width = page.document.documentElement.clientWidth;
    const place = (e, left, right) => { e.getBoundingClientRect = () => ({ left, right }); };
    const says = (icon, left) => { place(icon, left, left + 16); page.toggleNote(icon); return [icon.classList.contains('note-runs-left'), icon.style['--note-right'], icon.style['--note-width']]; };
    page.initNoteIcons();
    assert.deepStrictEqual(says(note, 240)[0], false);
    assert.deepStrictEqual(says(note, width - 80), [true, '-56px', '300px'], '8 px from the window\'s edge');
    assert.deepStrictEqual(says(note, width - 332)[0], false, 'just room enough');
    place(inTable.closest('.table-wrapper'), 20, 300);
    assert.deepStrictEqual(says(inTable, 120), [true, '-156px', '264px'], 'in a narrow window the table is the room');

    page.populatePresetSelect = () => { };   // a select has no options in small-dom.js
    page.initCharts(page.globalChartData);
    page.toggleNote(note);
    assert.deepStrictEqual([says(note, 240)[0], note.classList.contains('expanded')], [false, true], 'opened with room enough');
    place(note, width - 80, width - 64);
    page.tellWindow('resize');
    assert.strictEqual(note.classList.contains('note-runs-left'), true, 'the window was made smaller while it is open');
});

test('Up and Down on a chart\'s ☰ move it past the next one shown, which is remembered, and the keyboard stays on it', () => {
    const { page, $, $$, at } = openPage(), kept = {};
    page.WIR.reportMemory.write = (name, value) => { kept[name] = value; };
    page.initChartDragDrop();
    page.nameChartButtons();
    const order = () => $$('#timelineChartContainer .timeline-chart-section').filter((s) => !s.classList.contains('chart-hidden')).map((s) => s.getAttribute('data-chart-id'));
    const said = () => page.document.getElementById('chartSays').textContent, was = order(), card = $('[data-chart-id="' + was[1] + '"]');
    assert.strictEqual($$('.chart-drag-handle').length, 13);
    assert.ok($$('.chart-drag-handle').every((h) => h.tabIndex === 0 && /^Move: ./.test(h.getAttribute('aria-label'))));
    $('[data-chart-id="' + was[2] + '"]').classList.add('chart-hidden');

    const handle = card.querySelector('.chart-drag-handle');
    handle.focus();
    assert.strictEqual(handle.press('ArrowDown'), false, 'the page does not scroll as well');
    assert.deepStrictEqual(order(), [was[0], was[3], was[1], ...was.slice(4)], 'past the hidden one');
    assert.deepStrictEqual([at() === handle, said()], [true, page.headingText(card) + ': 3 of ' + (was.length - 1)]);
    assert.deepStrictEqual(Array.from(kept.chartLayout).filter((c) => !c.hidden).map((c) => c.id), order());
    handle.press('ArrowUp');
    handle.press('ArrowUp');
    assert.deepStrictEqual(order(), [was[1], was[0], ...was.slice(3)]);
    handle.press('ArrowUp');
    assert.deepStrictEqual([order()[0], said()], [was[1], page.headingText(card) + ': 1 of ' + (was.length - 1)], 'there is none before it');
});

test('Alt and the arrow keys on a heading move its column, and with Shift change its width, as JMeter\'s tables have it', () => {
    const { page, $, $$, at } = openPage(true), kept = {};
    page.WIR.reportMemory.write = (name, value) => { kept[name] = value; };
    page.initColumnDragDrop();
    page.initColumnResize();
    const heads = () => $$('#samplerTable thead th'), names = () => heads().map((th) => th.querySelector('.wir-sort-btn').textContent.trim());
    const cells = () => $$('#samplerTable tbody tr')[0].cells.map((c) => c.getAttribute('data-was')), said = () => page.document.getElementById('chartSays').textContent;
    $$('#samplerTable tbody tr')[0].cells.forEach((c, i) => c.setAttribute('data-was', i));
    page.WIR.table.toggleColumn('samplerTable', '2');
    const button = heads()[1].querySelector('.wir-sort-btn');
    button.focus();
    assert.strictEqual(button.press('ArrowRight', { altKey: true }), false, 'not the browser\'s Forward');
    assert.deepStrictEqual([names().slice(0, 5), cells().slice(0, 5)], [['Sampler', 'Errors', 'Error %', '# Samples', 'Average (ms)'], ['0', '2', '3', '1', '4']], 'past the hidden Errors');
    assert.deepStrictEqual([at() === button, said()], [true, '# Samples: column 3 of 14']);
    assert.deepStrictEqual(Array.from(kept.columnOrder).slice(0, 5), [0, 2, 3, 1, 4]);
    button.press('ArrowLeft', { altKey: true });
    button.press('ArrowLeft', { altKey: true });
    assert.strictEqual(button.press('ArrowLeft', { altKey: true }), false, 'nor its Back, at the edge');
    assert.deepStrictEqual([names()[0], said()], ['# Samples', '# Samples: column 1 of 14']);
    assert.strictEqual(button.press('ArrowLeft'), true, 'without Alt the key is the page\'s');

    for (const [table, id] of [['samplerTable', '1'], ['errorDetailsTable', 'message']]) {
        const th = $('#' + table + ' th[data-col-id="' + id + '"]'), sort = th.querySelector('.wir-sort-btn'), width = () => parseInt(th.style.width, 10);
        sort.focus();
        assert.strictEqual(sort.press('ArrowRight', { altKey: true, shiftKey: true }), false);
        const wide = width();
        sort.press('ArrowRight', { altKey: true, shiftKey: true });
        assert.ok(wide > 0 && $('#' + table).classList.contains('cols-frozen'), table);
        assert.match(said(), /: \d+ px wide$/);
        assert.ok(kept.columnWidths, 'remembered');
        assert.match(sort.getAttribute('aria-keyshortcuts'), /Alt\+Shift\+ArrowRight$/);
        assert.strictEqual(/Alt\+ArrowRight/.test(sort.getAttribute('aria-keyshortcuts')), table === 'samplerTable', 'the errors\' columns do not move');
    }
});

run(tests);
