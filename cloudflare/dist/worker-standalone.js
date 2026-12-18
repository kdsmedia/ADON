// src/worker-standalone.js
var DEFAULTS = {
  R2_ACCOUNT_ID: "b603d3279be84e86fc6f2cf8d5dec65f",
  R2_BUCKET: "adon-media",
  ALLOWED_ORIGIN: "https://kdsmedia.github.io",
  ADMIN_EMAILS: "appsidhanie@gmail.com,altomediaindonesia@gmail.com",
  URL_TTL_SECONDS: "3600"
};
var cfg = (env, key) => env && env[key] || DEFAULTS[key] || "";
var TOKEN_TTL_MS = 5 * 60 * 1e3;
var tokenCache = /* @__PURE__ */ new Map();
var corsHeaders = (env) => ({
  "Access-Control-Allow-Origin": cfg(env, "ALLOWED_ORIGIN"),
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type",
  "Access-Control-Max-Age": "86400"
});
var json = (body, status, env) => new Response(JSON.stringify(body), {
  status: status || 200,
  headers: { "Content-Type": "application/json", ...corsHeaders(env) }
});
var rfc3986 = (s) => encodeURIComponent(s).replace(/[!'()*]/g, (c) => "%" + c.charCodeAt(0).toString(16).toUpperCase());
var toHex = (buffer) => [...new Uint8Array(buffer)].map((b) => b.toString(16).padStart(2, "0")).join("");
async function sha256Hex(text) {
  return toHex(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text)));
}
async function hmac(key, text) {
  const cryptoKey = await crypto.subtle.importKey(
    "raw",
    typeof key === "string" ? new TextEncoder().encode(key) : key,
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign"]
  );
  return crypto.subtle.sign("HMAC", cryptoKey, new TextEncoder().encode(text));
}
var amzDate = (d) => d.toISOString().replace(/[:-]|\.\d{3}/g, "");
async function presign(env, method, key, ttl, extra) {
  const host = `${cfg(env, "R2_ACCOUNT_ID")}.r2.cloudflarestorage.com`;
  const bucket = cfg(env, "R2_BUCKET");
  const path = "/" + [bucket, ...key.split("/")].map(rfc3986).join("/");
  const now = /* @__PURE__ */ new Date();
  const stamp = amzDate(now).slice(0, 8);
  const scope = `${stamp}/auto/s3/aws4_request`;
  const params = {
    "X-Amz-Algorithm": "AWS4-HMAC-SHA256",
    "X-Amz-Credential": `${env.R2_ACCESS_KEY_ID}/${scope}`,
    "X-Amz-Date": amzDate(now),
    "X-Amz-Expires": String(ttl),
    "X-Amz-SignedHeaders": "host"
  };
  for (const [k, v] of Object.entries(extra || {}))
    params[k] = v;
  const query = Object.keys(params).sort().map((k) => `${rfc3986(k)}=${rfc3986(params[k])}`).join("&");
  const canonicalRequest = [
    method,
    path,
    query,
    `host:${host}
`,
    "host",
    "UNSIGNED-PAYLOAD"
  ].join("\n");
  const stringToSign = [
    "AWS4-HMAC-SHA256",
    params["X-Amz-Date"],
    scope,
    await sha256Hex(canonicalRequest)
  ].join("\n");
  const kDate = await hmac(`AWS4${env.R2_SECRET_ACCESS_KEY}`, stamp);
  const kRegion = await hmac(kDate, "auto");
  const kService = await hmac(kRegion, "s3");
  const kSigning = await hmac(kService, "aws4_request");
  const signature = toHex(await hmac(kSigning, stringToSign));
  return `https://${host}${path}?${query}&X-Amz-Signature=${signature}`;
}
async function whoami(request, env) {
  const header = request.headers.get("Authorization") || "";
  const token = header.startsWith("Bearer ") ? header.slice(7).trim() : "";
  return userFromToken(token, env);
}
async function userFromToken(token, env) {
  if (!token)
    return null;
  const cacheKey = token.slice(-32);
  const hit = tokenCache.get(cacheKey);
  if (hit && hit.exp > Date.now())
    return hit.user;
  const res = await fetch(
    `https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=${env.FIREBASE_API_KEY}`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ idToken: token })
    }
  );
  if (!res.ok)
    return null;
  const data = await res.json();
  const account = (data.users || [])[0];
  if (!account || !account.localId)
    return null;
  const user = { uid: account.localId, email: (account.email || "").toLowerCase() };
  if (tokenCache.size > 500)
    tokenCache.clear();
  tokenCache.set(cacheKey, { user, exp: Date.now() + TOKEN_TTL_MS });
  return user;
}
var admins = (env) => cfg(env, "ADMIN_EMAILS").split(",").map((e) => e.trim().toLowerCase()).filter(Boolean);
function allowed(user, key, env) {
  if (!key || key.includes(".."))
    return false;
  if (!key.startsWith("media/"))
    return false;
  if (admins(env).includes(user.email))
    return true;
  return key.startsWith(`media/${user.uid}/`);
}
var downloadName = (key) => safeName(String(key).split("/").pop().replace(/^\d+-/, "")) || "unduhan";
var safeName = (name) => (name || "file").replace(/[^A-Za-z0-9._-]/g, "_").replace(/^[._]+/, "").slice(0, 80) || "file";
async function readJson(request) {
  try {
    return await request.json();
  } catch (e) {
    return {};
  }
}
var DeviceRoom = class {
  constructor(state, env) {
    this.state = state;
    this.env = env;
    this.device = null;
    this.viewers = /* @__PURE__ */ new Set();
  }
  async fetch(request) {
    if (request.headers.get("Upgrade") !== "websocket") {
      return new Response("websocket saja", { status: 426 });
    }
    const role = new URL(request.url).searchParams.get("role") === "device" ? "device" : "viewer";
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    server.accept();
    if (role === "device") {
      if (this.device) {
        try {
          this.device.close(1012, "diganti");
        } catch (e) {
        }
      }
      this.device = server;
      server.addEventListener("message", (event) => this.toViewers(event.data));
      server.addEventListener("close", () => {
        if (this.device !== server)
          return;
        this.device = null;
        this.toViewers(JSON.stringify({ t: "device-offline" }));
      });
      this.toViewers(JSON.stringify({ t: "device-online" }));
    } else {
      this.viewers.add(server);
      server.addEventListener("message", (event) => {
        if (this.device) {
          try {
            this.device.send(event.data);
          } catch (e) {
          }
        }
      });
      server.addEventListener("close", () => this.viewers.delete(server));
      if (this.device) {
        try {
          server.send(JSON.stringify({ t: "device-online" }));
        } catch (e) {
        }
        try {
          this.device.send(JSON.stringify({ t: "viewer-joined" }));
        } catch (e) {
        }
      } else {
        try {
          server.send(JSON.stringify({ t: "device-offline" }));
        } catch (e) {
        }
      }
    }
    return new Response(null, { status: 101, webSocket: client });
  }
  toViewers(data) {
    for (const viewer of this.viewers) {
      try {
        viewer.send(data);
      } catch (e) {
        this.viewers.delete(viewer);
      }
    }
  }
};
var worker_standalone_default = {
  async fetch(request, env) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders(env) });
    }
    const url = new URL(request.url);
    const ttl = parseInt(cfg(env, "URL_TTL_SECONDS"), 10) || 3600;
    const proyeksi = url.pathname.match(/^\/proyeksi\/([A-Za-z0-9_-]{1,64})$/);
    if (proyeksi) {
      if (request.headers.get("Upgrade") !== "websocket") {
        return new Response("websocket saja", { status: 426, headers: corsHeaders(env) });
      }
      const role = url.searchParams.get("role") === "device" ? "device" : "viewer";
      const viewer = await userFromToken(url.searchParams.get("token") || "", env);
      if (!viewer)
        return new Response("token Firebase tidak valid", { status: 401 });
      if (role === "viewer" && !admins(env).includes(viewer.email)) {
        return new Response("bukan admin", { status: 403 });
      }
      if (!env.ROOMS)
        return new Response("relay belum diaktifkan", { status: 503 });
      return env.ROOMS.get(env.ROOMS.idFromName(proyeksi[1])).fetch(request);
    }
    if (url.pathname === "/health") {
      return json(
        {
          ok: true,
          relay: env.ROOMS ? "on" : "off",
          bucket: cfg(env, "R2_BUCKET") ? "set" : "missing",
          keys: env.R2_ACCESS_KEY_ID && env.R2_SECRET_ACCESS_KEY ? "set" : "missing",
          adminCount: admins(env).length
        },
        200,
        env
      );
    }
    const user = await whoami(request, env);
    if (!user)
      return json({ error: "token Firebase tidak valid" }, 401, env);
    if (url.pathname === "/sign/put") {
      const body = await readJson(request);
      const key = `media/${user.uid}/${Date.now()}-${safeName(body.name)}`;
      return json({ key, url: await presign(env, "PUT", key, ttl), expires: ttl }, 200, env);
    }
    if (url.pathname === "/sign/get") {
      const body = await readJson(request);
      const key = String(body.key || "");
      if (!allowed(user, key, env))
        return json({ error: "tidak berhak" }, 403, env);
      const extra = body.download ? { "response-content-disposition": `attachment; filename="${downloadName(key)}"` } : void 0;
      return json({ url: await presign(env, "GET", key, ttl, extra), expires: ttl }, 200, env);
    }
    if (url.pathname === "/sign/delete") {
      const body = await readJson(request);
      const key = String(body.key || "");
      if (!allowed(user, key, env))
        return json({ error: "tidak berhak" }, 403, env);
      const res = await fetch(await presign(env, "DELETE", key, 60), { method: "DELETE" });
      if (res.ok)
        return json({ ok: true }, 200, env);
      const detail = await res.text().catch(() => "");
      const code = (detail.match(/<Code>([^<]+)<\/Code>/) || [])[1] || "";
      const error = code === "ObjectLockedByBucketPolicy" ? "objek dikunci bucket lock, hapus aturannya di dashboard R2" : "R2 menolak hapus" + (code ? " (" + code + ")" : "");
      return json({ ok: false, status: res.status, code, error }, 502, env);
    }
    return json({ error: "rute tidak dikenal" }, 404, env);
  }
};
export {
  DeviceRoom,
  worker_standalone_default as default,
  presign
};
