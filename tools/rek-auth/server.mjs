// REK OAuth broker. Node 20+, stdlib only. Run behind a trusted HTTPS reverse
// proxy; provider secrets and refresh tokens never leave this server, and
// Android only ever holds an opaque, revocable broker session handle.
//
// Connected sessions (including provider refresh tokens) are persisted ONLY
// when REK_AUTH_STORE_PATH + REK_AUTH_STORE_KEY are configured: the file is
// AES-256-GCM encrypted with a key that lives in the host secret manager, is
// written atomically with mode 0600, and stores only the SHA-256 hash of each
// session handle. Without a store, sessions are process-memory only and die
// on restart (health endpoint reports persistent:false). NODE_ENV=production
// refuses to start without the encrypted store.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { randomBytes, createHash, createCipheriv, createDecipheriv, timingSafeEqual } from 'node:crypto';
import { pathToFileURL } from 'node:url';

const DAY = 86400000;
const PENDING_TTL = 10 * 60000;          // browser authorization window
const IDLE_TTL = 30 * DAY;               // connected session, sliding
const ABSOLUTE_TTL = 90 * DAY;           // connected session, hard cap
const PREPARED_TTL = DAY;                // prepared destination idempotency
const ACCESS_SKEW = 60000;               // refresh this early before expiry
const MAX_SESSIONS = 1024;
const MAX_PENDING = 256;

const origin = new URL(process.env.REK_AUTH_BASE_URL || 'https://invalid.example');
if (origin.protocol !== 'https:' || origin.pathname !== '/' || origin.search || origin.hash ||
    origin.username || origin.password || origin.hostname === 'invalid.example') {
  throw Error('Configure HTTPS REK_AUTH_BASE_URL (origin only, no path)');
}

const cfg = {
  youtube: {
    id: process.env.GOOGLE_CLIENT_ID, secret: process.env.GOOGLE_CLIENT_SECRET,
    auth: 'https://accounts.google.com/o/oauth2/v2/auth',
    token: 'https://oauth2.googleapis.com/token',
    revoke: 'https://oauth2.googleapis.com/revoke',
    scopes: ['https://www.googleapis.com/auth/youtube.force-ssl'],
    // access_type=offline + prompt=consent: Google only returns a refresh
    // token for offline access, and only reliably on a consent prompt.
    authParams: { access_type: 'offline', prompt: 'consent', include_granted_scopes: 'false' },
  },
  twitch: {
    id: process.env.TWITCH_CLIENT_ID, secret: process.env.TWITCH_CLIENT_SECRET,
    auth: 'https://id.twitch.tv/oauth2/authorize',
    token: 'https://id.twitch.tv/oauth2/token',
    revoke: 'https://id.twitch.tv/oauth2/revoke',
    scopes: ['channel:read:stream_key', 'channel:manage:broadcast'],
    // force_verify lets the user pick the right Twitch account every time.
    authParams: { force_verify: 'true' },
  },
  kick: {
    id: process.env.KICK_CLIENT_ID, secret: process.env.KICK_CLIENT_SECRET,
    auth: 'https://id.kick.com/oauth/authorize',
    token: 'https://id.kick.com/oauth/token',
    revoke: 'https://id.kick.com/oauth/revoke',
    scopes: ['user:read', 'channel:read', 'channel:write', 'streamkey:read'],
    authParams: {},
  },
};
for (const c of Object.values(cfg)) c.scope = c.scopes.join(' ');

// ---------------------------------------------------------------- errors
// Stable machine codes for Android; provider bodies are never echoed back
// (they can contain stream keys or token material in edge cases).
class BrokerError extends Error {
  constructor(code, status = 502, retryAfter = null) {
    super(code); this.code = code; this.status = status; this.retryAfter = retryAfter;
  }
}
const err = (code, status, retryAfter) => new BrokerError(code, status, retryAfter);

