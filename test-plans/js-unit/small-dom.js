/**
 * As much of a page as report.js needs to run in Node: elements made from the page's HTML, found by the selectors the
 * page uses, with events that bubble, the keyboard focus, and inline handlers (onclick="..."). LID's tests have the same
 * file, tests/js-unit/small-dom.js; what a key does is to be read the same way in both tools.
 *
 * What this is NOT: a browser. Nothing has a place or a style: a hidden tab is read from its class, every element is as
 * wide as `sizes` says, and what is drawn, scrolled or covered is Playwright's (test-plans/playwright). A selector or a
 * call this file does not know throws, so a test cannot pass on a path that went nowhere.
 */
'use strict';

const VOID = /^(area|base|br|col|hr|img|input|link|meta|source|wbr)$/;
const ENTITIES = { amp: '&', lt: '<', gt: '>', quot: '"', mdash: '\u2014' };
const decode = (s) => s.replace(/&(#x?[0-9a-f]+|\w+);/gi, (all, e) =>
    e[0] === '#' ? String.fromCodePoint(e[1].toLowerCase() === 'x' ? parseInt(e.slice(2), 16) : +e.slice(1)) : ENTITIES[e] || all);
const encode = (s) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
const camel = (s) => s.replace(/-(\w)/g, (all, c) => c.toUpperCase());

/** One selector without a comma, as steps from its last part back: [{ tests, within }], within ' ' or '>' to the step before. */
function steps(selector) {
    const out = [];
    let within = null;
    for (let rest = selector.trim(); rest;) {
        const gap = /^(\s*>\s*|\s+)/.exec(rest);
        if (gap) { within = gap[0].trim() || ' '; rest = rest.slice(gap[0].length); }
        const tests = [];
        for (let m; (m = /^([a-z][\w-]*|\*)|^\.([\w-]+)|^#([\w-]+)|^\[([\w-]+)(?:(\*?)=(?:"((?:[^"\\]|\\.)*)"|([\w-]+)))?\]|^:not\(([^)]+)\)|^:nth-child\((\d+)\)|^:(focus-visible)/i.exec(rest));) {
            const [all, tag, cls, id, attr, part, quoted, plain, not, nth, focused] = m;
            const value = quoted === undefined ? plain : quoted.replace(/\\([0-9a-f]{1,6}) ?|\\(.)/gi, (x, hex, c) => (hex ? String.fromCodePoint(parseInt(hex, 16)) : c));
            if (tag) tests.push((e) => tag === '*' || e.localName === tag.toLowerCase());
            else if (cls) tests.push((e) => e.classList.contains(cls));
            else if (id) tests.push((e) => e.id === id);
            else if (attr) tests.push((e) => e.hasAttribute(attr) && (value === undefined || (part ? e.getAttribute(attr).includes(value) : e.getAttribute(attr) === value)));
            else if (not) tests.push((e) => !e.matches(not));
            else if (focused) tests.push((e) => e.isFocused);
            else tests.push((e) => e.parentElement && e.parentElement.children.indexOf(e) === nth - 1);
            rest = rest.slice(all.length);
        }
        if (!tests.length) throw new Error('small-dom.js does not know the selector ' + selector);
        out.push({ tests, within });
    }
    return out;
}
function fits(element, parts, at) {
    if (!parts[at].tests.every((t) => t(element))) return false;
    if (at === 0) return true;
    for (let up = element.parentElement; up; up = up.parentElement) {
        if (fits(up, parts, at - 1)) return true;
        if (parts[at].within === '>') return false;
    }
    return false;
}
const parsed = new Map();
function parts(selector) {
    if (!parsed.has(selector)) parsed.set(selector, selector.split(',').map(steps));
    return parsed.get(selector);
}

function makeDocument(options) {
    const { sizes = () => [900, 350], runInline = () => { throw new Error('no page to run an inline handler in'); } } = options || {};

    /* Every node leads to all others, and a failed assertion walks and prints whatever it can list: over nodes it found no end
       and took all of the PC's memory. So the links between nodes are not listed, and two nodes differ in `nth`. */
    let made = 0;
    class Node0 {
        constructor() {
            this.nth = ++made;
            Object.defineProperties(this, { parentNode: { value: null, writable: true }, childNodes: { value: [], writable: true } });
        }
        get parentElement() { return this.parentNode instanceof Element ? this.parentNode : null; }
        get children() { return this.childNodes.filter((c) => c instanceof Element); }
        get firstChild() { return this.childNodes[0] || null; }
        get lastChild() { return this.childNodes[this.childNodes.length - 1] || null; }
        get textContent() { return this.childNodes.map((c) => c.textContent).join(''); }
        set textContent(v) { this.replace([new Text(String(v))]); }
        contains(other) { for (let n = other; n; n = n.parentNode) if (n === this) return true; return false; }
        get isConnected() { return document.contains(this); }
        remove() {
            if (!this.parentNode) return;
            if (this.contains(document.activeElement)) focused = null;   // the browser drops the focus, and says nothing
            this.parentNode.childNodes.splice(this.parentNode.childNodes.indexOf(this), 1);
            this.parentNode = null;
        }
        insertAt(at, child) {
            if (child instanceof Fragment) { child.childNodes.slice().forEach((c, i) => this.insertAt(at + i, c)); return child; }
            child.remove();
            this.childNodes.splice(at, 0, child);
            child.parentNode = this;
            return child;
        }
        removeChild(child) { child.remove(); return child; }
        appendChild(child) { child.remove(); return this.insertAt(this.childNodes.length, child); }
        replace(children) { this.childNodes.slice().forEach((c) => c.remove()); children.forEach((c) => this.appendChild(c)); }
        insertBefore(node, before) {
            node.remove();
            return before ? this.insertAt(this.childNodes.indexOf(before), node) : this.appendChild(node);
        }
        after(node) { node.remove(); this.parentNode.insertAt(this.parentNode.childNodes.indexOf(this) + 1, node); }
        before(node) { node.remove(); this.parentNode.insertAt(this.parentNode.childNodes.indexOf(this), node); }
        querySelectorAll(selector) {
            const wanted = parts(selector), out = [];
            (function down(n) { n.children.forEach((c) => { if (wanted.some((p) => fits(c, p, p.length - 1))) out.push(c); down(c); }); })(this);
            return out;
        }
        querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
        addEventListener(type, listener, how) { (this.listeners || (this.listeners = [])).push({ type, listener, capture: how === true }); }
        removeEventListener(type, listener) { this.listeners = (this.listeners || []).filter((l) => l.type !== type || l.listener !== listener); }
        /** Sends an event through the page and says whether nothing prevented its default. */
        dispatchEvent(event) {
            const path = [];
            for (let n = this; n; n = n.parentNode) path.push(n);
            let stopped = false;
            Object.assign(event, { target: this, defaultPrevented: false, preventDefault() { event.defaultPrevented = true; },
                stopPropagation() { stopped = true; }, composedPath: () => path });
            for (const n of path) {
                event.currentTarget = n;
                const inline = n.getAttribute && n.getAttribute('on' + event.type);
                if (inline) runInline(n, inline, event);
                (n.listeners || []).slice().forEach((l) => { if (l.type === event.type) l.listener.call(n, event); });
                if (stopped || event.bubbles === false) break;
            }
            return !event.defaultPrevented;
        }
    }
    class Text extends Node0 {
        constructor(text) { super(); this.data = text; this.nodeType = 3; }
        get textContent() { return this.data; }
    }
    class Fragment extends Node0 { }
    class Element extends Node0 {
        constructor(name) {
            super();
            const element = this;
            this.localName = name; this.tagName = this.nodeName = name.toUpperCase(); this.nodeType = 1; this.attributes = {}; this.offsets = {};
            this.style = new Proxy({}, { get: (t, k) => (k === 'setProperty' ? (name, value) => { t[name] = value; } : t[k]), set(t, k, v) { if (k === 'cssText') { Object.keys(t).forEach((x) => delete t[x]); readStyle(t, v); } else t[k] = v; return true; } });
            this.dataset = new Proxy({}, {
                get: (t, k) => (typeof k === 'string' && element.hasAttribute(data(k)) ? element.getAttribute(data(k)) : undefined),
                set: (t, k, v) => { element.setAttribute(data(k), v); return true; }
            });
            const names = () => (element.getAttribute('class') || '').split(/\s+/).filter(Boolean);
            const write = (list) => element.setAttribute('class', list.join(' '));
            this.classList = {
                contains: (c) => names().includes(c), add: (...cs) => write([...new Set([...names(), ...cs])]), remove: (...cs) => write(names().filter((n) => !cs.includes(n))),
                toggle(c, on) { const want = on === undefined ? !this.contains(c) : !!on; if (want) this.add(c); else this.remove(c); return want; }
            };
            this.checked = false;
        }
        getAttribute(k) { return k in this.attributes ? this.attributes[k] : null; }
        hasAttribute(k) { return k in this.attributes; }
        setAttribute(k, v) { this.attributes[k] = String(v); if (k === 'style') this.style.cssText = String(v); if (k === 'checked') this.checked = true; }
        removeAttribute(k) { delete this.attributes[k]; }
        get innerHTML() { return this.childNodes.map((c) => (c instanceof Text ? encode(c.data) : c.outerHTML)).join(''); }
        set innerHTML(html) { this.replace(parse(String(html))); }
        insertAdjacentHTML(where, html) {
            if (where !== 'beforeend') throw new Error('small-dom.js does not insert ' + where);
            parse(html).forEach((c) => this.appendChild(c));
        }
        get outerHTML() {
            return '<' + this.localName + Object.entries(this.attributes).map(([k, v]) => ' ' + k + '="' + v.replace(/&/g, '&amp;').replace(/"/g, '&quot;') + '"').join('') + '>'
                + (VOID.test(this.localName) ? '' : this.innerHTML + '</' + this.localName + '>');
        }
        matches(selector) { return parts(selector).some((p) => fits(this, p, p.length - 1)); }
        closest(selector) { for (let e = this; e; e = e.parentElement) if (e.matches(selector)) return e; return null; }
        /* a table's parts */
        get tHead() { return this.children.find((c) => c.localName === 'thead') || null; }
        get tBodies() { return this.children.filter((c) => c.localName === 'tbody'); }
        get rows() { return this.querySelectorAll('tr'); }
        get cells() { return this.children.filter((c) => /^t[dh]$/.test(c.localName)); }
        get cellIndex() { return this.parentElement.cells.indexOf(this); }
        get nextSibling() { const all = this.parentNode.childNodes; return all[all.indexOf(this) + 1] || null; }
        get nextElementSibling() { const all = this.parentElement.children; return all[all.indexOf(this) + 1] || null; }
        get previousElementSibling() { const all = this.parentElement.children; return all[all.indexOf(this) - 1] || null; }
        get isFocused() { return document.activeElement === this; }
        get tabIndex() { return this.hasAttribute('tabindex') ? +this.getAttribute('tabindex') : /^(a|button|input|select|textarea)$/.test(this.localName) ? 0 : -1; }
        set tabIndex(v) { this.setAttribute('tabindex', v); }
        /** On the page and in a tab that is open. */
        get shown() { for (let e = this; e; e = e.parentElement) if (e.style.display === 'none' || (e.classList.contains('tab-panel') && !e.classList.contains('active'))) return false; return this.isConnected; }
        getClientRects() { return this.shown ? [this.getBoundingClientRect()] : []; }
        getBoundingClientRect() { const [width, height] = this.shown ? sizes(this) : [0, 0]; return { left: 0, top: 0, right: width, bottom: height, x: 0, y: 0, width, height }; }
        scrollIntoView() { }
        get clientWidth() { return this.getBoundingClientRect().width; }
        get clientHeight() { return this.getBoundingClientRect().height; }
        get offsetWidth() { return this.clientWidth; }
        get offsetHeight() { return this.clientHeight; }
        get scrollHeight() { return this.clientHeight; }
        focus() {
            if (focused === this || !this.isConnected) return;
            this.ownerBlur();
            focused = this;
            this.dispatchEvent({ type: 'focus', bubbles: false });
            this.dispatchEvent({ type: 'focusin' });
        }
        ownerBlur() { const was = focused; focused = null; if (was) { was.dispatchEvent({ type: 'blur', bubbles: false, relatedTarget: this }); was.dispatchEvent({ type: 'focusout', relatedTarget: this }); } }
        blur() { if (focused === this) this.ownerBlur.call(null); }
        /** A click, as the mouse or a script gives it: a check box changes and says so, and a label presses its own. */
        click() {
            const label = this.closest('label'), own = label && label.querySelector('input, button, select, textarea');
            const inButton = this.closest('button, input, select, textarea, a');
            if (own && !(inButton && label.contains(inButton))) { if (this.dispatchEvent({ type: 'click' })) own.click(); return; }
            if (this.localName === 'a' && this.hasAttribute('download')) document.downloads.push({ name: this.download, href: this.href });
            const box = this.localName === 'input' && this.getAttribute('type') === 'checkbox';
            if (box) this.checked = !this.checked;
            if (this.dispatchEvent({ type: 'click' })) { if (box) { this.dispatchEvent({ type: 'input' }); this.dispatchEvent({ type: 'change' }); } } else if (box) this.checked = !this.checked;
        }
        /** A key on this element as a browser gives it: Enter and Space press a button, Space a check box, unless a listener
         *  has taken the focus off it. True: nothing was done with it on the page, so the browser does what it does. */
        press(key, more) {
            const focusedHere = document.activeElement === this;
            if (!this.dispatchEvent({ type: 'keydown', key, ctrlKey: false, altKey: false, metaKey: false, shiftKey: false, ...more })) return false;
            if (focusedHere && document.activeElement !== this) return true;
            if (this.localName === 'button' && (key === 'Enter' || key === ' ')) this.click();
            if (this.localName === 'input' && this.getAttribute('type') === 'checkbox' && key === ' ') this.click();
            return true;
        }
    }
    const data = (k) => 'data-' + k.replace(/[A-Z]/g, (c) => '-' + c.toLowerCase());
    const readStyle = (style, text) => text.split(';').forEach((d) => { const at = d.indexOf(':'); if (at > 0) style[camel(d.slice(0, at).trim())] = d.slice(at + 1).trim(); });
    // Attributes that are also properties, as the page writes them.
    for (const [property, attribute] of Object.entries({ id: 'id', className: 'class', title: 'title', type: 'type', href: 'href', download: 'download', placeholder: 'placeholder', colSpan: 'colspan' })) {
        Object.defineProperty(Element.prototype, property, { get() { return this.getAttribute(attribute) || ''; }, set(v) { this.setAttribute(attribute, v); } });
    }
    for (const property of ['value', 'disabled', 'selected']) {
        Object.defineProperty(Element.prototype, property, { get() { return property in this.offsets ? this.offsets[property] : property === 'value' ? this.getAttribute('value') || '' : this.hasAttribute(property); }, set(v) { this.offsets[property] = v; } });
    }

    function parse(html) {
        const root = new Node0(), open = [root];
        const token = /<!--[\s\S]*?-->|<!doctype[^>]*>|<\/([a-z][\w-]*)\s*>|<([a-z][\w-]*)((?:\s+[^\s=>/]+(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?)*)\s*\/?>|[^<]+|</gi;
        for (let m; (m = token.exec(html));) {
            const top = open[open.length - 1];
            if (m[1]) { const at = open.map((e) => e.localName).lastIndexOf(m[1].toLowerCase()); if (at > 0) open.length = at; } else if (m[2]) {
                const e = new Element(m[2].toLowerCase());
                for (const a of m[3].matchAll(/([^\s=>/]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?/g)) e.setAttribute(a[1], decode(a[2] ?? a[3] ?? a[4] ?? ''));
                top.appendChild(e);
                if (/^(script|style)$/.test(e.localName)) {   // its text is no HTML
                    const end = token.lastIndex + html.slice(token.lastIndex).search(new RegExp('</' + e.localName + '[\\s/>]', 'i'));
                    e.appendChild(new Text(html.slice(token.lastIndex, end)));
                    token.lastIndex = html.indexOf('>', end) + 1;
                } else if (!VOID.test(e.localName)) open.push(e);
            } else if (!/^<[!]/.test(m[0])) top.appendChild(new Text(decode(m[0])));
        }
        return root.childNodes.slice();
    }

    let focused = null;
    const document = new Node0();
    document.downloads = []; // { name, href }: what a script's link saved
    Object.defineProperties(document, {
        activeElement: { get: () => focused || document.body },
        body: { get: () => document.querySelector('body') },
        documentElement: { get: () => document.querySelector('html') }
    });
    document.createElement = (name) => new Element(name.toLowerCase());
    document.createDocumentFragment = () => new Fragment();
    document.createTextNode = (text) => new Text(String(text));
    document.getElementById = (id) => document.querySelector('#' + id);
    document.write = (html) => document.replace(parse(html));
    return document;
}

module.exports = { makeDocument };

// made with love for performance testing
