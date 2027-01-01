// The core for the Samsung TV build: regenerate the bridge, cargo (wasm32), wasm-bindgen (no-modules,
// loaded by host.js as `wasm_bindgen`). Usage: node build-core.mjs <out dir>   (Gradle :tizenApp:coreWasm)
import { execFileSync } from 'child_process';
import path from 'path';
import { fileURLToPath } from 'url';

const here = path.dirname(fileURLToPath(import.meta.url));
const core = path.join(here, '../../core');
const out = path.resolve(process.argv[2] ?? path.join(here, 'build/generated/coreWeb'));
const run = (cmd, args, cwd = core) => execFileSync(cmd, args, { cwd, stdio: 'inherit' });

run('node', [path.join(here, 'gen-core.mjs')]);
run('cargo', ['build', '--lib', '--release', '--target', 'wasm32-unknown-unknown']);
run('wasm-bindgen', ['--target', 'no-modules', '--no-typescript', '--out-dir', out, 'target/wasm32-unknown-unknown/release/ziptv_core.wasm']);
