// Multilingual STT eval: mixed-language clips -> Deepgram Nova-3 streaming with the old and new
// language params of each app, scored by word error rate and words tagged outside the picked languages.
// Usage: node scripts/dictation-eval/ml-eval.mjs [filter] [--runs=N] [--keyterms-ab] [--agent] [--fast]
// Own clips: clips/<id>.wav (16 kHz mono 16-bit) + clips/<id>.json {"langs":["ru","en"],"ref":"..."}.
// Uses the app's embedded Deepgram key (decoded from Secrets.kt, never printed).
import fs from 'node:fs';
import path from 'node:path';
import WebSocket from 'ws';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const repo = path.resolve(here, '../..');
const shared = path.join(repo, 'shared/dictation');
const cacheDir = path.join(here, '.cache');
fs.mkdirSync(cacheDir, { recursive: true });

const args = process.argv.slice(2);
const filter = args.find((a) => !a.startsWith('--')) ?? '';
const PACE_MS = args.includes('--fast') ? 25 : 100;
const keytermAb = args.includes('--keyterms-ab');
const useAgent = args.includes('--agent');
const RUNS = Number(args.find((a) => a.startsWith('--runs='))?.slice(7) ?? 1);

function deepgramKey() {
  const src = fs.readFileSync(path.join(repo, 'android/app/src/main/java/com/maxspeech/android/data/Secrets.kt'), 'utf8');
  const arr = (name) => [...src.match(new RegExp(`${name} = intArrayOf\\(([^)]*)\\)`))[1].matchAll(/0x[0-9A-Fa-f]+/g)].map((m) => parseInt(m[0], 16));
  const mask = arr('MASK');
  return Buffer.from(arr('BYTES').map((b, i) => b ^ mask[i % mask.length])).toString('utf8');
}
const KEY = process.env.DEEPGRAM_API_KEY || deepgramKey();

const VOICES = { en: 'aura-2-thalia-en', es: 'aura-2-carina-es', fr: 'aura-2-agathe-fr', de: 'aura-2-julius-de', it: 'aura-2-cinzia-it', nl: 'aura-2-beatrix-nl', ja: 'aura-2-izanami-ja' };
const NAMES = { en: 'English', es: 'Spanish', fr: 'French', de: 'German', it: 'Italian', nl: 'Dutch', ja: 'Japanese', ru: 'Russian', uk: 'Ukrainian', bg: 'Bulgarian', pl: 'Polish', pt: 'Portuguese', zh: 'Chinese', ko: 'Korean', hi: 'Hindi', ar: 'Arabic', tr: 'Turkish', vi: 'Vietnamese', id: 'Indonesian', th: 'Thai' };

const keyterms = fs.readFileSync(path.join(shared, 'keyterms.txt'), 'utf8')
  .split(/\r?\n/).map((l) => l.trim()).filter((l) => l && !l.startsWith('#'));

// ---- language params, mirroring each app ----
const OLD_MULTI = ['en', 'es', 'fr', 'de', 'hi', 'ru', 'pt', 'ja', 'it', 'nl'];
const configs = {
  // Android before: multilingual toggle on -> "multi", whatever was picked.
  'android-old': () => ({ language: 'multi', hints: [] }),
  // Desktop before: stt/deepgram.rs resolve_language with the 10-language multi list.
  'desktop-old': (langs) => {
    if (langs.length === 1) return { language: langs[0], hints: [] };
    const multi = langs.filter((c) => OLD_MULTI.includes(c));
    if (multi.length >= 2) return { language: 'multi', hints: [] };
    return { language: multi[0] ?? langs[0], hints: [] };
  },
  // After (both apps): one pick -> its own model; two or more -> multi biased to the picks.
  new: (langs) => (langs.length === 1 ? { language: langs[0], hints: [] } : { language: 'multi', hints: langs }),
};

