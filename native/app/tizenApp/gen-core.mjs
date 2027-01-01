// Generates both sides of the Samsung TV (WebAssembly) core bridge from the uniffi Kotlin bindings:
//   src/wasmJsMain/kotlin/com/ziptv/core/ziptv_core_tv.kt  same API as shared/…/ziptv_core.kt, calls over JSON
//   ../../core/src/web_gen.rs                           the Rust dispatch those calls land in
// Run after the core's bindings change (native/core/build.sh does it): node native/app/tizenApp/gen-core.mjs
// Network methods (async fn in the Rust, via maybe_async) become `suspend` on the TV.
// Objects the TV build leaves out (LAN server, casting, recorder, ad block) get do-nothing stand-ins.
import fs from 'fs';
import path from 'path';
import { fileURLToPath } from 'url';

const here = path.dirname(fileURLToPath(import.meta.url));
const KT_IN = path.join(here, '../shared/kotlin/com/ziptv/core/ziptv_core.kt');
const KT_OUT = path.join(here, 'src/wasmJsMain/kotlin/com/ziptv/core/ziptv_core_tv.kt');
const RS_DIR = path.join(here, '../../core/src');
const RS_OUT = path.join(RS_DIR, 'web_gen.rs');
// Core files compiled into the TV build (the rest are #[cfg(not(target_arch = "wasm32"))] in lib.rs).
const RS_TV = ['lib.rs', 'cloud.rs', 'tmdb.rs', 'user.rs', 'epg.rs', 'm3u.rs', 'names.rs', 'xtream.rs'];

const kt = fs.readFileSync(KT_IN, 'utf8').replace(/\r\n/g, '\n');
const lines = kt.split('\n');
const rs = Object.fromEntries(RS_TV.map(f => [f, fs.readFileSync(path.join(RS_DIR, f), 'utf8').replace(/\r\n/g, '\n')]));
const rsAll = Object.values(rs).join('\n');

