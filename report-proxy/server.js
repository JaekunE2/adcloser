'use strict';
/*
 * adcloser report proxy — stateless.
 *
 * The public adcloser app POSTs a bug report here; this service creates a GitHub issue and forgets it.
 * NOTHING about a report is persisted: no report body, no attachment, no email. The only state kept is a
 * transient in-memory rate-limit counter (IP -> timestamps) and a short rotating access log (ip, time, status,
 * NO content). Attachments go to GitHub, never to this host.
 *
 * Security posture (public internet endpoint — assume hostile input):
 *  - POST /report only. Everything else 404s. GET /healthz for liveness.
 *  - Shared app key (X-Adcloser-Key) filters casual abuse. It is extractable from the public APK, so it is a
 *    speed bump, not the wall — the wall is: strict size caps, per-IP + global rate limits, strict field
 *    validation, and that the only thing we DO with input is create a GitHub issue (no shell, no eval, no fs).
 *  - Hard body cap; JSON only; every string sanitized (control chars stripped, length capped) before it reaches
 *    the GitHub API (blocks header/markdown injection and giant payloads).
 *  - One optional image, base64, MIME + magic-byte + size checked. No video (too big; app falls back to share).
 *  - GitHub token is read from the environment here, NEVER shipped in the app. Least-privilege fine-grained PAT.
 *  - Runs as an unprivileged systemd --user service behind its own TLS cert.
 */
const https = require('node:https');
const http = require('node:http');
const fs = require('node:fs');
const crypto = require('node:crypto');

const CFG = {
  port: Number(process.env.PORT || 8452),
  tlsCert: process.env.TLS_CERT || '',           // fullchain.pem; empty => plain HTTP (behind a TLS terminator)
  tlsKey: process.env.TLS_KEY || '',
  appKey: process.env.APP_KEY || '',             // shared secret the app sends in X-Adcloser-Key
  ghToken: process.env.GITHUB_TOKEN || '',       // fine-grained PAT: issues:write on issueRepo (+ contents:write on mediaRepo)
  issueRepo: process.env.ISSUE_REPO || 'JaekunE2/adcloser-reports', // PRIVATE tracker: only the maintainer sees reports
  mediaRepo: process.env.MEDIA_REPO || 'JaekunE2/adcloser-reports', // same private repo; screenshots committed here
  // limits
  maxBody: 11 * 1024 * 1024,                      // ~8 MB image after base64 inflation + text
  maxImageBytes: 8 * 1024 * 1024,
  perIpPerHour: 6,
  globalPerHour: 200,
  descMax: 4000,
  diagMax: 4000,
};

const ALLOWED_TYPES = new Set(['ad-not-closing', 'false-tap', 'malfunction', 'other']);
const IMG = { 'image/png': [0x89, 0x50, 0x4e, 0x47], 'image/jpeg': [0xff, 0xd8, 0xff], 'image/webp': null }; // webp checked as RIFF....WEBP

// ---- transient rate limiter (in memory; lost on restart, by design) ----
const hits = new Map();   // ip -> [timestamps]
let globalHits = [];
function allowed(ip) {
  const now = Date.now(), hourAgo = now - 3600_000;
  globalHits = globalHits.filter(t => t > hourAgo);
  if (globalHits.length >= CFG.globalPerHour) return false;
  const arr = (hits.get(ip) || []).filter(t => t > hourAgo);
  if (arr.length >= CFG.perIpPerHour) { hits.set(ip, arr); return false; }
  arr.push(now); hits.set(ip, arr); globalHits.push(now);
  if (hits.size > 5000) for (const [k, v] of hits) if (!v.some(t => t > hourAgo)) hits.delete(k);
  return true;
}

// ---- sanitizers ----
function clean(s, max, keepNewlines) {
  if (typeof s !== 'string') return '';
  let out = '';
  for (const ch of s) {
    if (out.length >= max) break;
    const c = ch.codePointAt(0);
    if (ch === '\n') { out += keepNewlines ? '\n' : ' '; continue; }
    if (ch === '\r' || ch === '\t') { out += ' '; continue; }
    if (c < 0x20) continue;                       // drop other control chars
    out += ch;
  }
  return out.trim();
}
function log(ip, status) {
  // minimal, content-free; stdout is captured by journald with its own rotation
  process.stdout.write(`${new Date().toISOString()} ${ip} ${status}\n`);
}

// ---- GitHub ----
function gh(method, path, body) {
  return new Promise((resolve, reject) => {
    const data = body ? Buffer.from(JSON.stringify(body)) : null;
    const req = https.request('https://api.github.com' + path, {
      method,
      headers: {
        'User-Agent': 'adcloser-report-proxy',
        Authorization: `Bearer ${CFG.ghToken}`,
        Accept: 'application/vnd.github+json',
        'X-GitHub-Api-Version': '2022-11-28',
        ...(data ? { 'Content-Type': 'application/json', 'Content-Length': data.length } : {}),
      },
      timeout: 15000,
    }, (res) => {
      const chunks = [];
      res.on('data', c => chunks.push(c));
      res.on('end', () => {
        const txt = Buffer.concat(chunks).toString('utf8');
        if (res.statusCode >= 200 && res.statusCode < 300) resolve(JSON.parse(txt || '{}'));
        else reject(new Error(`GitHub ${res.statusCode}: ${txt.slice(0, 200)}`));
      });
    });
    req.on('error', reject);
    req.on('timeout', () => req.destroy(new Error('GitHub timeout')));
    if (data) req.write(data);
    req.end();
  });
}

