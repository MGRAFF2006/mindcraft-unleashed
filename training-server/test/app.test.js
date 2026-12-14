import { test } from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import AdmZip from "adm-zip";
import { createApp, LIMITS } from "../src/app.js";
import { MemoryStore } from "../src/store.js";

const contributor = "a".repeat(32);
const secret = "s".repeat(64);
const secretHash = createHash("sha256").update(secret).digest("hex");
const manifest = { schema: 1, sessionId: "20261104-120000-abcd", consent: { adult: true, providerTerms: true, othersAgreed: false } };
const quiet = { warn() {}, error() {} };

function zip(files) {
  const z = new AdmZip();
  for (const [name, text] of Object.entries(files)) z.addFile(name, Buffer.from(text));
  return z.toBuffer();
}

const good = () => zip({
  "manifest.json": JSON.stringify(manifest),
  "calls.jsonl": JSON.stringify({ callId: "c1", messages: [{ role: "user", content: "MossyFox: mine stone" }] }) + "\n",
  "events.jsonl": JSON.stringify({ id: 1, type: "tool_call" }) + "\n",
});

async function upload(handle, store, buf, extra = {}) {
  const [s1, created] = await handle("POST", "/v1/bundles",
    { contributor, secretHash, sessionId: manifest.sessionId, bytes: buf.length, manifest, ...extra }, {}, "1.2.3.4");
  assert.equal(s1, 200, JSON.stringify(created));
  await store.put(created.uploadUrl.slice("memory://".length).split("?")[0], buf);
  return handle("POST", `/v1/bundles/${created.id}/complete`, { contributor });
}

test("accepts a clean bundle", async () => {
  const store = new MemoryStore();
  const handle = createApp(store, { log: quiet });
  const [status, out] = await upload(handle, store, good());
  assert.equal(status, 200);
  assert.equal(out.status, "accepted");
  assert.equal((await store.list(`accepted/${contributor}/`)).length, 2);
  assert.equal((await store.list("pending/")).length, 0);
});

test("quarantines bundles with leaked secrets", async () => {
  const store = new MemoryStore();
  const handle = createApp(store, { log: quiet });
  const leaky = zip({
    "manifest.json": "{}",
    "calls.jsonl": JSON.stringify({ k: "sk-ant-abcdefghijklmnopqrstuvwx", m: "bob@example.org" }) + "\n",
    "events.jsonl": "",
  });
  const [, out] = await upload(handle, store, leaky);
  assert.equal(out.status, "quarantined");
  const record = JSON.parse((await store.get(`quarantine/${contributor}/${out.id}.json`)).toString());
  assert.deepEqual(record.checks.flags.sort(), ["api key", "email"]);
});

test("requires contributor consent", async () => {
  const handle = createApp(new MemoryStore(), { log: quiet });
  for (const consent of [{ adult: false, providerTerms: true }, { adult: true }, undefined]) {
    const [status] = await handle("POST", "/v1/bundles", {
      contributor,
      secretHash,
      sessionId: manifest.sessionId,
      bytes: 10,
      manifest: { ...manifest, consent },
    });
    assert.equal(status, 400);
  }
});

test("rejects oversized, invalid, and mismatched uploads", async () => {
  const store = new MemoryStore();
  const handle = createApp(store, { log: quiet });
  const [big] = await handle("POST", "/v1/bundles", {
    contributor,
    secretHash,
    sessionId: manifest.sessionId,
    bytes: LIMITS.bundleBytes + 1,
    manifest,
  });
  assert.equal(big, 413);

  const [bad, err] = await upload(handle, store, Buffer.from("not a zip"));
  assert.equal(bad, 400);
  assert.match(err.error, /not a zip/);

  const [, created] = await handle("POST", "/v1/bundles", {
    contributor,
    secretHash,
    sessionId: manifest.sessionId,
    bytes: 999,
    manifest,
  });
  await store.put(`quarantine/${contributor}/${created.id}.zip`, good());
  const [mismatch] = await handle("POST", `/v1/bundles/${created.id}/complete`, { contributor });
  assert.equal(mismatch, 400);
});

test("enforces contributor secret on upload and deletion", async () => {
  const store = new MemoryStore();
  const handle = createApp(store, { log: quiet });
  await upload(handle, store, good());

  const [taken] = await handle("POST", "/v1/bundles", {
    contributor,
    secretHash: "b".repeat(64),
    sessionId: manifest.sessionId,
    bytes: 10,
    manifest,
  });
  assert.equal(taken, 403);

  const [wrong] = await handle("DELETE", `/v1/contributors/${contributor}`, null, { "x-contributor-secret": "nope" });
  assert.equal(wrong, 403);

  const [ok, out] = await handle("DELETE", `/v1/contributors/${contributor}`, null, { "x-contributor-secret": secret });
  assert.equal(ok, 200);
  assert.equal(out.deleted, 2);
  assert.equal((await store.list(`accepted/${contributor}/`)).length, 0);
  assert.ok(await store.get(`tombstones/${contributor}.json`));
});

test("rate limits uploads per contributor", async () => {
  const handle = createApp(new MemoryStore(), { log: quiet });
  let last;
  for (let i = 0; i <= LIMITS.perContributorPerHour; i++) {
    [last] = await handle(
      "POST",
      "/v1/bundles",
      { contributor, secretHash, sessionId: manifest.sessionId, bytes: 10, manifest },
      {},
      "ip" + i,
    );
  }
  assert.equal(last, 429);
});