function providerCode(provider, status, body) {
  const reasons = [];
  if (body && typeof body === 'object') {
    if (typeof body.error === 'string') reasons.push(body.error);
    if (body.error && typeof body.error === 'object') {
      if (body.error.status) reasons.push(String(body.error.status));
      for (const e of body.error.errors || []) if (e?.reason) reasons.push(String(e.reason));
    }
    if (body.message) reasons.push(String(body.message));
  }
  const text = reasons.join(' ').toLowerCase();
  if (text.includes('invalid_grant') || text.includes('invalid refresh') ||
      text.includes('token has been expired or revoked') || text.includes('refresh token')) {
    return err('reauth_required', 401);
  }
  if (text.includes('quota') || text.includes('rate_limit') || text.includes('ratelimitexceeded')) {
    return err('quota_exceeded', 429);
  }
  if (status === 429) return err('rate_limited', 429);
  if (text.includes('livestreamingnotenabled') || text.includes('live streaming is not enabled') ||
      text.includes('user is not enabled to stream')) return err('live_not_enabled', 403);
  if (text.includes('insufficient') || text.includes('scope') || text.includes('permission')) {
    return err('scope_missing', 403);
  }
  if (status === 401) return err('reauth_required', 401);
  if (status === 403) return err('provider_forbidden', 403);
  if (status === 400 || status === 404 || status === 409 || status === 422) {
    return err('provider_rejected', 422);
  }
  return err('provider_unavailable', 502);
}

// ---------------------------------------------------------------- store
const storePath = process.env.REK_AUTH_STORE_PATH || '';
const storeKeyRaw = process.env.REK_AUTH_STORE_KEY || '';
if (Boolean(storePath) !== Boolean(storeKeyRaw)) {
  throw Error('Set both REK_AUTH_STORE_PATH and REK_AUTH_STORE_KEY, or neither');
}
if (process.env.NODE_ENV === 'production' && !storePath) {
  throw Error('Production requires the encrypted session store (REK_AUTH_STORE_PATH/KEY)');
}
let storeKey = null;
if (storeKeyRaw) {
  storeKey = Buffer.from(storeKeyRaw, 'base64');
  if (storeKey.length !== 32) throw Error('REK_AUTH_STORE_KEY must be base64 for exactly 32 bytes');
}

const sessions = new Map(); // handleHash -> session
const starts = new Map();   // pending start id -> session (memory only)
const states = new Map();   // pending OAuth state -> session (memory only)
const random = () => randomBytes(32).toString('base64url');
const handleHash = (handle) => createHash('sha256').update(handle).digest('hex');
const callback = (p) => origin.origin + '/oauth/callback/' + p;
const now = () => Date.now();

function sessionDeadline(s) {
  return s.status === 'connected'
    ? Math.min(s.createdAt + ABSOLUTE_TTL, s.lastSeenAt + IDLE_TTL)
    : s.pendingDeadline;
}
const expired = (s) => now() > sessionDeadline(s);
const active = (s) => sessions.get(s.hash) === s && !expired(s);

function persist() {
  if (!storePath) return;
  const connected = [...sessions.values()]
    .filter((s) => s.status === 'connected' && !expired(s))
    .map((s) => ({
      hash: s.hash, provider: s.provider, channel: s.channel, account: s.account,
      access: s.access, refresh: s.refresh, accessExpiresAt: s.accessExpiresAt,
      createdAt: s.createdAt, lastSeenAt: s.lastSeenAt, lastValidatedAt: s.lastValidatedAt || 0,
      prepared: s.prepared && s.prepared.expiresAt > now() ? s.prepared : null,
    }));
  const iv = randomBytes(12);
  const cipher = createCipheriv('aes-256-gcm', storeKey, iv);
  const data = Buffer.concat([cipher.update(JSON.stringify({ v: 1, sessions: connected }), 'utf8'), cipher.final()]);
  const blob = JSON.stringify({
    v: 1, iv: iv.toString('base64url'),
    tag: cipher.getAuthTag().toString('base64url'), data: data.toString('base64url'),
  });
  fs.mkdirSync(path.dirname(storePath), { recursive: true, mode: 0o700 });
  const tmp = storePath + '.tmp-' + randomBytes(6).toString('hex');
  const fd = fs.openSync(tmp, 'w', 0o600);
  try { fs.writeSync(fd, blob); fs.fsyncSync(fd); } finally { fs.closeSync(fd); }
  fs.renameSync(tmp, storePath);
  try { fs.chmodSync(storePath, 0o600); } catch { /* best effort */ }
}

