import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

// All provider traffic is simulated; no credentials or real live events.
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'rek-auth-test-'));
process.env.REK_AUTH_BASE_URL = 'https://rek.example';
process.env.REK_AUTH_STORE_PATH = path.join(tmp, 'sessions.enc');
process.env.REK_AUTH_STORE_KEY = Buffer.alloc(32, 7).toString('base64');
process.env.GOOGLE_CLIENT_ID = 'fake-google';
process.env.GOOGLE_CLIENT_SECRET = 'fake-google-secret';
process.env.TWITCH_CLIENT_ID = 'fake-twitch';
process.env.TWITCH_CLIENT_SECRET = 'fake-twitch-secret';
process.env.KICK_CLIENT_ID = 'fake-kick';
process.env.KICK_CLIENT_SECRET = 'fake-kick-secret';

const network = globalThis.fetch;
const calls = { googleRefresh: 0, googleRevoke: 0, streams: 0, broadcasts: 0, binds: 0,
  twitchPatch: null, kickPatch: null, kickRevoke: 0 };
let challenge = '';

const reply = (data, status = 200) => new Response(
  status === 204 ? null : JSON.stringify(data),
  { status, headers: { 'content-type': 'application/json' } });

globalThis.fetch = async (url, opts = {}) => {
  const u = new URL(url);
  const form = () => new URLSearchParams(opts.body);
  if (u.origin === 'https://oauth2.googleapis.com') {
    if (u.pathname === '/revoke') { calls.googleRevoke++; return reply({}); }
    const b = form();
    if (b.get('grant_type') === 'refresh_token') {
      calls.googleRefresh++;
      assert.equal(b.get('refresh_token'), 'mock-google-refresh');
      return reply({ access_token: 'mock-access-2', expires_in: 3600, token_type: 'Bearer',
        scope: 'https://www.googleapis.com/auth/youtube.force-ssl' });
    }
    assert.equal(b.get('code'), 'mock-code');
    assert.equal(b.get('redirect_uri'), 'https://rek.example/oauth/callback/youtube');
    assert.equal(createHash('sha256').update(b.get('code_verifier')).digest('base64url'), challenge);
    // expires_in small on purpose: prepare must refresh before calling the API.
    return reply({ access_token: 'mock-access', refresh_token: 'mock-google-refresh',
      expires_in: 30, token_type: 'Bearer',
      scope: 'https://www.googleapis.com/auth/youtube.force-ssl' });
  }
  if (u.origin === 'https://youtube.googleapis.com') {
    if (u.pathname === '/youtube/v3/channels') {
      // identify() may already trigger the refresh (30s token, 60s skew).
      assert.ok(['Bearer mock-access', 'Bearer mock-access-2']
        .includes(opts.headers.Authorization));
      return reply({ items: [{ id: 'channel-1', snippet: { title: 'Test channel' } }] });
    }
    assert.equal(opts.headers.Authorization, 'Bearer mock-access-2');
    if (u.pathname === '/youtube/v3/liveStreams') {
      calls.streams++;
      return reply({ id: 'stream-1', cdn: { ingestionInfo: {
        rtmpsIngestionAddress: 'rtmps://example.com/live', streamName: 'mock-key' } } });
    }
    if (u.pathname === '/youtube/v3/liveBroadcasts') {
      calls.broadcasts++;
      const data = JSON.parse(opts.body);
      assert.equal(data.status.privacyStatus, 'private');
      assert.equal(data.status.selfDeclaredMadeForKids, false);
      assert.equal(data.snippet.description, 'desc');
      return reply({ id: 'broadcast-1' });
    }
    if (u.pathname === '/youtube/v3/liveBroadcasts/bind') { calls.binds++; return reply({ id: 'broadcast-1' }); }
  }
  if (u.origin === 'https://id.twitch.tv') {
    if (u.pathname === '/oauth2/token') {
      return reply({ access_token: 'tw-access', refresh_token: 'tw-refresh', expires_in: 3600,
        token_type: 'bearer', scope: ['channel:read:stream_key', 'channel:manage:broadcast'] });
    }
    if (u.pathname === '/oauth2/validate') {
      return reply({ client_id: 'fake-twitch', user_id: '42', login: 'pedro',
        scopes: ['channel:read:stream_key', 'channel:manage:broadcast'] });
    }
    if (u.pathname === '/oauth2/revoke') return reply({});
  }
  if (u.origin === 'https://api.twitch.tv') {
    assert.equal(opts.headers['Client-Id'], 'fake-twitch');
    if (u.pathname === '/helix/search/categories') {
      return reply({ data: [{ id: '509658', name: 'Just Chatting' }] });
    }
    if (u.pathname === '/helix/channels' && opts.method === 'PATCH') {
      calls.twitchPatch = JSON.parse(opts.body);
      return reply(null, 204);
    }
    if (u.pathname === '/helix/streams/key') return reply({ data: [{ stream_key: 'live_mock_twitch' }] });
  }
  if (u.origin === 'https://id.kick.com') {
    if (u.pathname === '/oauth/token') {
      return reply({ access_token: 'kick-access', refresh_token: 'kick-refresh', expires_in: 3600,
        token_type: 'Bearer', scope: 'user:read channel:read channel:write streamkey:read' });
    }
    if (u.pathname === '/oauth/revoke') {
      calls.kickRevoke++;
      assert.equal(u.searchParams.get('token_hint_type'), 'refresh_token');
      return new Response('OK', { status: 200 });
    }
  }
  if (u.origin === 'https://api.kick.com') {
    if (u.pathname === '/public/v1/users') return reply({ data: [{ user_id: 99, username: 'pedro' }] });
    if (u.pathname === '/public/v2/categories') return reply({ data: [{ id: 15, name: 'Just Chatting' }] });
    if (u.pathname === '/public/v1/channels' && opts.method === 'PATCH') {
      calls.kickPatch = JSON.parse(opts.body);
      return reply({ data: [] });
    }
    if (u.pathname === '/public/v1/channels') {
      return reply({ data: [{ broadcaster_user_id: 99, slug: 'pedro',
        stream: { url: 'rtmps://kick.example:443/app', key: 'kick-mock-key' } }] });
    }
  }
  throw Error('Unexpected provider request: ' + u.origin + u.pathname);
};

