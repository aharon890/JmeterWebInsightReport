'use strict';
/**
 * A reader for the PDF files Chromium prints (page.pdf()), written here with Node's own zlib so the print check
 * (offline-print.spec.ts, M-WIR-DISPLAY-04) depends on no PDF library. It reads what a page shows, not how the file
 * is built:
 *
 *   - every page's size (MediaBox), in PDF points;
 *   - every text run, decoded through its font's ToUnicode map, with the point where it starts on the page;
 *   - every painted thing — a filled or stroked path, a text run, an image — with its box on the page, cut to the
 *     clip in force when it was painted, whether it is ink (not white, not transparent) and, for a path, the clip
 *     rectangle it was painted under (a chart's canvas is drawn under its box's clip);
 *   - for an image with an alpha mask (a canvas Chromium printed as a picture), the box of the pixels that hold ink.
 *
 * What it does not do: fonts' glyph widths (a run's box is its start point plus an estimate), shading patterns,
 * annotations, encryption, object streams or cross-reference streams. Chromium writes none of the last three; if a
 * file ever holds one the reader says so rather than reading half of it.
 *
 * Coordinates: PDF's own, origin at the page's bottom left, y up, in points (1/72 inch).
 *
 * made with love for performance testing
 */
const zlib = require('zlib');

/* ------------------------------------------------------------------ objects */

function indexObjects(buf) {
  const s = buf.toString('latin1');
  if (/\/Type\s*\/ObjStm\b/.test(s)) throw new Error('pdf-reader: the file holds object streams, which this reader does not read');
  if (/\/Encrypt\b/.test(s)) throw new Error('pdf-reader: the file is encrypted');
  const objs = new Map();
  const re = /(?:^|[\r\n\s])(\d+)\s+(\d+)\s+obj\b/g;
  let m;
  while ((m = re.exec(s))) {
    const start = m.index + m[0].length;
    const end = s.indexOf('endobj', start);
    if (end < 0) break;
    objs.set(+m[1], { start, end });
    re.lastIndex = end;
  }
  return { s, buf, objs };
}