function params({ language, hints }, withKeyterms) {
  let p = `model=nova-3&language=${language}&punctuate=true&interim_results=true&smart_format=true&numerals=false`
    + `&endpointing=${language === 'multi' ? 700 : 1100}&encoding=linear16&sample_rate=16000&channels=1`;
  for (const h of hints) p += `&language_hint=${h}`;
  if (withKeyterms) p += keyterms.map((t) => `&keyterm=${encodeURIComponent(t)}`).join('');
  return p;
}

// ---- audio ----
async function tts(text, voice) {
  const file = path.join(cacheDir, `${voice}-${Buffer.from(text).toString('base64url').slice(0, 80)}.pcm`);
  if (fs.existsSync(file)) return fs.readFileSync(file);
  const res = await fetch(`https://api.deepgram.com/v1/speak?model=${voice}&encoding=linear16&sample_rate=16000&container=none`, {
    method: 'POST',
    headers: { Authorization: `Token ${KEY}`, 'Content-Type': 'application/json' },
    body: JSON.stringify({ text }),
  });
  if (!res.ok) throw new Error(`tts ${res.status} ${await res.text()}`);
  const buf = Buffer.from(await res.arrayBuffer());
  fs.writeFileSync(file, buf);
  return buf;
}

const gap = Buffer.alloc(16000 * 2 * 0.25); // 250 ms between language switches
async function clipFor(c) {
  const parts = [];
  for (const [lang, text] of c.segs) parts.push(await tts(text, VOICES[lang]), gap);
  return Buffer.concat(parts);
}

function readWav16kMono(file) {
  const b = fs.readFileSync(file);
  const channels = b.readUInt16LE(22), rate = b.readUInt32LE(24), bits = b.readUInt16LE(34);
  if (channels !== 1 || rate !== 16000 || bits !== 16) throw new Error(`${path.basename(file)} must be 16 kHz mono 16-bit (got ${rate} Hz, ${channels} ch, ${bits} bit)`);
  let off = 12;
  while (off < b.length - 8) {
    const id = b.toString('ascii', off, off + 4), size = b.readUInt32LE(off + 4);
    if (id === 'data') return b.subarray(off + 8, off + 8 + size);
    off += 8 + size;
  }
  throw new Error(`${path.basename(file)}: no data chunk`);
}

// Mirrors the apps' streaming socket: commit is_final segments in order.
function sttStream(pcm, query) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`wss://api.deepgram.com/v1/listen?${query}`, { headers: { Authorization: `Token ${KEY}` } });
    const finals = [], wordLangs = [];
    ws.on('unexpected-response', (_req, res) => reject(new Error(`HTTP ${res.statusCode} ${res.headers['dg-error'] ?? ''}`)));
    ws.on('open', async () => {
      for (let i = 0; i < pcm.length; i += 3200) {
        ws.send(pcm.subarray(i, i + 3200));
        await new Promise((r) => setTimeout(r, PACE_MS));
      }
      ws.send(Buffer.alloc(16000));
      ws.send(JSON.stringify({ type: 'Finalize' }));
      ws.send(JSON.stringify({ type: 'CloseStream' }));
    });
    ws.on('message', (data, isBinary) => {
      if (isBinary) return;
      const m = JSON.parse(data.toString());
      if (m.type !== 'Results' || !m.is_final) return;
      const alt = m.channel.alternatives[0];
      if (alt.transcript) finals.push(alt.transcript);
      for (const w of alt.words ?? []) if (w.language) wordLangs.push(w.language.split('-')[0]);
    });
    ws.on('error', reject);
    ws.on('close', () => resolve({ text: finals.join(' '), wordLangs }));
  });
}

