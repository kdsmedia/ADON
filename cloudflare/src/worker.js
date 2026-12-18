// ADON media worker: turns a Firebase login into short-lived R2 URLs.
//
// The R2 access keys live here (as Worker secrets), never in the APK or the panel, so a
// decompiled client cannot wipe the bucket. Every request must carry a Firebase ID token.
//
// Routes
//   GET  /health          -> { ok, bucket, keys, adminCount }
//   POST /sign/put        -> { key, url, expires }   body { name, contentType }
//   POST /sign/get        -> { url, expires }        body { key }
//   POST /sign/delete     -> { ok }                  body { key }
//
// Secrets (wrangler secret put ...)
//   R2_ACCOUNT_ID, R2_BUCKET, R2_ACCESS_KEY_ID, R2_SECRET_ACCESS_KEY, FIREBASE_API_KEY
// Vars (wrangler.toml)
//   ALLOWED_ORIGIN, ADMIN_EMAILS, URL_TTL_SECONDS

import { AwsClient } from 'aws4fetch';

// Non-secret settings are baked in so a copy-paste deploy in the dashboard only needs the
// three real secrets (R2_ACCESS_KEY_ID, R2_SECRET_ACCESS_KEY, FIREBASE_API_KEY).
const DEFAULTS = {
  R2_ACCOUNT_ID: 'b603d3279be84e86fc6f2cf8d5dec65f',
  R2_BUCKET: 'adon-media',
  ALLOWED_ORIGIN: 'https://kdsmedia.github.io',
  ADMIN_EMAILS: 'appsidhanie@gmail.com,altomediaindonesia@gmail.com',
  URL_TTL_SECONDS: '3600',
};

const cfg = (env, key) => (env && env[key]) || DEFAULTS[key] || '';

const TOKEN_TTL_MS = 5 * 60 * 1000;
const tokenCache = new Map();

const corsHeaders = (env) => ({
  'Access-Control-Allow-Origin': cfg(env, 'ALLOWED_ORIGIN') || '*',
  'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
  'Access-Control-Allow-Headers': 'Authorization, Content-Type',
  'Access-Control-Max-Age': '86400',
});

function json(body, status, env) {
  return new Response(JSON.stringify(body), {
    status: status || 200,
    headers: { 'Content-Type': 'application/json', ...corsHeaders(env) },
  });
}

/** Verifies a Firebase ID token through Identity Toolkit and caches the answer briefly. */
async function whoami(request, env) {
  const header = request.headers.get('Authorization') || '';
  const token = header.startsWith('Bearer ') ? header.slice(7).trim() : '';
  if (!token) return null;
  const cacheKey = token.slice(-32);
  const hit = tokenCache.get(cacheKey);
  if (hit && hit.exp > Date.now()) return hit.user;

  const res = await fetch(
    `https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=${env.FIREBASE_API_KEY}`,
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ idToken: token }),
    },
  );
  if (!res.ok) return null;
  const data = await res.json();
  const account = (data.users || [])[0];
  if (!account || !account.localId) return null;

  const user = { uid: account.localId, email: (account.email || '').toLowerCase() };
  if (tokenCache.size > 500) tokenCache.clear();
  tokenCache.set(cacheKey, { user, exp: Date.now() + TOKEN_TTL_MS });
  return user;
}

function admins(env) {
  return (cfg(env, 'ADMIN_EMAILS') || '')
    .split(',')
    .map((e) => e.trim().toLowerCase())
    .filter(Boolean);
}

function safeName(name) {
  return (
    (name || 'file')
      .replace(/[^A-Za-z0-9._-]/g, '_')
      .replace(/^[._]+/, '')
      .slice(0, 80) || 'file'
  );
}

function signer(env) {
  return new AwsClient({
    accessKeyId: env.R2_ACCESS_KEY_ID,
    secretAccessKey: env.R2_SECRET_ACCESS_KEY,
    service: 's3',
    region: 'auto',
  });
}

async function presign(env, method, key, ttl) {
  const url = new URL(
    `https://${cfg(env, 'R2_ACCOUNT_ID')}.r2.cloudflarestorage.com/${cfg(env, 'R2_BUCKET')}/${key}`,
  );
  url.searchParams.set('X-Amz-Expires', String(ttl));
  const signed = await signer(env).sign(new Request(url.toString(), { method }), {
    aws: { signQuery: true },
  });
  return signed.url;
}

/** A user may only touch their own prefix; an admin may touch anything under media/. */
function allowed(user, key, env) {
  if (!key || key.includes('..')) return false;
  if (!key.startsWith('media/')) return false;
  if (admins(env).includes(user.email)) return true;
  return key.startsWith(`media/${user.uid}/`);
}

async function readJson(request) {
  try {
    return await request.json();
  } catch (e) {
    return {};
  }
}

export default {
  async fetch(request, env) {
    if (request.method === 'OPTIONS') {
      return new Response(null, { status: 204, headers: corsHeaders(env) });
    }

    const url = new URL(request.url);
    const ttl = parseInt(cfg(env, 'URL_TTL_SECONDS') || '3600', 10);

    if (url.pathname === '/health') {
      return json(
        {
          ok: true,
          bucket: cfg(env, 'R2_BUCKET') ? 'set' : 'missing',
          keys: env.R2_ACCESS_KEY_ID && env.R2_SECRET_ACCESS_KEY ? 'set' : 'missing',
          adminCount: admins(env).length,
        },
        200,
        env,
      );
    }

    const user = await whoami(request, env);
    if (!user) return json({ error: 'token Firebase tidak valid' }, 401, env);

    if (url.pathname === '/sign/put') {
      const body = await readJson(request);
      const key = `media/${user.uid}/${Date.now()}-${safeName(body.name)}`;
      const signedUrl = await presign(env, 'PUT', key, ttl);
      return json({ key, url: signedUrl, expires: ttl }, 200, env);
    }

    if (url.pathname === '/sign/get') {
      const body = await readJson(request);
      const key = String(body.key || '');
      if (!allowed(user, key, env)) return json({ error: 'tidak berhak' }, 403, env);
      const signedUrl = await presign(env, 'GET', key, ttl);
      return json({ url: signedUrl, expires: ttl }, 200, env);
    }

    if (url.pathname === '/sign/delete') {
      const body = await readJson(request);
      const key = String(body.key || '');
      if (!allowed(user, key, env)) return json({ error: 'tidak berhak' }, 403, env);
      const signedUrl = await presign(env, 'DELETE', key, 60);
      const res = await fetch(signedUrl, { method: 'DELETE' });
      return json({ ok: res.ok, status: res.status }, res.ok ? 200 : 502, env);
    }

    return json({ error: 'rute tidak dikenal' }, 404, env);
  },
};