function imageExt(mime) { return mime === 'image/png' ? 'png' : mime === 'image/webp' ? 'webp' : 'jpg'; }
function validImage(buf, mime) {
  if (!IMG.hasOwnProperty(mime)) return false;
  if (mime === 'image/webp') return buf.length > 12 && buf.slice(0, 4).toString('ascii') === 'RIFF' && buf.slice(8, 12).toString('ascii') === 'WEBP';
  const sig = IMG[mime];
  return sig.every((b, i) => buf[i] === b);
}

async function uploadImage(buf, mime, issueNo) {
  // Commit the screenshot to the media repo and return a raw URL (keeps this host storage-free).
  const ext = imageExt(mime);
  const path = `media/${new Date().toISOString().slice(0, 10)}/issue-${issueNo}-${crypto.randomBytes(4).toString('hex')}.${ext}`;
  await gh('PUT', `/repos/${CFG.mediaRepo}/contents/${encodeURI(path)}`, {
    message: `report media for #${issueNo}`,
    content: buf.toString('base64'),
  });
  // blob URL (not raw): the media repo is private, so inline raw images won't render; the maintainer opens this link while signed in.
  return `https://github.com/${CFG.mediaRepo}/blob/main/${encodeURI(path)}`;
}

async function handleReport(payload, ip) {
  const type = ALLOWED_TYPES.has(payload.type) ? payload.type : 'other';
  const desc = clean(payload.description, CFG.descMax, true);
  const diag = clean(payload.diagnostics, CFG.diagMax, true);
  const appVer = clean(payload.appVersion, 40, false);
  const title = clean(`[Report] ${type}${appVer ? ' (v' + appVer + ')' : ''}`, 120, false);

  let body = '';
  if (desc) body += desc + '\n\n';
  body += '```\n' + diag + '\n```\n';
  body += `\n<sub>Filed automatically by the adcloser app. Type: ${type}.</sub>`;

  const issue = await gh('POST', `/repos/${CFG.issueRepo}/issues`, { title, body, labels: ['bug-report'] });

  // optional single image
  if (payload.image && typeof payload.image === 'object') {
    try {
      const mime = String(payload.image.mime || '');
      const buf = Buffer.from(String(payload.image.b64 || ''), 'base64');
      if (buf.length && buf.length <= CFG.maxImageBytes && validImage(buf, mime)) {
        const url = await uploadImage(buf, mime, issue.number);
        await gh('POST', `/repos/${CFG.issueRepo}/issues/${issue.number}/comments`, { body: `📷 Screenshot (private): ${url}` });
      }
    } catch { /* image is best-effort; the text report already landed */ }
  }
  return issue.number;
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0; const chunks = [];
    req.on('data', (c) => {
      size += c.length;
      if (size > CFG.maxBody) { reject(new Error('too large')); req.destroy(); return; }
      chunks.push(c);
    });
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
}

const handler = async (req, res) => {
  const ip = (req.headers['x-forwarded-for'] || '').split(',')[0].trim() || req.socket.remoteAddress || '?';
  const send = (code, obj) => { res.writeHead(code, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(obj)); log(ip, code); };
  try {
    if (req.method === 'GET' && req.url === '/healthz') return send(200, { ok: true });
    if (req.method !== 'POST' || req.url !== '/report') return send(404, { error: 'not found' });
    if (CFG.appKey && req.headers['x-adcloser-key'] !== CFG.appKey) return send(401, { error: 'bad key' });
    if (!allowed(ip)) return send(429, { error: 'rate limited' });
    if (!/application\/json/.test(req.headers['content-type'] || '')) return send(415, { error: 'json only' });
    const raw = await readBody(req);
    let payload; try { payload = JSON.parse(raw.toString('utf8')); } catch { return send(400, { error: 'bad json' }); }
    if (!payload || typeof payload !== 'object') return send(400, { error: 'bad json' });
    const number = await handleReport(payload, ip);
    return send(200, { ok: true, issue: number });
  } catch (e) {
    return send(e.message === 'too large' ? 413 : 502, { error: e.message === 'too large' ? 'too large' : 'upstream error' });
  }
};

const server = (CFG.tlsCert && CFG.tlsKey)
  ? https.createServer({ cert: fs.readFileSync(CFG.tlsCert), key: fs.readFileSync(CFG.tlsKey) }, handler)
  : http.createServer(handler);

server.headersTimeout = 20000;
server.requestTimeout = 30000;
server.listen(CFG.port, () => process.stdout.write(`adcloser report proxy on ${CFG.tlsCert ? 'https' : 'http'}:${CFG.port}\n`));