// ---- scoring ----
const CJK = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]/u;
function tokens(s) {
  const out = [];
  for (const w of s.normalize('NFKC').toLowerCase().replace(/[\p{P}\p{S}]/gu, ' ').split(/\s+/).filter(Boolean)) {
    if (CJK.test(w)) out.push(...[...w]); else out.push(w);
  }
  return out;
}
function wer(ref, hyp) {
  const r = tokens(ref), h = tokens(hyp);
  const d = Array.from({ length: r.length + 1 }, (_, i) => [i, ...Array(h.length).fill(0)]);
  for (let j = 1; j <= h.length; j++) d[0][j] = j;
  for (let i = 1; i <= r.length; i++) for (let j = 1; j <= h.length; j++) {
    d[i][j] = Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + (r[i - 1] === h[j - 1] ? 0 : 1));
  }
  return r.length ? d[r.length][h.length] / r.length : 0;
}
// Share of the input's words the cleanup kept: a translated or transliterated part drops it sharply.
function keptRatio(input, output) {
  const left = new Map();
  for (const t of tokens(output)) left.set(t, (left.get(t) ?? 0) + 1);
  const inp = tokens(input);
  let kept = 0;
  for (const t of inp) if (left.get(t) > 0) { kept++; left.set(t, left.get(t) - 1); }
  return inp.length ? kept / inp.length : 1;
}

// ---- agent cleanup (same Voice Agent + deliver_text trick as AgentEnhanceClient.kt) ----
function cleanupPrompt(langs, withLanguageLine) {
  let p = `${fs.readFileSync(path.join(shared, 'agent_cleanup.txt'), 'utf8')}\n\nStyle: natural and clean, in the speaker's own voice.`;
  p += `\n${fs.readFileSync(path.join(shared, 'multilingual_rules.txt'), 'utf8')}`;
  if (withLanguageLine) p += `\nThe speaker's languages: ${langs.map((c) => NAMES[c] ?? c).join(', ')}. Keep every part in the language it was spoken in.`;
  return `${p}\n\nContext (reference only, never copy it into the output):\nApp: Messages`;
}
function agentCleanup(text, prompt) {
  return new Promise((resolve) => {
    const ws = new WebSocket('wss://agent.deepgram.com/v1/agent/converse', { headers: { Authorization: `Token ${KEY}` } });
    let keep;
    const done = (v) => { clearInterval(keep); clearTimeout(timer); try { ws.close(); } catch {} resolve(v); };
    const timer = setTimeout(() => done(null), 15000);
    ws.on('message', (data, isBinary) => {
      if (isBinary) return;
      const m = JSON.parse(data.toString());
      if (m.type === 'Welcome') {
        ws.send(JSON.stringify({
          type: 'Settings',
          audio: { input: { encoding: 'linear16', sample_rate: 16000 }, output: { encoding: 'linear16', sample_rate: 16000, container: 'none' } },
          agent: {
            language: 'en',
            listen: { provider: { type: 'deepgram', model: 'nova-3' } },
            think: {
              provider: { type: 'open_ai', model: 'gpt-5.4-mini' },
              prompt,
              functions: [{ name: 'deliver_text', description: 'Deliver the final cleaned dictation text to be typed.', parameters: { type: 'object', properties: { text: { type: 'string' } }, required: ['text'] } }],
            },
            speak: { provider: { type: 'deepgram', model: 'aura-2-thalia-en' } },
          },
        }));
      } else if (m.type === 'SettingsApplied') {
        keep = setInterval(() => ws.send(Buffer.alloc(3840)), 120);
        ws.send(JSON.stringify({ type: 'InjectUserMessage', content: `<t>${text}</t>` }));
      } else if (m.type === 'FunctionCallRequest') {
        done(JSON.parse(m.functions[0].arguments).text.trim());
      } else if (m.type === 'Error') {
        done(`ERROR ${m.description ?? m.message}`);
      }
    });
    ws.on('error', () => done(null));
  });
}

// ---- run ----
const cases = JSON.parse(fs.readFileSync(path.join(here, 'ml-cases.json'), 'utf8'))
  .map((c) => ({ ...c, ref: c.segs.map((s) => s[1]).join(' ') }));
const clipsDir = path.join(here, 'clips');
if (fs.existsSync(clipsDir)) {
  for (const f of fs.readdirSync(clipsDir).filter((f) => f.endsWith('.json'))) {
    const meta = JSON.parse(fs.readFileSync(path.join(clipsDir, f), 'utf8'));
    cases.push({ id: `clip:${f.slice(0, -5)}`, langs: meta.langs, ref: meta.ref, wav: path.join(clipsDir, f.replace(/\.json$/, '.wav')) });
  }
}

