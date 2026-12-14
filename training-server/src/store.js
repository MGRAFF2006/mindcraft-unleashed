import {
  CopyObjectCommand, DeleteObjectCommand, GetObjectCommand, HeadObjectCommand, ListObjectsV2Command, PutObjectCommand, S3Client,
} from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";

export class S3Store {
  constructor({ bucket, endpoint, region, accessKeyId, secretAccessKey, forcePathStyle = false }) {
    this.bucket = bucket;
    this.s3 = new S3Client({ endpoint, region: region || "auto", forcePathStyle, credentials: { accessKeyId, secretAccessKey } });
  }

  // sign Content-Length and Content-Type so uploads can't go over the declared size
  async uploadUrl(key, bytes, seconds) {
    return getSignedUrl(this.s3, new PutObjectCommand({ Bucket: this.bucket, Key: key, ContentType: "application/zip", ContentLength: bytes }),
      { expiresIn: seconds, signableHeaders: new Set(["content-type", "content-length"]) });
  }

  async size(key) {
    try {
      return (await this.s3.send(new HeadObjectCommand({ Bucket: this.bucket, Key: key }))).ContentLength ?? 0;
    } catch (e) {
      if (e.$metadata?.httpStatusCode === 404 || e.name === "NotFound") return null;
      throw e;
    }
  }

  async get(key) {
    try {
      const r = await this.s3.send(new GetObjectCommand({ Bucket: this.bucket, Key: key }));
      return Buffer.from(await r.Body.transformToByteArray());
    } catch (e) {
      if (e.$metadata?.httpStatusCode === 404 || e.name === "NoSuchKey") return null;
      throw e;
    }
  }

  async put(key, body, contentType = "application/json") {
    await this.s3.send(new PutObjectCommand({ Bucket: this.bucket, Key: key, Body: body, ContentType: contentType }));
  }

  async move(from, to) {
    await this.s3.send(new CopyObjectCommand({ Bucket: this.bucket, CopySource: `${this.bucket}/${encodeURIComponent(from)}`, Key: to }));
    await this.delete(from);
  }

  async delete(key) {
    await this.s3.send(new DeleteObjectCommand({ Bucket: this.bucket, Key: key }));
  }

  async list(prefix) {
    const keys = [];
    let token;
    do {
      const r = await this.s3.send(new ListObjectsV2Command({ Bucket: this.bucket, Prefix: prefix, ContinuationToken: token }));
      for (const o of r.Contents || []) keys.push(o.Key);
      token = r.IsTruncated ? r.NextContinuationToken : undefined;
    } while (token);
    return keys;
  }
}

export class MemoryStore {
  constructor() {
    this.objects = new Map();
  }

  async uploadUrl(key, bytes) {
    return `memory://${key}?bytes=${bytes}`;
  }

  async size(key) {
    return this.objects.has(key) ? this.objects.get(key).length : null;
  }

  async get(key) {
    return this.objects.get(key) ?? null;
  }

  async put(key, body) {
    this.objects.set(key, Buffer.from(body));
  }

  async move(from, to) {
    this.objects.set(to, this.objects.get(from));
    this.objects.delete(from);
  }

  async delete(key) {
    this.objects.delete(key);
  }

  async list(prefix) {
    return [...this.objects.keys()].filter((k) => k.startsWith(prefix));
  }
}