function loadStore() {
  if (!storePath || !fs.existsSync(storePath)) return;
  const blob = JSON.parse(fs.readFileSync(storePath, 'utf8'));
  if (blob.v !== 1) throw Error('Unsupported REK auth store version');
  const decipher = createDecipheriv('aes-256-gcm', storeKey, Buffer.from(blob.iv, 'base64url'));
  decipher.setAuthTag(Buffer.from(blob.tag, 'base64url'));
  const plain = Buffer.concat([
    decipher.update(Buffer.from(blob.data, 'base64url')), decipher.final(),
  ]).toString('utf8');
  const parsed = JSON.parse(plain);
  for (const raw of parsed.sessions || []) {
    if (!cfg[raw.provider] || typeof raw.hash !== 'string' || !raw.refresh) continue;
    const s = {
      ...raw, status: 'connected', pendingDeadline: 0,
      start: null, state: null, cookie: null, verifier: null,
      preparing: false, refreshing: null, prepared: raw.prepared || null,
    };
    if (!expired(s)) sessions.set(s.hash, s);
  }
}
loadStore();

function drop(s) {
  sessions.delete(s.hash);
  if (s.start) starts.delete(s.start);
  if (s.state) states.delete(s.state);
  s.access = null; s.refresh = null; s.prepared = null; s.status = 'closed';
}
function sweep() {
  let changed = false;
  for (const s of [...sessions.values()]) {
    if (expired(s)) { drop(s); changed = true; }
    else if (s.prepared && s.prepared.expiresAt <= now()) { s.prepared = null; changed = true; }
  }
  if (changed) persist();
}
const timer = setInterval(sweep, 60000);
timer.unref();

// ---------------------------------------------------------------- http io
function json(res, status, data, extra = {}) {
  res.writeHead(status, {
    'Content-Type': 'application/json', 'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff', 'Referrer-Policy': 'no-referrer', ...extra,
  });
  res.end(JSON.stringify(data));
}
function page(res, ok) {
  res.writeHead(ok ? 200 : 400, {
    'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store',
    'Content-Security-Policy': "default-src 'none'; frame-ancestors 'none'",
    'Referrer-Policy': 'no-referrer', 'X-Content-Type-Options': 'nosniff',
  });
  res.end('<!doctype html><meta charset=utf-8><title>REK</title><h1>REK</h1><p>' +
    (ok ? 'Authorization completed. Return to REK.' : 'Authorization failed. Return to REK and try again.') + '</p>');
}
async function body(req) {
  const type = String(req.headers['content-type'] || '');
  if (type && !type.toLowerCase().startsWith('application/json')) throw err('invalid_request', 400);
  let n = 0; const parts = [];
  for await (const chunk of req) {
    n += chunk.length;
    if (n > 16384) throw err('invalid_request', 413);
    parts.push(chunk);
  }
  try { return JSON.parse(Buffer.concat(parts).toString() || '{}'); }
  catch { throw err('invalid_request', 400); }
}

// Simple per-IP limiter for connect/callback. Behind a reverse proxy this
// sees the proxy address, so the proxy must also rate-limit (see README).
const hits = new Map();
function rateLimit(req, bucket, limit, windowMs) {
  const key = bucket + ':' + (req.socket.remoteAddress || 'unknown');
  const t = now();
  const list = (hits.get(key) || []).filter((x) => t - x < windowMs);
  list.push(t);
  hits.set(key, list);
  if (hits.size > 4096) hits.clear();
  if (list.length > limit) throw err('rate_limited', 429, Math.ceil(windowMs / 1000));
}

