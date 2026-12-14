// mindcraft protocol <-> openai chat completions (pure, no io)

export const PROTOCOL = "mindcraft-unleashed/1";

export function route(pathname) {
  const d = /^\/mindcraft\/v1\/decision\/([A-Za-z0-9_-]+)\/?$/.exec(pathname);
  if (d) return { role: "decision", kind: d[1] };
  const m = /^\/mindcraft\/v1\/([A-Za-z0-9_-]+)\/?$/.exec(pathname);
  return m && m[1] !== "decision" ? { role: m[1], kind: null } : null;
}

const dataUrl = (s) => `data:${s.mimeType};base64,${s.base64}`;

export function toOpenAi(req, model) {
  const shots = new Map((req.screenshots ?? []).map((s) => [s.id, s]));
  const messages = req.input.messages.map((m) => {
    const out = { role: m.role };
    const images = (m.screenshots ?? []).map((id) => shots.get(id)).filter((s) => s?.base64);
    if (images.length) {
      out.content = [
        ...(m.content ? [{ type: "text", text: m.content }] : []),
        ...images.map((s) => ({ type: "image_url", image_url: { url: dataUrl(s) } })),
      ];
    } else if (m.content != null) out.content = m.content;
    if (m.name) out.name = m.name;
    if (m.toolCallId) out.tool_call_id = m.toolCallId;
    if (m.toolCalls) {
      out.tool_calls = m.toolCalls.map((c) => ({ id: c.id, type: "function", function: { name: c.name, arguments: c.arguments } }));
    }
    return out;
  });
  const body = { model, messages, temperature: req.params.temperature, max_tokens: req.params.maxTokens };
  if (req.params.reasoningEffort) body.reasoning_effort = req.params.reasoningEffort;
  if (req.input.tools?.length) {
    body.tools = req.input.tools.map((t) => ({ type: "function", function: { name: t.name, description: t.description, parameters: t.parameters } }));
  }
  return body;
}

export function fromOpenAi(res, requestId) {
  const choice = res.choices?.[0] ?? {};
  const msg = choice.message ?? {};
  const toolCalls = (msg.tool_calls ?? []).map((c) => ({ id: c.id, name: c.function.name, arguments: c.function.arguments }));
  const u = res.usage ?? {};
  return {
    requestId,
    output: {
      text: msg.content ?? "",
      ...(msg.reasoning_content || msg.reasoning ? { reasoning: msg.reasoning_content || msg.reasoning } : {}),
      ...(toolCalls.length ? { toolCalls } : {}),
    },
    finish: choice.finish_reason === "tool_calls" ? "tool_calls" : choice.finish_reason === "length" ? "length" : "stop",
    usage: {
      promptTokens: u.prompt_tokens ?? 0,
      completionTokens: u.completion_tokens ?? 0,
      cachedTokens: u.prompt_tokens_details?.cached_tokens ?? 0,
      reasoningTokens: u.completion_tokens_details?.reasoning_tokens ?? 0,
      ...(typeof u.cost === "number" ? { costUsd: u.cost } : {}),
    },
  };
}

export function validate(req, { role, kind }) {
  const problems = [];
  if (!req || typeof req !== "object") return ["body is not a JSON object"];
  if (req.protocol !== PROTOCOL) problems.push(`protocol must be ${PROTOCOL}`);
  if (req.caller?.role !== role) problems.push("caller.role does not match the route");
  if (typeof req.dataLog?.allowed !== "boolean") problems.push("dataLog.allowed must be true or false");
  if (req.screenshots != null && !Array.isArray(req.screenshots)) problems.push("screenshots must be an array");
  if (role === "decision") {
    if (req.decision?.kind !== kind) problems.push("decision.kind does not match the route");
    if (!req.decision?.questions || typeof req.decision.questions !== "object") problems.push("decision.questions must be an object");
  } else if (!Array.isArray(req.input?.messages)) problems.push("input.messages must be an array");
  return problems;
}

export function decisionToOpenAi(req, model) {
  const lines = Object.entries(req.decision.questions).map(([id, q]) => {
    if (q.type === "yesno") return `- "${id}" (yes/no): ${q.instructions}${q.ifYes ? ` Yes when: ${q.ifYes}.` : ""}${q.ifNo ? ` No when: ${q.ifNo}.` : ""} Answer {"probability": <0..1 that yes>}.`;
    if (q.type === "choice") return `- "${id}" (choice): ${q.instructions} Options: ${Object.entries(q.options).map(([k, v]) => `"${k}" = ${v}`).join("; ")}. Answer {"choice": "<option>", "confidence": <0..1>}.`;
    return `- "${id}" (score): ${q.instructions} Levels, lowest first: ${q.levels.map((l, i) => `${i} = ${l}`).join("; ")}. Answer {"score": <0..${q.levels.length - 1}>, "confidence": <0..1>}.`;
  });
  const state = typeof req.decision.state === "string" ? req.decision.state : JSON.stringify(req.decision.state);
  const shot = (req.screenshots ?? []).find((s) => s.id === req.decision.screenshot && s.base64);
  const text = `Decision "${req.decision.kind}" for a Minecraft bot.\n\nState:\n${state}\n\nQuestions:\n${lines.join("\n")}\n\n` +
    `Reply with only a JSON object {"answers": {"<id>": <answer>, ...}}.`;
  return {
    model, temperature: 0, max_tokens: 400,
    messages: [{ role: "user", content: shot ? [{ type: "text", text }, { type: "image_url", image_url: { url: dataUrl(shot) } }] : text }],
  };
}

export function decisionFromOpenAi(res, requestId) {
  const content = res.choices?.[0]?.message?.content ?? "";
  const json = content.slice(content.indexOf("{"), content.lastIndexOf("}") + 1);
  const parsed = JSON.parse(json || "{}");
  const u = res.usage ?? {};
  return { requestId, answers: parsed.answers ?? {}, model: res.model, usage: { promptTokens: u.prompt_tokens ?? 0, ...(typeof u.cost === "number" ? { costUsd: u.cost } : {}) } };
}

export function withoutImages(req, file) {
  return { ...req, screenshots: (req.screenshots ?? []).map(({ base64, ...s }) => ({ ...s, file: file(s) })) };
}

export const extOf = (mimeType) => (mimeType === "image/png" ? "png" : "jpg");

export const sse = (event, data) => `event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