/* A small parser of PDF objects: dictionaries, arrays, names, numbers, strings, references. */
function parseValue(s, i) {
  const ws = /[\s\0]/;
  function skip() {
    for (;;) {
      while (i < s.length && ws.test(s[i])) i++;
      if (s[i] === '%') { while (i < s.length && s[i] !== '\n' && s[i] !== '\r') i++; continue; }
      return;
    }
  }
  function value() {
    skip();
    const c = s[i];
    if (c === '<' && s[i + 1] === '<') {
      i += 2;
      const d = {};
      for (;;) {
        skip();
        if (s[i] === '>' && s[i + 1] === '>') { i += 2; return d; }
        const k = value();
        d[k.name] = value();
      }
    }
    if (c === '[') {
      i++;
      const a = [];
      for (;;) { skip(); if (s[i] === ']') { i++; return a; } a.push(value()); }
    }
    if (c === '/') {
      let j = i + 1;
      while (j < s.length && !/[\s\0\/\[\]<>()%{}]/.test(s[j])) j++;
      const name = s.slice(i + 1, j).replace(/#([0-9a-fA-F]{2})/g, (_, h) => String.fromCharCode(parseInt(h, 16)));
      i = j;
      return { name };
    }
    if (c === '(') {
      let depth = 1, j = i + 1, out = '';
      while (j < s.length && depth > 0) {
        const ch = s[j];
        if (ch === '\\') {
          const n = s[j + 1];
          const map = { n: '\n', r: '\r', t: '\t', b: '\b', f: '\f', '(': '(', ')': ')', '\\': '\\' };
          if (n in map) { out += map[n]; j += 2; continue; }
          if (/[0-7]/.test(n)) { let o = ''; let k = j + 1; while (k < j + 4 && /[0-7]/.test(s[k])) o += s[k++]; out += String.fromCharCode(parseInt(o, 8)); j = k; continue; }
          j += 2; continue;
        }
        if (ch === '(') depth++;
        if (ch === ')') { depth--; if (depth === 0) break; }
        out += ch; j++;
      }
      i = j + 1;
      return { str: out };
    }
    if (c === '<') {
      const j = s.indexOf('>', i);
      const hex = s.slice(i + 1, j).replace(/\s+/g, '');
      i = j + 1;
      let out = '';
      for (let k = 0; k < hex.length; k += 2) out += String.fromCharCode(parseInt((hex.slice(k, k + 2) + '0').slice(0, 2), 16));
      return { str: out };
    }
    const m = /^([+-]?(?:\d+\.?\d*|\.\d+))(?:\s+(\d+)\s+R\b)?/.exec(s.slice(i, i + 40));
    if (m) {
      i += m[0].length;
      return m[2] !== undefined ? { ref: +m[1] } : +m[1];
    }
    const w = /^(true|false|null)/.exec(s.slice(i, i + 5));
    if (w) { i += w[0].length; return w[1] === 'null' ? null : w[1] === 'true'; }
    throw new Error(`pdf-reader: cannot read a value at ${i}: ${JSON.stringify(s.slice(i, i + 20))}`);
  }
  const v = value();
  return { v, i };
}

function makeDoc(buf) {
  const ix = indexObjects(buf);
  const cache = new Map();
  function obj(n) {
    if (cache.has(n)) return cache.get(n);
    const o = ix.objs.get(n);
    if (!o) throw new Error(`pdf-reader: object ${n} is missing`);
    const { v, i } = parseValue(ix.s, o.start);
    let streamAt = -1;
    const rest = ix.s.slice(i, i + 20);
    const sm = /^\s*stream(\r\n|\n|\r)/.exec(rest);
    if (sm) streamAt = i + sm[0].length;
    const out = { dict: v, streamAt };
    cache.set(n, out);
    return out;
  }
  function resolve(v) { return v && typeof v === 'object' && 'ref' in v ? obj(v.ref).dict : v; }
  function streamOf(n) {
    const o = obj(n);
    if (o.streamAt < 0) throw new Error(`pdf-reader: object ${n} has no stream`);
    const len = resolve(o.dict.Length);
    const raw = ix.buf.subarray(o.streamAt, o.streamAt + len);
    const f = resolve(o.dict.Filter);
    const filters = Array.isArray(f) ? f.map((x) => x.name) : f ? [f.name] : [];
    let data = raw;
    for (const name of filters) {
      if (name === 'FlateDecode') data = zlib.inflateSync(data);
      else return { data, filter: name, dict: o.dict };
    }
    return { data, filter: null, dict: o.dict };
  }
  return { obj, resolve, streamOf };
}

/* ------------------------------------------------------------------ fonts */

function readToUnicode(text) {
  const map = new Map();
  const hex = (h) => parseInt(h, 16);
  const toStr = (h) => { let out = ''; for (let k = 0; k < h.length; k += 4) out += String.fromCharCode(hex(h.slice(k, k + 4))); return out; };
  for (const block of text.match(/beginbfchar[\s\S]*?endbfchar/g) || []) {
    for (const m of block.matchAll(/<([0-9a-fA-F]+)>\s*<([0-9a-fA-F]*)>/g)) map.set(hex(m[1]), toStr(m[2]));
  }
  for (const block of text.match(/beginbfrange[\s\S]*?endbfrange/g) || []) {
    for (const m of block.matchAll(/<([0-9a-fA-F]+)>\s*<([0-9a-fA-F]+)>\s*(\[[^\]]*\]|<[0-9a-fA-F]*>)/g)) {
      const lo = hex(m[1]), hi = hex(m[2]);
      if (m[3][0] === '[') {
        const items = m[3].match(/<([0-9a-fA-F]*)>/g) || [];
        items.forEach((it, k) => map.set(lo + k, toStr(it.slice(1, -1))));
      } else {
        const base = m[3].slice(1, -1);
        const head = base.slice(0, -4), last = hex(base.slice(-4) || '0');
        for (let c = lo; c <= hi; c++) map.set(c, toStr(head) + String.fromCharCode(last + (c - lo)));
      }
    }
  }
  return map;
}