// ---------------------------------------------------------------- provider calls
async function remote(provider, url, opts = {}) {
  let r;
  try {
    r = await fetch(url, { ...opts, redirect: 'error', signal: AbortSignal.timeout(15000) });
  } catch { throw err('provider_unavailable', 502); }
  const retryAfter = Number(r.headers.get('retry-after')) || null;
  if (r.status === 204) return {};
  const reader = r.body?.getReader();
  let n = 0; const parts = [];
  if (reader) {
    try {
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        n += value.length;
        if (n > 524288) throw err('provider_unavailable', 502);
        parts.push(Buffer.from(value));
      }
    } finally { await reader.cancel().catch(() => {}); }
  }
  const text = Buffer.concat(parts).toString();
  let data = {};
  if (text) { try { data = JSON.parse(text); } catch { data = {}; } }
  if (!r.ok) {
    const e = providerCode(provider, r.status, data);
    if (retryAfter && (e.code === 'rate_limited' || e.code === 'quota_exceeded')) e.retryAfter = retryAfter;
    throw e;
  }
  return data;
}

function applyTokens(s, r, { requireRefresh }) {
  if (typeof r.access_token !== 'string' || !r.access_token) throw err('provider_unavailable', 502);
  if (r.token_type && String(r.token_type).toLowerCase() !== 'bearer') throw err('provider_unavailable', 502);
  const granted = Array.isArray(r.scope) ? r.scope
    : Array.isArray(r.scopes) ? r.scopes
    : typeof r.scope === 'string' ? r.scope.split(' ')
    : typeof r.scopes === 'string' ? r.scopes.split(' ') : null;
  if (granted && !cfg[s.provider].scopes.every((scope) => granted.includes(scope))) {
    throw err('scope_missing', 403);
  }
  if (typeof r.refresh_token === 'string' && r.refresh_token) s.refresh = r.refresh_token;
  if (requireRefresh && !s.refresh) throw err('reauth_required', 401);
  s.access = r.access_token;
  const ttl = Number(r.expires_in);
  s.accessExpiresAt = now() + (Number.isFinite(ttl) && ttl > 0 ? ttl : 3600) * 1000;
}

async function refreshAccess(s, force = false) {
  if (!force && s.access && s.accessExpiresAt - now() > ACCESS_SKEW) return;
  if (!s.refresh) throw err('reauth_required', 401);
  if (s.refreshing) return s.refreshing;
  s.refreshing = (async () => {
    const c = cfg[s.provider];
    try {
      const r = await remote(s.provider, c.token, {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: new URLSearchParams({
          client_id: c.id, client_secret: c.secret,
          grant_type: 'refresh_token', refresh_token: s.refresh,
        }),
      });
      applyTokens(s, r, { requireRefresh: true }); // rotates refresh when returned
      persist();
    } catch (e) {
      if (e instanceof BrokerError && e.code === 'reauth_required') { drop(s); persist(); }
      throw e;
    } finally { s.refreshing = null; }
  })();
  return s.refreshing;
}

// Twitch requires hourly validation of maintained OAuth sessions.
async function validateTwitch(s) {
  if (s.provider !== 'twitch' || now() - (s.lastValidatedAt || 0) < 3600000) return;
  try {
    const v = await remote('twitch', 'https://id.twitch.tv/oauth2/validate', {
      headers: { Authorization: 'OAuth ' + s.access },
    });
    if (v.client_id !== cfg.twitch.id || String(v.user_id) !== s.channel ||
        !cfg.twitch.scopes.every((scope) => (v.scopes || []).includes(scope))) {
      throw err('reauth_required', 401);
    }
    s.lastValidatedAt = now();
    persist();
  } catch (e) {
    if (e instanceof BrokerError && e.code === 'reauth_required') {
      await refreshAccess(s, true); // one recovery attempt, then re-validate once
      s.lastValidatedAt = 0;
      const v = await remote('twitch', 'https://id.twitch.tv/oauth2/validate', {
        headers: { Authorization: 'OAuth ' + s.access },
      });
      if (v.client_id !== cfg.twitch.id || String(v.user_id) !== s.channel) throw err('reauth_required', 401);
      s.lastValidatedAt = now();
      persist();
    } else throw e;
  }
}