const variants = [];
for (const name of Object.keys(configs)) variants.push({ name, kt: true });
if (keytermAb) variants.push({ name: 'new', kt: false, label: 'new-no-keyterms' });

const results = [];
const pct = (x) => (x == null ? '  err' : `${(x * 100).toFixed(0).padStart(4)}%`);
console.log(`${'case'.padEnd(18)} ${variants.map((v) => (v.label ?? v.name).padStart(16)).join(' ')}   (WER / words in an unpicked language)`);
for (const c of cases.filter((c) => !filter || c.id.includes(filter))) {
  let pcm;
  try { pcm = c.wav ? readWav16kMono(c.wav) : await clipFor(c); } catch (e) { console.log(`${c.id}: ${e.message}`); continue; }
  const row = { id: c.id, langs: c.langs, ref: c.ref, runs: {} };
  await Promise.all(variants.map(async (v) => {
    const cfg = configs[v.name](c.langs);
    try {
      // Streaming results vary run to run, so average over --runs.
      const tries = [];
      for (let i = 0; i < RUNS; i++) tries.push(await sttStream(pcm, params(cfg, v.kt)));
      const mean = (xs) => (xs.length ? xs.reduce((a, b) => a + b, 0) / xs.length : null);
      const offs = tries.filter((t) => t.wordLangs.length).map((t) => t.wordLangs.filter((l) => !c.langs.includes(l)).length / t.wordLangs.length);
      row.runs[v.label ?? v.name] = {
        cfg, text: tries[0].text, texts: tries.map((t) => t.text), wer: mean(tries.map((t) => wer(c.ref, t.text))),
        off: mean(offs), wordLangs: [...new Set(tries.flatMap((t) => t.wordLangs))],
      };
    } catch (e) {
      row.runs[v.label ?? v.name] = { cfg, error: e.message };
    }
  }));
  if (useAgent && row.runs.new?.text) {
    const input = row.runs.new.text;
    const [a, b] = await Promise.all([agentCleanup(input, cleanupPrompt(c.langs, false)), agentCleanup(input, cleanupPrompt(c.langs, true))]);
    row.agent = Object.fromEntries([['current', a], ['with-languages', b]].map(([k, out]) => [k, out == null ? null : { out, wer: wer(c.ref, out), kept: keptRatio(input, out) }]));
  }
  results.push(row);
  const cell = (r) => (r?.error ? '         error' : `${pct(r.wer)} / ${r.off == null ? '  n/a' : pct(r.off)}`);
  console.log(`${c.id.padEnd(18)} ${variants.map((v) => cell(row.runs[v.label ?? v.name]).padStart(16)).join(' ')}`);
  for (const [k, r] of Object.entries(row.runs)) if (r.error) console.log(`   ${k}: ${r.error}`);
  if (row.agent) for (const [k, r] of Object.entries(row.agent)) console.log(`   agent ${k.padEnd(14)} ${r ? `${pct(r.wer)} kept ${pct(r.kept)}  ${r.out}` : 'no reply'}`);
}

const avg = (k) => {
  const xs = results.map((r) => r.runs[k]?.wer).filter((x) => x != null);
  return xs.length ? xs.reduce((a, b) => a + b, 0) / xs.length : null;
};
console.log(`${'MEAN WER'.padEnd(18)} ${variants.map((v) => pct(avg(v.label ?? v.name)).padStart(16)).join(' ')}`);
if (useAgent) {
  for (const k of ['current', 'with-languages']) {
    const xs = results.map((r) => r.agent?.[k]?.wer).filter((x) => x != null);
    console.log(`agent ${k.padEnd(14)} mean WER ${pct(xs.reduce((a, b) => a + b, 0) / xs.length)}`);
  }
}
fs.writeFileSync(path.join(here, 'ml-last-run.json'), JSON.stringify(results, null, 2));