let server, base;
before(async () => {
  ({ server } = await import('./server.mjs'));
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  base = 'http://127.0.0.1:' + server.address().port;
});
after(async () => {
  globalThis.fetch = network;
  server.closeAllConnections();
  await new Promise((resolve) => server.close(resolve));
  fs.rmSync(tmp, { recursive: true, force: true });
});

const call = (p, opts = {}) => network(base + p, { redirect: 'manual', ...opts });
const post = (p, data, session) => call(p, {
  method: 'POST',
  headers: { 'content-type': 'application/json', ...(session ? { authorization: 'Bearer ' + session } : {}) },
  body: JSON.stringify(data),
});

async function connect(provider) {
  const res = await post('/v1/connect/' + provider, {});
  assert.equal(res.status, 200);
  const { session, browser, pendingExpiresIn } = await res.json();
  assert.match(session, /^[A-Za-z0-9_-]{43}$/);
  assert.equal(pendingExpiresIn, 600);
  const start = await call(new URL(browser).pathname);
  assert.equal(start.status, 302);
  const url = new URL(start.headers.get('location'));
  const cookie = start.headers.get('set-cookie').split(';')[0];
  assert.match(start.headers.get('set-cookie'), /Secure; HttpOnly; SameSite=Lax/);
  const callback = '/oauth/callback/' + provider + '?' +
    new URLSearchParams({ state: url.searchParams.get('state'), code: 'mock-code' });
  return { session, url, cookie, callback };
}