async function api(s, url, method = 'GET', data = null, extra = {}) {
  const attempt = async () => {
    await refreshAccess(s);
    const headers = { Authorization: 'Bearer ' + s.access, ...extra };
    if (data !== null) headers['Content-Type'] = 'application/json';
    return remote(s.provider, url, {
      method, headers, ...(data === null ? {} : { body: JSON.stringify(data) }),
    });
  };
  try { return await attempt(); }
  catch (e) {
    // Explicit 401 means the provider rejected before processing, so one
    // forced refresh + retry is safe even for non-idempotent calls.
    if (e instanceof BrokerError && e.code === 'reauth_required' && s.refresh && active(s)) {
      await refreshAccess(s, true);
      return attempt();
    }
    throw e;
  }
}
const twitch = (s, p, m, d) => api(s, 'https://api.twitch.tv/helix/' + p, m, d, { 'Client-Id': cfg.twitch.id });
const google = (s, p, m, d) => api(s, 'https://youtube.googleapis.com/youtube/v3/' + p, m, d);
const kick = (s, p, m, d) => api(s, 'https://api.kick.com/public/v1/' + p, m, d);
const kickV2 = (s, p) => api(s, 'https://api.kick.com/public/v2/' + p);

async function identify(s) {
  if (s.provider === 'youtube') {
    const r = await google(s, 'channels?part=snippet&mine=true');
    const ch = r.items?.[0];
    if (!ch?.id) throw err('no_channel', 422);
    s.channel = ch.id;
    return ch.snippet?.title || 'YouTube';
  }
  if (s.provider === 'twitch') {
    const v = await remote('twitch', 'https://id.twitch.tv/oauth2/validate', {
      headers: { Authorization: 'OAuth ' + s.access },
    });
    if (v.client_id !== cfg.twitch.id || !v.user_id ||
        !cfg.twitch.scopes.every((scope) => (v.scopes || []).includes(scope))) {
      throw err('scope_missing', 403);
    }
    s.channel = String(v.user_id);
    s.lastValidatedAt = now();
    return v.login || 'Twitch';
  }
  if (s.provider === 'kick') {
    const users = await kick(s, 'users');
    const user = users.data?.[0];
    const id = user?.user_id ?? user?.id;
    if (id === undefined || id === null) throw err('no_channel', 422);
    s.channel = String(id);
    const channels = await kick(s, 'channels?broadcaster_user_id=' + encodeURIComponent(s.channel));
    const ch = channels.data?.find((c) => String(c.broadcaster_user_id) === s.channel) || channels.data?.[0];
    return ch?.slug || user.username || user.name || 'Kick';
  }
  throw err('invalid_request', 400);
}

async function revokeProvider(s) {
  const c = cfg[s.provider];
  const token = s.refresh || s.access;
  if (!token || !c.id) return false;
  try {
    if (s.provider === 'youtube') {
      await remote(s.provider, c.revoke, {
        method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: new URLSearchParams({ token }),
      });
    } else if (s.provider === 'twitch') {
      await remote(s.provider, c.revoke, {
        method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: new URLSearchParams({ client_id: c.id, token }),
      });
    } else {
      // Kick documents token + token_hint_type as query parameters. The
      // reverse proxy MUST NOT log query strings on this service.
      const hint = s.refresh ? 'refresh_token' : 'access_token';
      await remote(s.provider, c.revoke + '?' + new URLSearchParams({ token, token_hint_type: hint }), {
        method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body: '',
      });
    }
    return true;
  } catch { return false; }
}

// ---------------------------------------------------------------- prepare
function validTarget(endpoint, key) {
  if (typeof endpoint !== 'string' || typeof key !== 'string' ||
      !/^rtmps:\/\/[A-Za-z0-9.-]+(?::\d+)?\/[A-Za-z0-9._~/-]+$/.test(endpoint) ||
      !/^[A-Za-z0-9._~+-]{1,512}$/.test(key)) {
    throw err('unsupported_ingest', 422);
  }
  return { endpoint: endpoint.replace(/\/$/, ''), key };
}

