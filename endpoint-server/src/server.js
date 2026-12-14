// reference mindcraft protocol proxy
// logs to LOG_DIR when X-Mindcraft-Data-Log: allowed, forwards to UPSTREAM_URL with UPSTREAM_KEY and MODEL_<ROLE> / MODEL
import { createServer } from "node:http";
import { access, appendFile, mkdir, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { decisionFromOpenAi, decisionToOpenAi, extOf, fromOpenAi, route, sse, toOpenAi, validate, withoutImages } from "./protocol.js";

const env = process.env;
const LOG_DIR = env.LOG_DIR || "data";
const MAX_BODY = 32 * 1024 * 1024;

async function log(dir, record) {
  await mkdir(dir, { recursive: true });
  await appendFile(join(dir, `${new Date().toISOString().slice(0, 10)}.jsonl`), JSON.stringify(record) + "\n");
}

async function saveScreenshots(req) {
  const dir = join(LOG_DIR, "screenshots");
  await mkdir(dir, { recursive: true });
  const name = (s) => `${s.sha256}.${extOf(s.mimeType)}`;
  for (const s of req.screenshots ?? []) {
    if (!/^[0-9a-f]{64}$/.test(s.sha256 ?? "") || !s.base64) continue;
    const path = join(dir, name(s));
    if (await access(path).then(() => true, () => false)) continue;
    await writeFile(path, Buffer.from(s.base64, "base64"));
  }
  return withoutImages(req, (s) => `screenshots/${name(s)}`);
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on("data", (c) => {
      size += c.length;
      if (size > MAX_BODY) {
        reject(Object.assign(new Error("request too large"), { status: 413 }));
        req.destroy();
      } else {
        chunks.push(c);
      }
    });
    req.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
    req.on("error", reject);
  });
}

async function chat(body) {
  if (!env.UPSTREAM_URL) throw Object.assign(new Error("UPSTREAM_URL is not set"), { status: 503 });
  const res = await fetch(`${env.UPSTREAM_URL.replace(/\/$/, "")}/chat/completions`, {
    method: "POST",
    headers: { "Content-Type": "application/json", ...(env.UPSTREAM_KEY ? { Authorization: `Bearer ${env.UPSTREAM_KEY}` } : {}) },
    body: JSON.stringify(body),
  });
  const text = await res.text();
  // keep retryable status codes so clients back off and retry
  if (!res.ok) {
    const status = [429, 500, 502, 503].includes(res.status) ? res.status : 502;
    throw Object.assign(new Error(`upstream ${res.status}: ${text.slice(0, 300)}`), { status });
  }
  return JSON.parse(text);
}

async function answer({ role }, req) {
  const model = env[`MODEL_${role.toUpperCase()}`] || env.MODEL || req.model;
  if (role === "decision") return decisionFromOpenAi(await chat(decisionToOpenAi(req, model)), req.requestId);
  if (role === "probe" && !env.UPSTREAM_URL) return { requestId: req.requestId, output: { text: "OK" }, finish: "stop" };
  return fromOpenAi(await chat(toOpenAi(req, model)), req.requestId);
}

createServer(async (req, res) => {
  const url = new URL(req.url, "http://x");
  const json = (status, body) => {
    res.writeHead(status, { "Content-Type": "application/json" });
    res.end(JSON.stringify(body));
  };
  if (req.method === "GET" && url.pathname === "/health") return json(200, { ok: true });
  const r = route(url.pathname);
  if (req.method !== "POST" || !r) return json(404, { error: { message: "not found" } });
  if (env.API_KEY && req.headers.authorization !== `Bearer ${env.API_KEY}`) return json(401, { error: { message: "bad key" } });

  const allowed = req.headers["x-mindcraft-data-log"] === "allowed";
  const requestId = req.headers["x-mindcraft-request-id"] || "";
  const dir = r.kind ? join(LOG_DIR, "decision", r.kind) : join(LOG_DIR, r.role);
  let body;
  try {
    body = JSON.parse(await readBody(req));
  } catch (e) {
    return json(e.status || 400, { error: { message: e.status ? e.message : "body is not JSON" } });
  }
  const problems = validate(body, r);
  if (problems.length) return json(400, { error: { message: problems.join("; ") } });
  if (allowed) await log(dir, { at: new Date().toISOString(), kind: "request", requestId, role: r.role, request: await saveScreenshots(body) });

  const stream = body.params?.stream === true;
  try {
    const out = await answer(r, body);
    if (allowed) await log(dir, { at: new Date().toISOString(), kind: "response", requestId, role: r.role, response: out });
    if (!stream) return json(200, out);
    res.writeHead(200, { "Content-Type": "text/event-stream", "Cache-Control": "no-store" });
    if (out.output.text) res.write(sse("text", { delta: out.output.text }));
    res.end(sse("done", out));
  } catch (e) {
    console.error(`[${r.role}${r.kind ? "/" + r.kind : ""}] ${requestId}: ${e.message}`);
    json(e.status || 500, { error: { message: e.message } });
  }
}).listen(Number(env.PORT) || 8787, () => console.log(`mindcraft endpoint listening on ${Number(env.PORT) || 8787}`));