function fontOf(doc, ref) {
  const d = doc.resolve(ref);
  const twoByte = d.Subtype && d.Subtype.name === 'Type0';
  let toUnicode = null;
  if (d.ToUnicode && d.ToUnicode.ref) toUnicode = readToUnicode(doc.streamOf(d.ToUnicode.ref).data.toString('latin1'));
  return {
    decode(bytes) {
      let out = '';
      const step = twoByte ? 2 : 1;
      for (let k = 0; k + step - 1 < bytes.length; k += step) {
        const code = twoByte ? (bytes.charCodeAt(k) << 8) | bytes.charCodeAt(k + 1) : bytes.charCodeAt(k);
        out += toUnicode && toUnicode.has(code) ? toUnicode.get(code) : twoByte ? '\uFFFD' : String.fromCharCode(code);
      }
      return out;
    },
    glyphs(bytes) { return Math.floor(bytes.length / (twoByte ? 2 : 1)); },
  };
}

/* ------------------------------------------------------------------ content */

const mul = (a, b) => [a[0] * b[0] + a[1] * b[2], a[0] * b[1] + a[1] * b[3], a[2] * b[0] + a[3] * b[2],
  a[2] * b[1] + a[3] * b[3], a[4] * b[0] + a[5] * b[2] + b[4], a[4] * b[1] + a[5] * b[3] + b[5]];
const apply = (m, x, y) => [m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5]];
const boxOf = (pts) => {
  let x0 = Infinity, y0 = Infinity, x1 = -Infinity, y1 = -Infinity;
  for (const [x, y] of pts) { if (x < x0) x0 = x; if (y < y0) y0 = y; if (x > x1) x1 = x; if (y > y1) y1 = y; }
  return [x0, y0, x1, y1];
};
const cut = (a, b) => (b ? [Math.max(a[0], b[0]), Math.max(a[1], b[1]), Math.min(a[2], b[2]), Math.min(a[3], b[3])] : a.slice());
const empty = (b) => !(b[2] > b[0] && b[3] > b[1]) && !(b[2] >= b[0] && b[3] >= b[1] && (b[2] > b[0] || b[3] > b[1]));

function tokenize(src) {
  const toks = [];
  let i = 0;
  const n = src.length;
  while (i < n) {
    const c = src[i];
    if (/[\s\0]/.test(c)) { i++; continue; }
    if (c === '%') { while (i < n && src[i] !== '\n' && src[i] !== '\r') i++; continue; }
    if (c === '[' || c === ']') { toks.push({ punct: c }); i++; continue; }
    if (c === '(' || c === '/' || (c === '<' && src[i + 1] !== '<') || (c === '<' && src[i + 1] === '<')) {
      if (c === '<' && src[i + 1] === '<') {
        const { v, i: j } = parseValue(src, i); toks.push({ val: v }); i = j; continue;
      }
      const { v, i: j } = parseValue(src, i); toks.push({ val: v }); i = j; continue;
    }
    const m = /^[+-]?(?:\d+\.?\d*|\.\d+)/.exec(src.slice(i, i + 32));
    if (m) { toks.push({ val: +m[0] }); i += m[0].length; continue; }
    let j = i;
    while (j < n && !/[\s\0\[\]()<>\/%{}]/.test(src[j])) j++;
    if (j === i) j = i + 1;
    const op = src.slice(i, j);
    if (op === 'BI') {
      const end = src.indexOf('EI', j);
      i = end < 0 ? n : end + 2;
      toks.push({ op: 'BI' });
      continue;
    }
    toks.push({ op });
    i = j;
  }
  return toks;
}