test('youtube: offline consent, refresh, encrypted store, idempotent prepare, revoke', async () => {
  assert.equal((await post('/v1/connect/tiktok', {})).status, 503);
  assert.equal((await call('/v1/session')).status, 401);
  const health = await (await call('/healthz')).json();
  assert.deepEqual(health.providers, { youtube: true, twitch: true, kick: true });
  assert.equal(health.persistent, true);

  const { session, url, cookie, callback } = await connect('youtube');
  assert.equal(url.origin, 'https://accounts.google.com');
  assert.equal(url.searchParams.get('access_type'), 'offline');
  assert.equal(url.searchParams.get('prompt'), 'consent');
  assert.equal(url.searchParams.get('code_challenge_method'), 'S256');
  challenge = url.searchParams.get('code_challenge');
  const auth = { authorization: 'Bearer ' + session };
  assert.equal((await call(callback)).status, 400); // no browser cookie
  assert.equal((await call(callback, { headers: { cookie } })).status, 200);
  assert.equal((await call(callback, { headers: { cookie } })).status, 400); // one use

  const status = await (await call('/v1/session', { headers: auth })).json();
  assert.equal(status.status, 'connected');
  assert.equal(status.account, 'Test channel');
  assert.ok(status.expiresIn > 29 * 86400, 'long-lived session, not 10 minutes');

  const data = { title: 'Private test', description: 'desc', privacy: 'private',
    madeForKids: false, resolution: 720 };
  const prepared = await post('/v1/prepare', data, session);
  assert.equal(prepared.status, 200);
  assert.deepEqual(await prepared.json(),
    { endpoint: 'rtmps://example.com/live', key: 'mock-key', category: null, broadcastId: 'broadcast-1' });
  assert.deepEqual(await (await post('/v1/prepare', data, session)).json(),
    { endpoint: 'rtmps://example.com/live', key: 'mock-key', category: null, broadcastId: 'broadcast-1' });
  assert.deepEqual([calls.streams, calls.broadcasts, calls.binds], [1, 1, 1]);
  assert.ok(calls.googleRefresh >= 1, 'expired access token was refreshed server-side');

  const stored = fs.readFileSync(process.env.REK_AUTH_STORE_PATH, 'utf8');
  for (const secret of ['mock-google-refresh', 'mock-access', 'mock-key', session]) {
    assert.ok(!stored.includes(secret), 'store must not contain plaintext secrets');
  }

  const del = await (await call('/v1/session', { method: 'DELETE', headers: auth })).json();
  assert.deepEqual(del, { ok: true, revoked: true });
  assert.equal(calls.googleRevoke, 1);
  assert.equal((await call('/v1/session', { headers: auth })).status, 401);
});

test('twitch: force_verify, exact category, title, stream key', async () => {
  const { session, url, cookie, callback } = await connect('twitch');
  assert.equal(url.searchParams.get('force_verify'), 'true');
  assert.equal((await call(callback, { headers: { cookie } })).status, 200);
  const res = await post('/v1/prepare', { title: 'Live de teste', category: 'just chatting' }, session);
  assert.equal(res.status, 200);
  const target = await res.json();
  assert.equal(target.endpoint, 'rtmps://ingest.global-contribute.live-video.net/app');
  assert.equal(target.key, 'live_mock_twitch');
  assert.equal(target.category, 'Just Chatting');
  assert.deepEqual(calls.twitchPatch, { title: 'Live de teste', game_id: '509658' });
  const missing = await post('/v1/prepare', { title: 'x', category: 'Nope Category' }, session);
  assert.equal(missing.status, 422);
  assert.equal((await missing.json()).error, 'category_not_found');
});

test('kick: PKCE scopes, category, returned ingest, revoke hint', async () => {
  const { session, url, cookie, callback } = await connect('kick');
  assert.equal(url.searchParams.get('scope'), 'user:read channel:read channel:write streamkey:read');
  assert.equal(url.searchParams.get('code_challenge_method'), 'S256');
  assert.equal((await call(callback, { headers: { cookie } })).status, 200);
  const res = await post('/v1/prepare', { title: 'Live Kick', category: 'Just Chatting' }, session);
  assert.equal(res.status, 200);
  const target = await res.json();
  assert.equal(target.endpoint, 'rtmps://kick.example:443/app');
  assert.equal(target.key, 'kick-mock-key');
  assert.deepEqual(calls.kickPatch, { stream_title: 'Live Kick', category_id: 15 });
  const auth = { authorization: 'Bearer ' + session };
  const del = await (await call('/v1/session', { method: 'DELETE', headers: auth })).json();
  assert.deepEqual(del, { ok: true, revoked: true });
  assert.equal(calls.kickRevoke, 1);
});