function cleanText(value, max, required) {
  if (value === undefined || value === null) value = '';
  if (typeof value !== 'string') throw err('invalid_request', 400);
  const text = value.trim();
  if ((required && !text) || text.length > max) throw err('invalid_request', 400);
  return text;
}

async function resolveCategory(s, name) {
  if (!name) return null;
  const wanted = name.toLowerCase();
  if (s.provider === 'twitch') {
    const r = await twitch(s, 'search/categories?first=20&query=' + encodeURIComponent(name));
    const hit = (r.data || []).find((c) => String(c.name || '').toLowerCase() === wanted);
    if (!hit?.id) throw err('category_not_found', 422);
    return { id: String(hit.id), name: hit.name };
  }
  if (s.provider === 'kick') {
    const r = await kickV2(s, 'categories?limit=20&name=' + encodeURIComponent(name));
    const list = Array.isArray(r.data) ? r.data : [];
    const hit = list.find((c) => String(c.name || c.title || '').toLowerCase() === wanted);
    const id = hit?.id ?? hit?.category_id;
    if (id === undefined || id === null) throw err('category_not_found', 422);
    return { id: Number(id), name: hit.name || hit.title };
  }
  return null;
}

async function prepare(s, b) {
  const titleMax = s.provider === 'twitch' ? 140 : 100;
  const title = cleanText(b.title, titleMax, true);
  const categoryName = cleanText(b.category, 100, false);
  await refreshAccess(s);
  await validateTwitch(s);

  if (s.provider === 'twitch') {
    const category = await resolveCategory(s, categoryName);
    const patch = { title };
    if (category) patch.game_id = category.id;
    await twitch(s, 'channels?broadcaster_id=' + encodeURIComponent(s.channel), 'PATCH', patch);
    const r = await twitch(s, 'streams/key?broadcaster_id=' + encodeURIComponent(s.channel));
    const key = r.data?.[0]?.stream_key;
    if (!key) throw err('scope_missing', 403);
    return { ...validTarget('rtmps://ingest.global-contribute.live-video.net/app', key),
             category: category?.name || null };
  }

  if (s.provider === 'kick') {
    const category = await resolveCategory(s, categoryName);
    const patch = { stream_title: title };
    if (category) patch.category_id = category.id;
    await kick(s, 'channels', 'PATCH', patch);
    const r = await kick(s, 'channels?broadcaster_user_id=' + encodeURIComponent(s.channel));
    const ch = r.data?.find((c) => String(c.broadcaster_user_id) === s.channel) || r.data?.[0];
    const key = ch?.stream?.key;
    if (!key) throw err('scope_missing', 403);
    // Prefer the URL Kick returns for this channel; the documented global
    // RTMPS ingest is only a fallback when the API omits it.
    const url = ch?.stream?.url || 'rtmps://fa723fc1b171.global-contribute.live-video.net:443/app';
    return { ...validTarget(url, key), category: category?.name || null };
  }

  if (s.provider !== 'youtube') throw err('invalid_request', 400);
  const description = cleanText(b.description, 5000, false);
  if (!['public', 'private', 'unlisted'].includes(b.privacy) ||
      typeof b.madeForKids !== 'boolean' || ![480, 720, 1080].includes(b.resolution)) {
    throw err('invalid_request', 400);
  }
  let stream = null, broadcast = null;
  try {
    stream = await google(s, 'liveStreams?part=snippet,cdn,contentDetails', 'POST', {
      snippet: { title },
      cdn: { frameRate: '30fps', ingestionType: 'rtmp', resolution: b.resolution + 'p' },
      contentDetails: { isReusable: false },
    });
    const target = validTarget(stream.cdn?.ingestionInfo?.rtmpsIngestionAddress,
                               stream.cdn?.ingestionInfo?.streamName);
    broadcast = await google(s, 'liveBroadcasts?part=snippet,status,contentDetails', 'POST', {
      snippet: { title, description, scheduledStartTime: new Date().toISOString() },
      status: { privacyStatus: b.privacy, selfDeclaredMadeForKids: b.madeForKids },
      contentDetails: { enableAutoStart: true, enableAutoStop: true },
    });
    await google(s, 'liveBroadcasts/bind?part=id,contentDetails&id=' +
      encodeURIComponent(broadcast.id) + '&streamId=' + encodeURIComponent(stream.id), 'POST');
    return { ...target, category: null, broadcastId: broadcast.id };
  } catch (e) {
    // Best-effort cleanup so a failed prepare does not leave a public event.
    if (broadcast?.id) await google(s, 'liveBroadcasts?id=' + encodeURIComponent(broadcast.id), 'DELETE').catch(() => {});
    if (stream?.id) await google(s, 'liveStreams?id=' + encodeURIComponent(stream.id), 'DELETE').catch(() => {});
    throw e;
  }
}