const checksums = [...kt.matchAll(/uniffi_ziptv_core_checksum_(method|constructor|func)_(\w+?)\(/g)].map(m => [m[1], m[2]]);
const squash = s => s.replace(/_/g, '').toLowerCase();

// ---------- parse the Kotlin bindings ----------
function block(startIdx) { // lines from startIdx up to the line where braces/parens balance
  let depth = 0, out = [];
  for (let i = startIdx; i < lines.length; i++) {
    const l = lines[i];
    out.push(l);
    for (const ch of l.replace(/"(?:[^"\\]|\\.)*"/g, '')) { if (ch === '{' || ch === '(') depth++; else if (ch === '}' || ch === ')') depth--; }
    if (depth <= 0 && i > startIdx) return out;
  }
  return out;
}

const params = s => s.trim() === '' ? [] : splitTop(s).map(p => {
  const m = p.trim().match(/^`?(\w+)`?\s*:\s*(.+)$/);
  return { name: m[1], type: m[2].trim() };
});
function splitTop(s) { // split on commas outside <>
  const out = []; let depth = 0, cur = '';
  for (const ch of s) { if (ch === '<') depth++; if (ch === '>') depth--; if (ch === ',' && depth === 0) { out.push(cur); cur = ''; } else cur += ch; }
  if (cur.trim()) out.push(cur);
  return out;
}

const records = [], enums = [], objects = {}, callbacks = {}, funcs = [];
for (let i = 0; i < lines.length; i++) {
  const l = lines[i];
  let m;
  if ((m = l.match(/^data class (\w+) \($/))) {
    const body = block(i).slice(1, -1).join('\n').replace(/\/\*\*[\s\S]*?\*\//g, '');
    const fields = [...body.matchAll(/var `(\w+)`: ([^\n]+?),?\s*$/gm)].map(f => ({ name: f[1], type: f[2].replace(/,\s*$/, '').trim() }));
    records.push({ name: m[1], fields });
  } else if ((m = l.match(/^enum class (\w+) \{$/))) {
    const consts = [];
    for (let j = i + 1; !lines[j].includes('companion object'); j++) { const c = lines[j].trim().replace(/[,;]$/, ''); if (c) consts.push(c); }
    enums.push({ name: m[1], consts });
  } else if ((m = l.match(/^public interface (\w+)Interface \{$/))) {
    const methods = [];
    for (let j = i + 1; !lines[j].includes('companion object'); j++) {
      const f = lines[j].match(/^\s*fun `(\w+)`\((.*)\)(?:: (.+))?$/);
      if (f) methods.push({ name: f[1], params: params(f[2]), ret: f[3] ? f[3].trim() : null });
    }
    objects[m[1]] = { name: m[1], methods, ctor: null };
  } else if ((m = l.match(/^public interface (\w+) \{$/)) && !m[1].startsWith('Uniffi') && !m[1].startsWith('Ffi') && !['Disposable', 'FfiConverter'].includes(m[1])) {
    const methods = [];
    for (let j = i + 1; !lines[j].includes('companion object') && !lines[j].startsWith('}'); j++) {
      const f = lines[j].match(/^\s*fun `(\w+)`\((.*)\)(?:: (.+))?$/);
      if (f) methods.push({ name: f[1], params: params(f[2]), ret: f[3] ? f[3].trim() : null });
    }
    if (methods.length) callbacks[m[1]] = { name: m[1], methods };
  } else if ((m = l.match(/^(?:\s*\*\/)?\s?(@Throws\(CoreException::class\))?\s*fun `(\w+)`\((.*)\)(?:: (.+?))? \{$/)) && !l.includes('override')) {
    funcs.push({ name: m[2], params: params(m[3]), ret: m[4] ? m[4].trim() : null, throws: !!m[1] });
  }
}
// constructors + which methods throw, from each `open class X`
for (const o of Object.values(objects)) {
  const start = lines.findIndex(l => l.startsWith(`open class ${o.name}:`));
  const body = block(start);
  for (const b of body) {
    const c = b.match(/^    constructor\((`.*)\) :$/);
    if (c) o.ctor = params(c[1]);
  }
  const text = body.join('\n');
  for (const meth of o.methods) meth.throws = new RegExp(`@Throws\\(CoreException::class\\)override fun \`${meth.name}\`\\(`).test(text);
}

// ---------- match to the Rust ----------
function implBody(name) { // text of every `impl Name {` block in the TV build's files
  let out = '';
  const re = new RegExp(`\\nimpl ${name} \\{`, 'g');
  for (const src of Object.values(rs)) {
    let m;
    while ((m = re.exec(src))) {
      let depth = 0, i = m.index + m[0].length - 1;
      for (; i < src.length; i++) { if (src[i] === '{') depth++; else if (src[i] === '}' && --depth === 0) break; }
      out += src.slice(m.index, i + 1);
    }
  }
  return out;
}
const rustName = (kind, owner, ktName) => {
  const hit = checksums.find(([k, n]) => k === kind && (owner ? n.startsWith(owner.toLowerCase() + '_') && squash(n.slice(owner.length + 1)) === ktName.toLowerCase() : squash(n) === ktName.toLowerCase()));
  if (!hit) throw new Error(`no Rust name for ${owner ?? ''}.${ktName}`);
  return owner ? hit[1].slice(owner.length + 1) : hit[1];
};
for (const o of Object.values(objects)) {
  const body = implBody(o.name);
  o.onTv = body.length > 0;
  o.ctorRust = o.ctor ? rustName('constructor', o.name, checksums.find(([k, n]) => k === 'constructor' && n.startsWith(o.name.toLowerCase() + '_'))[1].slice(o.name.length + 1)) : null;
  for (const m of o.methods) {
    m.rust = rustName('method', o.name, m.name);
    m.async = o.onTv && new RegExp(`async fn ${m.rust}\\(`).test(body);
  }
}
for (const f of funcs) {
  f.rust = rustName('func', null, f.name);
  f.onTv = new RegExp(`pub fn ${f.rust}\\(`).test(rsAll);
}

// ---------- Kotlin ----------
const objNames = new Set(Object.keys(objects));
const cbNames = new Set(Object.keys(callbacks));
const snake = (rec, field) => { // the Rust field name, by position in the struct
  const m = rsAll.match(new RegExp(`pub struct ${rec} \\{([\\s\\S]*?)\\n\\}`));
  if (!m) return null;
  const names = [...m[1].matchAll(/^\s*pub (\w+):/gm)].map(x => x[1]);
  return names;
};
const variant = c => c.split('_').map(w => w[0] + w.slice(1).toLowerCase()).join('');
const encArg = p => objNames.has(p.type.replace('?', '')) ? `Core.enc(${p.name}.handle)` : cbNames.has(p.type) ? `Core.enc(Core.callbackId(${p.name}))` : `Core.enc(${p.name})`;
const sig = ps => ps.map(p => `\`${p.name}\`: ${p.type}`).join(', ');
const defaultOf = t => {
  if (!t) return '';
  if (t.endsWith('?')) return 'null';
  const d = { 'kotlin.String': '""', 'kotlin.Boolean': 'false', 'kotlin.Int': '0', 'kotlin.UInt': '0u', 'kotlin.Long': '0L', 'kotlin.ULong': '0uL',
    'kotlin.UShort': '0u', 'kotlin.Short': '0', 'kotlin.Double': '0.0', 'kotlin.Float': '0f', 'kotlin.ByteArray': 'ByteArray(0)' }[t];
  if (d) return d;
  if (t.startsWith('List<')) return 'emptyList()';
  if (t.startsWith('Map<')) return 'emptyMap()';
  return `throw UnsupportedOperationException("Not available on this TV")`;
};

let K = `// Generated by native/app/tizenApp/gen-core.mjs from shared/kotlin/com/ziptv/core/ziptv_core.kt - do not edit.
// The Samsung TV build's core API: the same names as the uniffi bindings, carried over JSON to the core
// compiled to WebAssembly (native/core/src/web.rs). Network calls are \`suspend\` here.
@file:Suppress("unused", "RedundantVisibilityModifier", "RemoveRedundantBackticks", "UNUSED_PARAMETER")
package com.ziptv.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

`;
for (const r of records) {
  const rn = snake(r.name);
  if (rn && rn.length !== r.fields.length) throw new Error(`field count differs for ${r.name}`);
  K += `@Serializable\ndata class ${r.name}(\n${r.fields.map((f, i) => `    @SerialName("${rn ? rn[i] : f.name}") var \`${f.name}\`: ${f.type},`).join('\n')}\n) {\n    companion object\n}\n\n`;
}
for (const e of enums) {
  K += `@Serializable\nenum class ${e.name} {\n${e.consts.map(c => `    @SerialName("${variant(c)}") ${c},`).join('\n')}\n    ;\n    companion object\n}\n\n`;
}
K += `sealed class CoreException(message: String): kotlin.Exception(message) {
    class Network(message: String) : CoreException(message)
    class Auth(message: String) : CoreException(message)
    class Storage(message: String) : CoreException(message)
}

`;
for (const c of Object.values(callbacks)) {
  K += `public interface ${c.name} {\n${c.methods.map(m => `    fun \`${m.name}\`(${sig(m.params)})${m.ret ? ': ' + m.ret : ''}`).join('\n')}\n    companion object\n}\n\n`;
}
// Objects left out on the TV are stubs, but these have a real answer there (Core.kt TvService).
const TV_BODY = {
  'LanServer.port': 'TvService.port()', 'LanServer.throughputBps': 'TvService.throughput()',
  'LanServer.probeSource': 'TvService.probe(url, headers, probeBytes, timeoutMs)',
};
for (const m of objects.LanServer.methods) if (m.name === 'probeSource') m.async = true;
// The catalog runs in the app's worker (host.js ZiptvRemote): all its calls are `suspend` but the link builders,
// which the page's own core answers.
const LINKS = ['catchupUrl', 'episodeUrl', 'liveUrl', 'movieUrl'];
for (const m of objects.Provider.methods) { m.remote = !LINKS.includes(m.name); m.suspend = m.remote; }
for (const o of Object.values(objects)) {
  const fn = m => `${m.async || m.suspend ? "suspend " : ""}fun \`${m.name}\`(${sig(m.params)}): ${m.ret ?? "Unit"}`;
  K += `public interface ${o.name}Interface {\n${o.methods.map(m => '    ' + fn(m)).join('\n')}\n    companion object\n}\n\n`;
  K += `open class ${o.name} internal constructor(internal val handle: Int) : AutoCloseable, ${o.name}Interface {\n`;
  if (o.ctor) {
    K += o.onTv
      ? `    constructor(${sig(o.ctor)}) : this(Core.construct("${o.name}", listOf(${o.ctor.map(encArg).join(', ')})))${o.name === 'Provider' ? ` { Core.remoteCreate(handle, listOf(${o.ctor.map(encArg).join(', ')})) }` : ''}\n`
      : `    constructor(${sig(o.ctor)}) : this(0)\n`;
  }
  K += `    override fun close() { if (handle != 0) Core.free(handle) }\n    fun destroy() = close()\n`;
  for (const m of o.methods) {
    const args = `listOf(${m.params.map(encArg).join(', ')})`;
    const body = !o.onTv ? TV_BODY[`${o.name}.${m.name}`] ?? (m.ret ? defaultOf(m.ret) : '{}')
      : m.remote ? `Core.callRemote(handle, "${o.name}.${m.rust}", ${args})`
      : m.async ? `Core.callAsync(handle, "${o.name}.${m.rust}", ${args})`
      : `Core.call(handle, "${o.name}.${m.rust}", ${args})`;
    K += !o.onTv && !m.ret ? `    override ${fn(m)} {}\n` : `    override ${fn(m)} = ${body}\n`;
  }
  K += `    companion object\n}\n\n`;
}
for (const f of funcs) {
  const s = `fun \`${f.name}\`(${sig(f.params)})${f.ret ? ': ' + f.ret : ''}`;
  K += f.onTv ? `${s} = Core.fn("${f.rust}", listOf(${f.params.map(encArg).join(', ')}))\n\n` : `${s} = ${defaultOf(f.ret)}\n\n`;
}
// callbacks back from the core
K += `internal fun dispatchCallback(o: Any, method: String, args: List<kotlinx.serialization.json.JsonElement>): kotlinx.serialization.json.JsonElement = when {\n`;
for (const c of Object.values(callbacks)) {
  for (const m of c.methods) {
    const call = `o.\`${m.name}\`(${m.params.map((p, i) => `Core.dec(args[${i}])`).join(', ')})`;
    K += `    o is ${c.name} && method == "${m.name}" -> ${m.ret ? `Core.enc(${call})` : `{ ${call}; kotlinx.serialization.json.JsonNull }`}\n`;
  }
}
K += `    else -> error("no callback $method")\n}\n`;
K = K.replace(/-> \{ (.*); kotlinx\.serialization\.json\.JsonNull \}/g, '-> run { $1; kotlinx.serialization.json.JsonNull }');

// ---------- Rust ----------
const rsArg = (p, i) => cbNames.has(p.type) ? `let a${i}: Box<dyn ${p.type}> = Box::new(JsCallback(arg::<u32>(&mut a)?));`
  : objNames.has(p.type.replace('?', '')) ? `let a${i} = get::<${p.type}>(arg::<u32>(&mut a)?)?;`
  : `let a${i} = arg(&mut a)?;`;
const argList = ps => ps.map((_, i) => `a${i}`).join(', ');
let R = `// Generated by native/app/tizenApp/gen-core.mjs from the uniffi Kotlin bindings - do not edit.
// The Samsung TV build's dispatch: JSON calls from the Kotlin/Wasm app (see web.rs).
#![allow(unused_mut, unused_variables, clippy::all)]
use crate::web::{arg, get, ok, put, res, Args, JsCallback};
use crate::*;
use serde_json::Value;

pub fn construct(ty: &str, a: &mut Args) -> Result<u32, String> {
    let mut a = std::mem::replace(a, Vec::new().into_iter());
    match ty {
`;
for (const o of Object.values(objects)) if (o.onTv && o.ctor) {
  R += `        "${o.name}" => { ${o.ctor.map(rsArg).join(' ')} Ok(put(${o.name}::${o.ctorRust}(${argList(o.ctor)}))) }\n`;
}
R += `        _ => Err(format!("no constructor {ty}")),\n    }\n}\n\npub fn call(h: u32, method: &str, a: &mut Args) -> Result<Value, String> {\n    let mut a = std::mem::replace(a, Vec::new().into_iter());\n    match method {\n`;
const arm = (o, m, aw) => `        "${o.name}.${m.rust}" => { let o = get::<${o.name}>(h)?; ${m.params.map(rsArg).join(' ')} ${m.throws ? 'res' : 'ok'}(o.${m.rust}(${argList(m.params)})${aw}) }\n`;
for (const o of Object.values(objects)) if (o.onTv) for (const m of o.methods) if (!m.async) R += arm(o, m, '');
R += `        _ => Err(format!("no method {method}")),\n    }\n}\n\npub async fn call_async(h: u32, method: String, mut a: Args) -> Result<Value, String> {\n    match method.as_str() {\n`;
for (const o of Object.values(objects)) if (o.onTv) for (const m of o.methods) if (m.async) R += arm(o, m, '.await');
R += `        _ => Err(format!("no async method {method}")),\n    }\n}\n\npub fn func(name: &str, a: &mut Args) -> Result<Value, String> {\n    let mut a = std::mem::replace(a, Vec::new().into_iter());\n    match name {\n`;
for (const f of funcs) if (f.onTv) R += `        "${f.rust}" => { ${f.params.map(rsArg).join(' ')} ${f.throws ? 'res' : 'ok'}(${f.rust}(${argList(f.params)})) }\n`;
R += `        _ => Err(format!("no function {name}")),\n    }\n}\n`;

fs.mkdirSync(path.dirname(KT_OUT), { recursive: true });
fs.writeFileSync(KT_OUT, K);
fs.writeFileSync(RS_OUT, R);
const count = Object.values(objects).reduce((n, o) => n + o.methods.length, 0);
console.log(`core bridge: ${records.length} records, ${enums.length} enums, ${Object.keys(objects).length} objects (${count} methods, ` +
  `${Object.values(objects).flatMap(o => o.methods).filter(m => m.async).length} async), ${funcs.length} functions; ` +
  `left out on TV: ${[...Object.values(objects).filter(o => !o.onTv).map(o => o.name), ...funcs.filter(f => !f.onTv).map(f => f.name)].join(', ')}`);
