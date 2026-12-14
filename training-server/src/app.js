// bucket layout:
//   contributors/<c>.json          { secretHash, createdAt }
//   pending/<id>.json              created, waiting for upload
//   quarantine/<c>/<id>.zip|.json  uploaded bundle and check results
//   accepted/<c>/<id>.zip|.json    validated bundle
//   tombstones/<c>.json            { deletedAt } when a contributor gets deleted
import { createHash, randomBytes, timingSafeEqual } from "node:crypto";
import AdmZip from "adm-zip";

export const LIMITS = {
  bundleBytes: 50 * 1024 * 1024,
  unzippedBytes: 600 * 1024 * 1024,
  jsonBody: 1024 * 1024,
  uploadUrlSeconds: 30 * 60,
  perIpPerHour: 60,
  perContributorPerHour: 30,
};

const CONTRIBUTOR = /^[0-9a-f]{32}$/;
const SECRET_HASH = /^[0-9a-f]{64}$/;
const SESSION = /^\d{8}-\d{6}-[0-9a-f]{4}$/;
const BUNDLE = /^[0-9a-f]{32}$/;
const KNOWN_SCHEMAS = new Set([1]);

// stuff the client scrubber should have removed, a match sends the bundle to quarantine
const LEAKS = [
  ["api key", /sk-(?:ant-|proj-|or-)?[A-Za-z0-9_-]{16,}|AIza[0-9A-Za-z_-]{30,}|gh[pousr]_[A-Za-z0-9]{20,}|hf_[A-Za-z0-9]{20,}/],
  ["email", /[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/],
  ["ip address", /(?<![\d.])(?:25[0-5]|2[0-4]\d|1?\d?\d)(?:\.(?:25[0-5]|2[0-4]\d|1?\d?\d)){3}(?![\d.])/],
  ["home path", /(?:\/home\/|\/Users\/|C:\\Users\\)[A-Za-z0-9._-]+/],
];

export class HttpError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

const sha256 = (s) => createHash("sha256").update(s).digest("hex");
const json = (buf) => JSON.parse(buf.toString("utf8"));

class RateLimit {
  constructor(perHour, now) {
    this.perHour = perHour;
    this.now = now;
    this.hits = new Map();
  }

  take(key) {
    const t = this.now();
    const recent = (this.hits.get(key) || []).filter((x) => t - x < 3600_000);
    if (recent.length >= this.perHour) {
      throw new HttpError(429, "too many uploads, try again later");
    }
    recent.push(t);
    this.hits.set(key, recent);
  }
}

export function createApp(store, { now = () => Date.now(), log = console } = {}) {
  const ipLimit = new RateLimit(LIMITS.perIpPerHour, now);
  const contributorLimit = new RateLimit(LIMITS.perContributorPerHour, now);

  async function contributorFor(c, secretHash) {
    const key = `contributors/${c}.json`;
    const existing = await store.get(key);
    if (!existing) {
      await store.put(key, JSON.stringify({ secretHash, createdAt: new Date(now()).toISOString() }));
      return;
    }
    if (json(existing).secretHash !== secretHash) throw new HttpError(403, "this contributor id belongs to someone else");
  }

  async function createBundle(body, ip) {
    const { contributor, secretHash, sessionId, bytes, manifest } = body || {};
    if (!CONTRIBUTOR.test(contributor || "")) throw new HttpError(400, "bad contributor id");
    if (!SECRET_HASH.test(secretHash || "")) throw new HttpError(400, "bad secret hash");
    if (!SESSION.test(sessionId || "")) throw new HttpError(400, "bad session id");
    if (!Number.isInteger(bytes) || bytes <= 0) throw new HttpError(400, "bad size");
    if (bytes > LIMITS.bundleBytes) throw new HttpError(413, `bundles are limited to ${LIMITS.bundleBytes / 1024 / 1024} MB`);
    checkManifest(manifest);
    ipLimit.take(ip);
    contributorLimit.take(contributor);
    await contributorFor(contributor, secretHash);
    const id = randomBytes(16).toString("hex");
    await store.put(`pending/${id}.json`, JSON.stringify({ contributor, sessionId, bytes, manifest, createdAt: new Date(now()).toISOString() }));
    return { id, uploadUrl: await store.uploadUrl(`quarantine/${contributor}/${id}.zip`, bytes, LIMITS.uploadUrlSeconds) };
  }

  async function completeBundle(id, body) {
    if (!BUNDLE.test(id)) throw new HttpError(404, "no such bundle");
    const pendingKey = `pending/${id}.json`;
    const raw = await store.get(pendingKey);
    if (!raw) throw new HttpError(404, "no such bundle");
    const pending = json(raw);
    if (body?.contributor !== pending.contributor) throw new HttpError(403, "not your bundle");
    const zipKey = `quarantine/${pending.contributor}/${id}.zip`;
    const size = await store.size(zipKey);
    if (size === null) throw new HttpError(409, "the bundle was not uploaded");
    if (size !== pending.bytes) throw new HttpError(400, "the upload does not match the declared size");

    const checks = inspect(await store.get(zipKey));
    const record = { ...pending, completedAt: new Date(now()).toISOString(), checks };
    const accepted = checks.errors.length === 0 && checks.flags.length === 0;
    if (checks.errors.length) {
      await store.delete(zipKey);
      await store.delete(pendingKey);
      throw new HttpError(400, "the bundle is not valid: " + checks.errors.join("; "));
    }
    if (accepted) {
      await store.move(zipKey, `accepted/${pending.contributor}/${id}.zip`);
      await store.put(`accepted/${pending.contributor}/${id}.json`, JSON.stringify(record));
    } else {
      await store.put(`quarantine/${pending.contributor}/${id}.json`, JSON.stringify(record));
      log.warn?.(`bundle ${id} quarantined: ${checks.flags.join(", ")}`);
    }
    await store.delete(pendingKey);
    return { id, status: accepted ? "accepted" : "quarantined" };
  }

  async function deleteContributor(c, secret) {
    if (!CONTRIBUTOR.test(c)) throw new HttpError(404, "no such contributor");
    const raw = await store.get(`contributors/${c}.json`);
    if (!raw) throw new HttpError(404, "no such contributor");
    const expected = Buffer.from(json(raw).secretHash, "hex");
    const given = Buffer.from(sha256(secret || ""), "hex");
    if (expected.length !== given.length || !timingSafeEqual(expected, given)) throw new HttpError(403, "wrong secret");
    let deleted = 0;
    for (const prefix of [`quarantine/${c}/`, `accepted/${c}/`]) {
      for (const key of await store.list(prefix)) {
        await store.delete(key);
        deleted++;
      }
    }
    for (const key of await store.list("pending/")) {
      const p = await store.get(key);
      if (p && json(p).contributor === c) {
        await store.delete(key);
        deleted++;
      }
    }
    await store.put(`tombstones/${c}.json`, JSON.stringify({ deletedAt: new Date(now()).toISOString() }));
    return { deleted };
  }

  return async function handle(method, path, body, headers = {}, ip = "?") {
    try {
      if (method === "GET" && path === "/health") return [200, { ok: true }];
      if (method === "POST" && path === "/v1/bundles") return [200, await createBundle(body, ip)];
      let m = path.match(/^\/v1\/bundles\/([^/]+)\/complete$/);
      if (method === "POST" && m) return [200, await completeBundle(m[1], body)];
      m = path.match(/^\/v1\/contributors\/([^/]+)$/);
      if (method === "DELETE" && m) return [200, await deleteContributor(m[1], headers["x-contributor-secret"])];
      return [404, { error: "not found" }];
    } catch (e) {
      if (e instanceof HttpError) return [e.status, { error: e.message }];
      log.error?.(e);
      return [500, { error: "internal error" }];
    }
  };
}

function checkManifest(m) {
  if (!m || typeof m !== "object") throw new HttpError(400, "manifest missing");
  if (!KNOWN_SCHEMAS.has(m.schema ?? 1)) throw new HttpError(400, "unknown trace schema");
  if (m.shareable === false) throw new HttpError(400, "this session is not shareable");
  const c = m.consent || {};
  if (c.adult !== true) throw new HttpError(400, "the sharer must confirm they are 18 or older");
  if (c.providerTerms !== true) throw new HttpError(400, "the sharer must confirm their providers' training data rules allow this");
}

export function inspect(buf) {
  const errors = [];
  const flags = new Set();
  let zip;
  try {
    zip = new AdmZip(buf);
  } catch {
    return { errors: ["not a zip file"], flags: [] };
  }
  const entries = zip.getEntries();
  const names = new Set(entries.map((e) => e.entryName));
  for (const required of ["manifest.json", "calls.jsonl", "events.jsonl"]) {
    if (!names.has(required)) errors.push(`${required} missing`);
  }
  // check declared sizes from zip headers before inflating, no zip bombs
  const total = entries.reduce((n, e) => n + (e.header.size || 0), 0);
  if (total > LIMITS.unzippedBytes) errors.push("too large unpacked");
  if (entries.some((e) => e.entryName.includes("..") || e.entryName.startsWith("/"))) errors.push("bad paths");
  if (errors.length) return { errors, flags: [] };

  let calls = 0;
  for (const e of entries) {
    const text = e.getData().toString("utf8");
    if (e.entryName.endsWith(".jsonl")) {
      for (const line of text.split("\n")) {
        if (!line.trim()) continue;
        try {
          JSON.parse(line);
        } catch {
          errors.push(`${e.entryName}: a line is not JSON`);
          break;
        }
        if (e.entryName === "calls.jsonl") calls++;
      }
    } else if (e.entryName === "manifest.json") {
      try {
        JSON.parse(text);
      } catch {
        errors.push("manifest.json is not JSON");
      }
    }
    if (/\.(jsonl|json|txt)$/.test(e.entryName) && e.entryName !== "manifest.json") {
      for (const [what, re] of LEAKS) {
        if (re.test(text)) flags.add(what);
      }
    }
  }
  return { errors, flags: [...flags], calls, files: entries.length };
}