function colourOf(args, space) {
  if (space === 'gray' || args.length === 1) return [args[0], args[0], args[0]];
  if (args.length === 3) return args;
  if (args.length === 4) { const [c, m, y, k] = args; return [(1 - c) * (1 - k), (1 - m) * (1 - k), (1 - y) * (1 - k)]; }
  return null;
}
const isWhite = (rgb) => rgb && rgb[0] > 0.98 && rgb[1] > 0.98 && rgb[2] > 0.98;

function runContent(doc, src, res, base, page, depth) {
  if (depth > 12) return;
  const resources = doc.resolve(res) || {};
  const fonts = {};
  const fontDict = doc.resolve(resources.Font) || {};
  const xobjs = doc.resolve(resources.XObject) || {};
  const gstates = doc.resolve(resources.ExtGState) || {};
  let gs = { ctm: base.slice(), clip: page.clipRoot ? page.clipRoot.slice() : null, clipRect: null, fill: [0, 0, 0], stroke: [0, 0, 0], fa: 1, sa: 1 };
  const stack = [];
  let path = [];
  let pendingClip = false;
  let text = null;
  const toks = tokenize(src);
  const args = [];
  let arr = null;
  const ink = (rgb, alpha) => alpha > 0.01 && !isWhite(rgb);
  const paintPath = (kind, filled, stroked) => {
    if (path.length) {
      let b = boxOf(path);
      if (pendingClip) {
        gs.clip = gs.clip ? cut(gs.clip, b) : b;
        gs.clipRect = gs.clip.slice();
      }
      if (filled || stroked) {
        const box = cut(b, gs.clip);
        if (!empty(box)) {
          const inked = (filled && ink(gs.fill, gs.fa)) || (stroked && ink(gs.stroke, gs.sa));
          page.paints.push({ kind: 'path', box, ink: inked, clip: gs.clipRect ? gs.clipRect.slice() : null });
        }
      }
    }
    path = [];
    pendingClip = false;
  };
  for (const t of toks) {
    if (t.punct === '[') { arr = []; continue; }
    if (t.punct === ']') { args.push(arr); arr = null; continue; }
    if ('val' in t) { if (arr) arr.push(t.val); else args.push(t.val); continue; }
    const op = t.op;
    const a = args.splice(0, args.length);
    switch (op) {
      case 'q': stack.push(JSON.parse(JSON.stringify(gs))); break;
      case 'Q': if (stack.length) gs = stack.pop(); break;
      case 'cm': gs.ctm = mul(a.slice(0, 6), gs.ctm); break;
      case 'gs': {
        const g = doc.resolve(gstates[a[0] && a[0].name]);
        if (g) { if (typeof g.ca === 'number') gs.fa = g.ca; if (typeof g.CA === 'number') gs.sa = g.CA; }
        break;
      }
      case 'rg': case 'g': case 'k': case 'sc': case 'scn': { const c = colourOf(a.filter((x) => typeof x === 'number'), op === 'g' ? 'gray' : null); if (c) gs.fill = c; break; }
      case 'RG': case 'G': case 'K': case 'SC': case 'SCN': { const c = colourOf(a.filter((x) => typeof x === 'number'), op === 'G' ? 'gray' : null); if (c) gs.stroke = c; break; }
      case 'm': case 'l': path.push(apply(gs.ctm, a[0], a[1])); break;
      case 'c': path.push(apply(gs.ctm, a[0], a[1]), apply(gs.ctm, a[2], a[3]), apply(gs.ctm, a[4], a[5])); break;
      case 'v': case 'y': path.push(apply(gs.ctm, a[0], a[1]), apply(gs.ctm, a[2], a[3])); break;
      case 're': {
        const [x, y, w, h] = a;
        path.push(apply(gs.ctm, x, y), apply(gs.ctm, x + w, y), apply(gs.ctm, x, y + h), apply(gs.ctm, x + w, y + h));
        break;
      }
      case 'h': break;
      case 'W': case 'W*': pendingClip = true; break;
      case 'n': paintPath('none', false, false); break;
      case 'S': case 's': paintPath(op, false, true); break;
      case 'f': case 'F': case 'f*': paintPath(op, true, false); break;
      case 'B': case 'B*': case 'b': case 'b*': paintPath(op, true, true); break;
      case 'BT': text = { tm: [1, 0, 0, 1, 0, 0], tlm: [1, 0, 0, 1, 0, 0], font: null, size: 0, lead: 0 }; break;
      case 'ET': text = null; break;
      case 'Tf': if (text) { text.font = fonts[a[0].name] || (fonts[a[0].name] = fontOf(doc, fontDict[a[0].name])); text.size = a[1]; } break;
      case 'Tm': if (text) { text.tm = a.slice(0, 6); text.tlm = a.slice(0, 6); } break;
      case 'Td': case 'TD': if (text) { text.tlm = mul([1, 0, 0, 1, a[0], a[1]], text.tlm); text.tm = text.tlm.slice(); if (op === 'TD') text.lead = -a[1]; } break;
      case 'TL': if (text) text.lead = a[0]; break;
      case 'T*': if (text) { text.tlm = mul([1, 0, 0, 1, 0, -text.lead], text.tlm); text.tm = text.tlm.slice(); } break;
      case 'Tj': case "'": case '"': case 'TJ': {
        if (!text || !text.font) break;
        if (op === "'" || op === '"') { text.tlm = mul([1, 0, 0, 1, 0, -text.lead], text.tlm); text.tm = text.tlm.slice(); }
        const parts = op === 'TJ' ? a[0] : [a[a.length - 1]];
        let str = '', glyphs = 0;
        for (const p of parts) if (p && typeof p === 'object' && 'str' in p) { str += text.font.decode(p.str); glyphs += text.font.glyphs(p.str); }
        if (!str) break;
        const m = mul(text.tm, gs.ctm);
        const [x, y] = apply(m, 0, 0);
        const scale = Math.hypot(m[2], m[3]) * text.size;
        const w = Math.hypot(m[0], m[1]) * text.size * 0.5 * glyphs;
        const box = cut([x, y - 0.2 * scale, x + w, y + 0.8 * scale], gs.clip);
        page.texts.push({ s: str, x, y, size: scale });
        if (!empty(box)) page.paints.push({ kind: 'text', box, ink: ink(gs.fill, gs.fa), clip: gs.clipRect ? gs.clipRect.slice() : null, s: str });
        // advance roughly, so a following Tj in the same BT does not stack on this one
        text.tm = mul([1, 0, 0, 1, text.size * 0.5 * glyphs, 0], text.tm);
        break;
      }
      case 'Do': {
        const name = a[0] && a[0].name;
        const ref = xobjs[name];
        if (!ref || !ref.ref) break;
        const xo = doc.obj(ref.ref).dict;
        const sub = xo.Subtype && xo.Subtype.name;
        if (sub === 'Image') {
          const corners = [apply(gs.ctm, 0, 0), apply(gs.ctm, 1, 0), apply(gs.ctm, 0, 1), apply(gs.ctm, 1, 1)];
          const full = boxOf(corners);
          const box = cut(full, gs.clip);
          if (!empty(box)) {
            const smask = xo.SMask && xo.SMask.ref;
            page.paints.push({
              kind: 'image', box, full, ink: gs.fa > 0.01, clip: gs.clipRect ? gs.clipRect.slice() : null,
              width: doc.resolve(xo.Width), height: doc.resolve(xo.Height), ref: ref.ref, smask: smask || null,
              colorSpace: xo.ColorSpace && xo.ColorSpace.name, filter: xo.Filter && xo.Filter.name,
              inkBox: smask ? maskInkBox(doc, smask, full) : null,
            });
          }
        } else if (sub === 'Form') {
          const fm = doc.resolve(xo.Matrix) || [1, 0, 0, 1, 0, 0];
          const ctm = mul(fm, gs.ctm);
          const bb = doc.resolve(xo.BBox);
          const savedClip = page.clipRoot;
          const clipBox = bb ? boxOf([apply(ctm, bb[0], bb[1]), apply(ctm, bb[2], bb[1]), apply(ctm, bb[0], bb[3]), apply(ctm, bb[2], bb[3])]) : null;
          page.clipRoot = clipBox ? (gs.clip ? cut(gs.clip, clipBox) : clipBox) : gs.clip;
          const fsrc = doc.streamOf(ref.ref).data.toString('latin1');
          runContent(doc, fsrc, xo.Resources || res, ctm, page, depth + 1);
          page.clipRoot = savedClip;
        }
        break;
      }
      default: break;
    }
  }
}

