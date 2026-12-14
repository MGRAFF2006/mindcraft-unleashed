import { createServer } from "node:http";
import { createApp, LIMITS } from "./app.js";
import { S3Store } from "./store.js";

const env = process.env;
for (const name of ["BUCKET", "ENDPOINT", "ACCESS_KEY_ID", "SECRET_ACCESS_KEY"]) {
  if (!env[name]) {
    console.error(`${name} is not set; link a bucket to this service`);
    process.exit(1);
  }
}

const store = new S3Store({
  bucket: env.BUCKET,
  endpoint: env.ENDPOINT,
  region: env.REGION,
  accessKeyId: env.ACCESS_KEY_ID,
  secretAccessKey: env.SECRET_ACCESS_KEY,
  forcePathStyle: env.S3_PATH_STYLE === "true",
});
const handle = createApp(store);

function readJson(req) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on("data", (chunk) => {
      size += chunk.length;
      if (size > LIMITS.jsonBody) {
        reject(Object.assign(new Error("request too large"), { status: 413 }));
        req.destroy();
      } else {
        chunks.push(chunk);
      }
    });
    req.on("end", () => {
      if (!chunks.length) return resolve(null);
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString("utf8")));
      } catch {
        reject(Object.assign(new Error("body is not JSON"), { status: 400 }));
      }
    });
    req.on("error", reject);
  });
}

const port = Number(env.PORT) || 8080;

createServer(async (req, res) => {
  const send = (status, body) => {
    res.writeHead(status, { "Content-Type": "application/json", "Cache-Control": "no-store" });
    res.end(JSON.stringify(body));
  };
  try {
    const body = req.method === "POST" ? await readJson(req) : null;
    const ip = (req.headers["x-forwarded-for"] || "").split(",")[0].trim() || req.socket.remoteAddress || "?";
    const [status, out] = await handle(req.method, new URL(req.url, "http://x").pathname, body, req.headers, ip);
    send(status, out);
  } catch (e) {
    send(e.status || 500, { error: e.status ? e.message : "internal error" });
  }
}).listen(port, () => console.log(`training server listening on ${port}`));
