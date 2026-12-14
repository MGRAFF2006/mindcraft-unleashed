import { test } from "node:test";
import assert from "node:assert/strict";
import { decisionFromOpenAi, decisionToOpenAi, fromOpenAi, route, toOpenAi, validate, withoutImages, PROTOCOL } from "../src/protocol.js";

const req = {
  protocol: PROTOCOL,
  requestId: "r1",
  caller: { role: "task" },
  dataLog: { allowed: true },
  model: "m",
  params: { temperature: 0.2, maxTokens: 100, stream: false },
  input: {
    messages: [
      { role: "user", content: "look", screenshots: ["s0"] },
      { role: "assistant", toolCalls: [{ id: "c1", name: "mine", arguments: "{}" }] },
      { role: "tool", toolCallId: "c1", content: "ok" },
    ],
    tools: [{ name: "mine", description: "d", parameters: {} }],
  },
  screenshots: [{ id: "s0", mimeType: "image/png", sha256: "a".repeat(64), base64: "AA", messages: [0] }],
};

test("route parsing", () => {
  assert.deepEqual(route("/mindcraft/v1/brain"), { role: "brain", kind: null });
  assert.deepEqual(route("/mindcraft/v1/decision/chat_triage"), { role: "decision", kind: "chat_triage" });
  assert.equal(route("/mindcraft/v1/decision"), null);
  assert.equal(route("/v1/chat/completions"), null);
});

test("envelope validation", () => {
  assert.deepEqual(validate(req, { role: "task" }), []);
  assert.ok(validate(req, { role: "brain" }).length);
  assert.ok(validate({ ...req, dataLog: {} }, { role: "task" }).length);
});

test("withoutImages replaces base64 with file path", () => {
  const logged = withoutImages(req, (s) => `screenshots/${s.sha256}.png`);
  assert.equal(logged.screenshots[0].base64, undefined);
  assert.equal(logged.screenshots[0].file, `screenshots/${"a".repeat(64)}.png`);
});

test("decision OpenAI translation", () => {
  const d = {
    ...req,
    caller: { role: "decision" },
    decision: {
      kind: "chat_triage",
      state: "Steve: hi",
      screenshot: "s0",
      questions: {
        addressed: { type: "yesno", instructions: "for the bot?" },
        intent: { type: "choice", instructions: "what", options: { chat: "talk" } },
      },
    },
  };
  assert.deepEqual(validate(d, { role: "decision", kind: "chat_triage" }), []);
  assert.ok(validate(d, { role: "decision", kind: "goal_check" }).length);
  const o = decisionToOpenAi(d, "m");
  assert.match(o.messages[0].content[0].text, /"addressed" \(yes\/no\)/);
  assert.equal(o.messages[0].content[1].image_url.url, "data:image/png;base64,AA");
  const back = decisionFromOpenAi({ choices: [{ message: { content: 'sure: {"answers":{"addressed":{"probability":0.9}}}' } }] }, "r1");
  assert.equal(back.answers.addressed.probability, 0.9);
});

test("OpenAI chat translation", () => {
  const o = toOpenAi(req, "gpt");
  assert.equal(o.messages[0].content[1].image_url.url, "data:image/png;base64,AA");
  assert.equal(o.messages[1].tool_calls[0].function.name, "mine");
  assert.equal(o.messages[2].tool_call_id, "c1");
  assert.equal(o.tools[0].function.name, "mine");
  const back = fromOpenAi({ choices: [{ finish_reason: "tool_calls", message: { content: null, tool_calls: [{ id: "x", function: { name: "mine", arguments: "{}" } }] } }],
    usage: { prompt_tokens: 5, completion_tokens: 1, cost: 0.1 } }, "r1");
  assert.equal(back.finish, "tool_calls");
  assert.equal(back.output.toolCalls[0].name, "mine");
  assert.equal(back.usage.costUsd, 0.1);
});