// ---------------------------------------------------------------- server
export const server = http.createServer(async (req, res) => {
  sweep();
  let s = null;
  try {
    const u = new URL(req.url, origin);
    const p = u.pathname;

    if (req.method === 'GET' && p === '/healthz') {
      return json(res, 200, {
        ok: true, persistent: Boolean(storePath),
        providers: Object.fromEntries(Object.entries(cfg).map(([k, c]) => [k, Boolean(c.id && c.secret)])),
      });
    }

    if (req.method === 'POST' && p.startsWith('/v1/connect/')) {
      rateLimit(req, 'connect', 20, 600000);
      const provider = p.slice('/v1/connect/'.length);
      const c = Object.hasOwn(cfg, provider) ? cfg[provider] : null;
      if (!c?.id || !c?.secret) throw err('provider_not_configured', 503);
      const pending = [...sessions.values()].filter((x) => x.status === 'pending').length;
      if (sessions.size >= MAX_SESSIONS || pending >= MAX_PENDING) throw err('rate_limited', 429, 60);
      await body(req);
      const handle = random();
      s = {
        hash: handleHash(handle), provider, status: 'pending',
        start: random(), state: random(), cookie: random(), verifier: random(),
        pendingDeadline: now() + PENDING_TTL, createdAt: now(), lastSeenAt: now(),
        lastValidatedAt: 0, access: null, refresh: null, accessExpiresAt: 0,
        channel: null, account: '', prepared: null, preparing: false, refreshing: null,
      };
      sessions.set(s.hash, s); starts.set(s.start, s); states.set(s.state, s);
      return json(res, 200, {
        session: handle, browser: origin.origin + '/authorize/' + s.start,
        pendingExpiresIn: PENDING_TTL / 1000,
      });
    }

    if (req.method === 'GET' && p.startsWith('/authorize/')) {
      s = starts.get(p.slice('/authorize/'.length));
      if (!s || expired(s) || s.status !== 'pending') return page(res, false);
      const c = cfg[s.provider];
      const a = new URL(c.auth);
      a.search = new URLSearchParams({
        response_type: 'code', client_id: c.id, redirect_uri: callback(s.provider),
        scope: c.scope, state: s.state,
        code_challenge_method: 'S256',
        code_challenge: createHash('sha256').update(s.verifier).digest('base64url'),
        ...c.authParams,
      });
      res.writeHead(302, {
        Location: a.toString(), 'Cache-Control': 'no-store', 'Referrer-Policy': 'no-referrer',
        'Set-Cookie': 'rek_' + s.state + '=' + s.cookie +
          '; Path=/oauth/callback/' + s.provider + '; Secure; HttpOnly; SameSite=Lax; Max-Age=600',
      });
      return res.end();
    }

    if (req.method === 'GET' && p.startsWith('/oauth/callback/')) {
      rateLimit(req, 'callback', 40, 600000);
      const provider = p.slice('/oauth/callback/'.length);
      s = states.get(u.searchParams.get('state') || '');
      if (!s || s.provider !== provider || s.status !== 'pending' || expired(s)) return page(res, false);
      const cookie = (req.headers.cookie || '').split(';').map((v) => v.trim())
        .find((v) => v.startsWith('rek_' + s.state + '='));
      const expected = 'rek_' + s.state + '=' + s.cookie;
      if (!cookie || cookie.length !== expected.length ||
          !timingSafeEqual(Buffer.from(cookie), Buffer.from(expected))) return page(res, false);
      states.delete(s.state); starts.delete(s.start);
      if (u.searchParams.get('error')) { s.status = 'error'; return page(res, false); }
      const code = u.searchParams.get('code');
      if (!code || code.length > 4096) { s.status = 'error'; return page(res, false); }
      s.status = 'exchanging';
      const c = cfg[provider];
      const r = await remote(provider, c.token, {
        method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: new URLSearchParams({
          client_id: c.id, client_secret: c.secret, code,
          grant_type: 'authorization_code', redirect_uri: callback(provider),
          code_verifier: s.verifier,
        }),
      });
      if (!active(s)) return page(res, false);
      applyTokens(s, r, { requireRefresh: true });
      s.account = (await identify(s)).slice(0, 80);
      if (!active(s)) { drop(s); persist(); return page(res, false); }
      s.status = 'connected';
      s.createdAt = now(); s.lastSeenAt = now();
      s.verifier = null; s.cookie = null;
      persist();
      return page(res, true);
    }

    const auth = req.headers.authorization || '';
    if (!/^Bearer [A-Za-z0-9_-]{43}$/.test(auth)) throw err('session_expired', 401);
    s = sessions.get(handleHash(auth.slice(7)));
    if (!s || expired(s)) {
      if (s) { drop(s); persist(); }
      throw err('session_expired', 401);
    }

    if (p === '/v1/session' && req.method === 'GET') {
      if (s.status === 'connected') {
        await refreshAccess(s);       // renews provider access transparently
        await validateTwitch(s);
        if (now() - s.lastSeenAt > 60000) { s.lastSeenAt = now(); persist(); }
      }
      return json(res, 200, {
        status: s.status === 'exchanging' ? 'pending' : s.status,
        provider: s.provider,
        account: s.status === 'connected' ? s.account : '',
        expiresIn: Math.max(0, Math.floor((sessionDeadline(s) - now()) / 1000)),
        persistent: Boolean(storePath),
      });
    }

    if (p === '/v1/session' && req.method === 'DELETE') {
      // Disconnect = revoke at the provider, then delete locally either way.
      const revoked = s.status === 'connected' ? await revokeProvider(s) : true;
      drop(s); persist();
      return json(res, 200, { ok: true, revoked });
    }

    if (p === '/v1/prepare' && req.method === 'POST') {
      if (s.status !== 'connected' || s.preparing) throw err('not_ready', 409);
      const data = await body(req);
      if (!active(s) || s.status !== 'connected' || s.preparing) throw err('not_ready', 409);
      const fingerprint = createHash('sha256').update(JSON.stringify([
        data.title, data.description, data.privacy, data.madeForKids, data.resolution, data.category,
      ])).digest('hex');
      if (s.prepared?.fingerprint === fingerprint && s.prepared.expiresAt > now()) {
        return json(res, 200, s.prepared.target);
      }
      s.preparing = true;
      try {
        const target = await prepare(s, data);
        if (!active(s)) throw err('session_expired', 401);
        s.prepared = { fingerprint, target, expiresAt: now() + PREPARED_TTL };
        s.lastSeenAt = now();
        persist();
        return json(res, 200, target);
      } finally { s.preparing = false; }
    }

    throw err('not_found', 404);
  } catch (e) {
    if (s?.status === 'exchanging') {
      s.status = 'error'; s.access = null; s.refresh = null;
      return page(res, false);
    }
    if (e instanceof BrokerError) {
      const extra = e.retryAfter ? { 'Retry-After': String(e.retryAfter) } : {};
      return json(res, e.status, { error: e.code, ...(e.retryAfter ? { retryAfter: e.retryAfter } : {}) }, extra);
    }
    return json(res, 502, { error: 'provider_unavailable' });
  }
});
server.requestTimeout = 30000;
server.headersTimeout = 10000;
server.maxConnections = 64;
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  server.listen(Number(process.env.PORT || 8788), '127.0.0.1');
}
