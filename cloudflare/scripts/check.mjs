// Offline check for the media worker: the Google call is stubbed, the SigV4 signing is real.
// Run with `npm run check`.
import assert from 'node:assert/strict';
const worker = (await import(process.env.WORKER_MODULE || '../src/worker.js')).default;

const env = {
  R2_ACCOUNT_ID: '0123456789abcdef0123456789abcdef',
  R2_BUCKET: 'adon-media',
  R2_ACCESS_KEY_ID: 'AKIAEXAMPLE',
  R2_SECRET_ACCESS_KEY: 'secret-example',
  FIREBASE_API_KEY: 'fake-key',
  ADMIN_EMAILS: 'appsidhanie@gmail.com,altomediaindonesia@gmail.com',
  ALLOWED_ORIGIN: 'https://kdsmedia.github.io',
  URL_TTL_SECONDS: '3600',
};

const TOKENS = {
  'token-owner': { localId: 'uid-owner', email: 'owner@example.com' },
  'token-admin': { localId: 'uid-admin', email: 'appsidhanie@gmail.com' },
};

const realFetch = globalThis.fetch;
globalThis.fetch = async (input, init) => {
  const url = String(input);
  if (url.includes('identitytoolkit')) {
    const { idToken } = JSON.parse(init.body);
    const account = TOKENS[idToken];
    return new Response(JSON.stringify(account ? { users: [account] } : {}), { status: 200 });
  }
  return new Response('{}', { status: 200 });
};

const call = (path, body, token) =>
  worker.fetch(
    new Request(`https://worker.example${path}`, {
      method: body === undefined ? 'GET' : 'POST',
      headers: token ? { Authorization: `Bearer ${token}` } : {},
      body: body === undefined ? undefined : JSON.stringify(body),
    }),
    env,
  );

// health needs no token
const health = await (await call('/health')).json();
assert.equal(health.ok, true);
assert.equal(health.bucket, 'set');
assert.equal(health.adminCount, 2);

// no token -> 401
assert.equal((await call('/sign/put', { name: 'a.mp4' })).status, 401);

// unknown token -> 401
assert.equal((await call('/sign/put', { name: 'a.mp4' }, 'nope')).status, 401);

// a real token gets a signed PUT under its own uid
const put = await call('/sign/put', { name: 'video besar (1).mp4', contentType: 'video/mp4' }, 'token-owner');
assert.equal(put.status, 200);
const putBody = await put.json();
assert.match(putBody.key, /^media\/uid-owner\/\d+-video_besar__1_.mp4$/);
assert.match(putBody.url, /^https:\/\/0123456789abcdef0123456789abcdef\.r2\.cloudflarestorage\.com\/adon-media\/media\/uid-owner\//);
assert.match(putBody.url, /X-Amz-Signature=/);
assert.match(putBody.url, /X-Amz-Expires=3600/);

// the owner can read its own key, a stranger cannot, an admin can
const own = await call('/sign/get', { key: putBody.key }, 'token-owner');
assert.equal(own.status, 200);
assert.match((await own.json()).url, /X-Amz-Signature=/);

const stranger = await call('/sign/get', { key: putBody.key }, 'token-admin');
assert.equal(stranger.status, 200, 'admin may read anything under media/');

const other = await call('/sign/get', { key: 'media/uid-someone/1-x.mp4' }, 'token-owner');
assert.equal(other.status, 403);

// path traversal and non-media keys are refused
assert.equal((await call('/sign/get', { key: 'media/uid-owner/../../etc/passwd' }, 'token-owner')).status, 403);
assert.equal((await call('/sign/get', { key: 'other/uid-owner/x' }, 'token-owner')).status, 403);

// unknown route
assert.equal((await call('/nope', {}, 'token-owner')).status, 404);

// CORS preflight
const pre = await worker.fetch(new Request('https://worker.example/sign/put', { method: 'OPTIONS' }), env);
assert.equal(pre.status, 204);
assert.equal(pre.headers.get('Access-Control-Allow-Origin'), 'https://kdsmedia.github.io');

globalThis.fetch = realFetch;
console.log('worker check: semua lulus');