/** The box, on the page, of an alpha mask's pixels that are not fully transparent. */
function maskInkBox(doc, ref, full) {
  try {
    const st = doc.streamOf(ref);
    if (st.filter) return null;
    const w = doc.resolve(st.dict.Width), h = doc.resolve(st.dict.Height);
    const bpc = doc.resolve(st.dict.BitsPerComponent) || 8;
    if (bpc !== 8 || st.data.length < w * h) return null;
    let x0 = w, y0 = h, x1 = -1, y1 = -1, count = 0;
    for (let y = 0; y < h; y++) {
      const row = y * w;
      for (let x = 0; x < w; x++) {
        if (st.data[row + x] > 8) { count++; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y; }
      }
    }
    if (count === 0) return { box: null, pixels: 0, of: w * h };
    // image space: (0,0) at the top left of the image, which PDF maps from the unit square's (0,1)
    const fx = (x) => full[0] + (x / w) * (full[2] - full[0]);
    const fy = (y) => full[3] - (y / h) * (full[3] - full[1]);
    return { box: [fx(x0), fy(y1 + 1), fx(x1 + 1), fy(y0)], pixels: count, of: w * h };
  } catch (e) {
    return null;
  }
}

/* ------------------------------------------------------------------ pages */

function readPdf(buf) {
  const doc = makeDoc(buf);
  const s = buf.toString('latin1');
  const trailerRoot = [...s.matchAll(/\/Root\s+(\d+)\s+\d+\s+R/g)].pop();
  if (!trailerRoot) throw new Error('pdf-reader: no /Root');
  const root = doc.obj(+trailerRoot[1]).dict;
  const pages = [];
  const walk = (ref, inherited) => {
    const d = doc.obj(ref).dict;
    const inh = { Resources: d.Resources || inherited.Resources, MediaBox: d.MediaBox || inherited.MediaBox };
    if (d.Type && d.Type.name === 'Pages') { for (const k of doc.resolve(d.Kids)) walk(k.ref, inh); return; }
    pages.push({ ref, dict: d, inh });
  };
  walk(root.Pages.ref, {});
  return pages.map(({ dict, inh }, n) => {
    const mb = doc.resolve(inh.MediaBox).map((x) => doc.resolve(x));
    const page = { number: n + 1, box: mb, width: mb[2] - mb[0], height: mb[3] - mb[1], texts: [], paints: [], clipRoot: null };
    const contents = doc.resolve(dict.Contents);
    const refs = Array.isArray(contents) ? contents.map((c) => c.ref) : [dict.Contents.ref];
    const src = refs.map((r) => doc.streamOf(r).data.toString('latin1')).join('\n');
    runContent(doc, src, inh.Resources, [1, 0, 0, 1, 0, 0], page, 0);
    delete page.clipRoot;
    page.text = page.texts.map((t) => t.s).join('');
    return page;
  });
}

module.exports = { readPdf };
