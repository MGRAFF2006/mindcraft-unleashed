"use strict";

const cfg = {
  bot: null,
  mode: "simple",
  schema: null,
  view: null,
  settings: null,
  edits: new Map(),
  secrets: new Map(),
  detach: new Set(),
  secretScope: "bot",
  profileName: null,
  profile: null,
  profileOrig: null,
  memory: null,
  rawText: null,
  focus: null,
  filter: "",
};
let cfgEnv = null;

const SIMPLE_CLOUD = ["andy", "openrouter", "openai", "claude", "gemini", "groq", "deepseek", "mistral", "xai"];
const SIMPLE_LOCAL = ["ollama", "lmstudio"];
const SIMPLE_ACP = ["claude-code", "codex", "antigravity"];
const andyAuth = { data: null, loading: false, url: null, error: null };

async function loadAndyAuth(refresh, baseUrl) {
  const target = (baseUrl || "").trim();
  if (andyAuth.loading && !refresh && andyAuth.url === target) return;
  andyAuth.loading = true;
  andyAuth.url = target;
  andyAuth.error = null;
  try {
    const q = new URLSearchParams();
    if (target) q.set("baseUrl", target);
    if (refresh) q.set("refresh", "1");
    andyAuth.data = await api("GET", "andy/auth" + (q.toString() ? "?" + q.toString() : ""));
  } catch (e) {
    andyAuth.error = e.message;
  } finally {
    andyAuth.loading = false;
    draw();
  }
}

window.refreshAndyAuth = () => loadAndyAuth(true, andyAuth.url || "");
const ROLE_NAMES = { llm: "Brain", taskLlm: "Task", rpLlm: "Chat" };
const REPLY_LABELS = {
  nearby: "Talk to close players, type to far ones",
  mirror: "Answer the way they spoke",
  voice: "Always talk",
  chat: "Always type",
  both: "Talk and type",
};

const fieldOf = (path) => (cfg.view && cfg.view.fields[path]) || {};
const schemaOf = (path) => cfg.schemaFields[path] || null;
const same = (a, b) => JSON.stringify(a === undefined ? null : a) === JSON.stringify(b === undefined ? null : b);

function inheriting(role) {
  if (cfg.edits.has(role)) return cfg.edits.get(role) === null;
  return !!(cfg.view && cfg.view.inherit[role]);
}

function val(path) {
  if (cfg.edits.has(path)) return cfg.edits.get(path);
  const role = path.split(".")[0];
  if (ROLE_NAMES[role] && role !== "llm" && inheriting(role)) return val("llm" + path.slice(role.length));
  const f = fieldOf(path);
  return f.value === undefined ? (schemaOf(path) || {}).default : f.value;
}

function setVal(path, v, redraw) {
  const role = path.split(".")[0];
  if (ROLE_NAMES[role] && role !== "llm" && inheriting(role) && path !== role) setOwn(role, true);
  if (path in cfg.view.fields && same(v, fieldOf(path).value) && !(ROLE_NAMES[role] && role !== "llm" && cfg.edits.has(role))) {
    cfg.edits.delete(path);
  } else {
    cfg.edits.set(path, v);
  }
  changed(redraw);
}

function setOwn(role, own) {
  for (const k of [...cfg.edits.keys()]) {
    if (k.startsWith(role + ".")) cfg.edits.delete(k);
  }
  for (const k of [...cfg.secrets.keys()]) {
    if (k.startsWith(role + ".")) cfg.secrets.delete(k);
  }
  cfg.edits.delete(role);
  if (own === !cfg.view.inherit[role]) return;
  cfg.edits.set(role, own ? true : null);
}

function setSecret(path, v) {
  if (v === undefined) cfg.secrets.delete(path);
  else cfg.secrets.set(path, v);
  changed();
}

const profileDirty = () => !!cfg.profile && !same(cfg.profile, cfg.profileOrig);
const memoryDirty = () => cfg.settings && cfg.memory !== null && cfg.memory !== cfg.settings.memory;
const envDirty = () => !!cfgEnv && Object.keys(cfgEnv.changes()).length > 0;
const rawDirty = () => cfg.rawText !== null && cfg.view && cfg.rawText !== JSON.stringify(cfg.view.raw, null, 2);
const secretsOut = () => Object.fromEntries([...cfg.secrets].filter(([, v]) => v === null || v.length > 0));

function dirtyCount() {
  return cfg.edits.size + Object.keys(secretsOut()).length + cfg.detach.size + (profileDirty() ? 1 : 0) + (memoryDirty() ? 1 : 0) + (envDirty() ? 1 : 0) + (rawDirty() ? 1 : 0);
}

function changed(redraw) {
  const n = dirtyCount();
  $("cfg-save").disabled = n === 0;
  $("cfg-revert").disabled = n === 0;
  const st = $("cfg-state");
  st.textContent = n ? n + " unsaved change" + (n === 1 ? "" : "s") : (cfg.view && cfg.view.running ? "running - saved changes need a restart" : "saved");
  st.classList.toggle("dirty", n > 0);
  if (redraw) draw();
}

async function loadSchema() {
  if (cfg.schema) return;
  cfg.schema = await api("GET", "schema");
  document.body.append(el("datalist", { id: "providers-list" }, ...cfg.schema.providers.map((p) => el("option", { value: p.id, label: p.label }))));
  cfg.schemaFields = {};
  for (const s of cfg.schema.sections) for (const f of s.fields) cfg.schemaFields[f.path] = f;
  cfg.providers = Object.fromEntries(cfg.schema.providers.map((p) => [p.id, p]));
}

async function loadBot(name, keepDraft) {
  if (!name) return;
  try {
    await loadSchema();
    const [view, settings] = await Promise.all([api("GET", "bots/" + encodeURIComponent(name) + "/config"), api("GET", "bots/" + encodeURIComponent(name) + "/settings")]);
    cfg.bot = name;
    cfg.view = view;
    cfg.settings = settings;
    if (!keepDraft) {
      cfg.edits.clear();
      cfg.secrets.clear();
      cfg.detach.clear();
      cfg.memory = null;
      cfg.rawText = null;
      cfg.profileName = view.profile || "default";
    }
    cfgEnv = new EnvEditor(el("div"), () => changed());
    cfgEnv.load(settings.env || []);
    await loadProfile(cfg.profileName);
    draw();
    changed();
  } catch (e) {
    $("cfg-body").replaceChildren(el("div", { class: "note error", text: "Could not load " + name + ": " + e.message }));
  }
}

async function loadProfile(name) {
  try {
    const p = await api("GET", "bots/" + encodeURIComponent(cfg.bot) + "/profile?name=" + encodeURIComponent(name));
    delete p.file;
    delete p.missing;
    cfg.profileName = name;
    cfg.profileOrig = JSON.parse(JSON.stringify(p));
    cfg.profile = p;
  } catch (e) {
    cfg.profile = null;
    cfg.profileOrig = null;
  }
}

async function save() {
  if (!cfg.bot || !dirtyCount()) return;
  const name = cfg.bot;
  const base = "bots/" + encodeURIComponent(name);
  const btn = $("cfg-save");
  btn.disabled = true;
  try {
    let restart = false;
    if (rawDirty()) {
      if (cfg.edits.size || Object.keys(secretsOut()).length) {
        throw new Error("save the raw file on its own: revert the other changes, or the raw edit");
      }
      let raw;
      try {
        raw = JSON.parse(cfg.rawText);
      } catch (e) {
        throw new Error("the raw file is not valid JSON: " + e.message);
      }
      restart = (await api("POST", base + "/config", { raw })).restart;
    } else if (cfg.edits.size || Object.keys(secretsOut()).length || cfg.detach.size) {
      const r = await api("POST", base + "/config", {
        set: Object.fromEntries(cfg.edits),
        secrets: secretsOut(),
        detach: [...cfg.detach],
        secretScope: cfg.secretScope,
      });
      restart = r.restart;
    }
    if (profileDirty()) await api("POST", base + "/profile?name=" + encodeURIComponent(cfg.profileName), cfg.profile);
    const body = {};
    if (memoryDirty()) body.memory = cfg.memory;
    if (envDirty()) body.env = cfgEnv.changes();
    if (Object.keys(body).length) await api("POST", base + "/settings", body);
    const running = cfg.view && cfg.view.running;
    await loadBot(name);
    loadChecks();
    refresh();
    if (running) {
      const t = el(
        "div",
        { class: "toast" },
        "Saved. " + name + " is running; restart it to use the changes. ",
        el("button", {
          class: "btn mini primary",
          type: "button",
          text: "Restart now",
          onclick: () => {
            t.remove();
            startJob("POST", base + "/restart");
          },
        }),
      );
      $("toasts").append(t);
      setTimeout(() => t.remove(), 12000);
    } else {
      toast("Saved " + name + "'s settings" + (restart ? "; restart to apply" : "") + ".");
    }
  } catch (e) {
    toast(e.message, true);
    changed();
  }
}

function sw(on, onChange, disabled) {
  const b = el("button", { type: "button", class: "sw" + (on ? " on" : ""), role: "switch", "aria-checked": String(!!on), disabled: disabled || null });
  b.addEventListener("click", () => onChange(!on));
  return b;
}

function toggle(path, label, hint) {
  const on = !!val(path);
  const wrap = el("label", { class: "tg" });
  const b = sw(on, (v) => setVal(path, v, true));
  wrap.append(b, el("span", {}, label, hint ? el("small", { text: hint }) : null));
  return wrap;
}

function input(path, opts) {
  opts = opts || {};
  const f = schemaOf(path) || { type: "text" };
  const v = val(path);
  const mark = (node) => {
    node.classList.toggle("dirty", cfg.edits.has(path));
    return node;
  };
  if (f.type === "bool") return sw(!!v, (x) => setVal(path, x, true), opts.disabled);
  if (f.type === "secret") return secretInput(path, opts);
  if (f.type === "choice" && !f.open) {
    const s = el("select", { disabled: opts.disabled || null, "aria-label": f.label });
    const choices = f.choices.includes(v) || v === null || v === undefined ? f.choices : [v, ...f.choices];
    for (const c of choices) {
      s.append(el("option", { value: c, text: (opts.labels && opts.labels[c]) || c || "(provider default)" }));
    }
    s.value = v === null || v === undefined ? "" : v;
    s.addEventListener("change", () => {
      setVal(path, s.value, opts.redraw);
      mark(s);
    });
    return mark(s);
  }
  if (f.type === "json") {
    const t = el("textarea", { rows: opts.rows || 4, spellcheck: "false", disabled: opts.disabled || null, "aria-label": f.label });
    t.value = v === null || v === undefined ? "" : JSON.stringify(v, null, 2);
    t.addEventListener("input", () => {
      const txt = t.value.trim();
      if (!txt) {
        t.classList.remove("bad");
        setVal(path, null);
        return;
      }
      try {
        setVal(path, JSON.parse(txt));
        t.classList.remove("bad");
      } catch (e) {
        t.classList.add("bad");
      }
      mark(t);
    });
    return mark(t);
  }
  const numeric = f.type === "int" || f.type === "number";
  const i = el("input", {
    type: numeric ? "number" : "text",
    spellcheck: "false",
    autocomplete: "off",
    "aria-label": f.label,
    min: f.min === undefined ? null : f.min,
    max: f.max === undefined ? null : f.max,
    step: f.type === "int" ? 1 : "any",
    placeholder: opts.placeholder || (f.default !== null && f.default !== undefined && f.default !== "" ? String(f.default) + " (default)" : ""),
    list: opts.list || null,
    disabled: opts.disabled || null,
  });
  i.value = v === null || v === undefined ? "" : f.type === "names" ? (v || []).join(", ") : String(v);
  i.addEventListener("input", () => {
    const t = i.value.trim();
    let out;
    if (f.type === "names") {
      out = t ? t.split(/[\s,]+/).filter(Boolean) : [];
    } else if (numeric) {
      if (!t) {
        out = null;
      } else {
        const n = f.type === "int" ? Number.parseInt(t, 10) : Number.parseFloat(t);
        if (!Number.isFinite(n)) {
          i.classList.add("bad");
          return;
        }
        out = n;
      }
      const bad = out !== null && ((f.min !== undefined && out < f.min) || (f.max !== undefined && out > f.max));
      i.classList.toggle("bad", bad);
    } else {
      out = t === "" && f.default === null ? null : t;
    }
    setVal(path, out, opts.redraw);
    mark(i);
  });
  return mark(i);
}

function secretInput(path, opts) {
  const f = fieldOf(path);
  const pending = cfg.secrets.get(path);
  const box = el("div", { class: "inline-row" });
  if (pending !== undefined && pending !== null) {
    const i = el("input", {
      type: "password",
      value: pending,
      autocomplete: "off",
      spellcheck: "false",
      placeholder: "paste the key",
      "aria-label": (schemaOf(path) || {}).label,
    });
    i.addEventListener("input", () => {
      cfg.secrets.set(path, i.value.trim());
      changed();
    });
    const show = el("button", { type: "button", class: "btn mini ghost", text: "show" });
    show.addEventListener("click", () => {
      i.type = i.type === "password" ? "text" : "password";
      show.textContent = i.type === "password" ? "show" : "hide";
    });
    box.append(i, show, el("button", {
      type: "button",
      class: "btn mini ghost",
      text: "cancel",
      onclick: () => {
        setSecret(path, undefined);
        draw();
      },
    }));
    setTimeout(() => i.focus(), 0);
    return box;
  }
  const status = cfg.detach.has(path) ? el("span", { class: "tag amber", text: "removed (" + (f.env || "key") + " belongs to another provider)" })
    : pending === null ? el("span", { class: "tag amber", text: "will be cleared" })
    : f.set ? el("span", { class: "badge ok plain", text: f.from && f.from !== "bot" ? "set (" + f.from + ")" : "set" })
    : el("span", { class: "badge stopped plain", text: "not set" });
  box.append(status);
  if (!opts.disabled) {
    box.append(el("button", {
      type: "button",
      class: "btn mini" + (f.set ? "" : " primary"),
      text: f.set ? "replace" : "add key",
      onclick: () => {
        cfg.secrets.set(path, "");
        draw();
      },
    }));
    if (f.set && pending !== null) {
      box.append(el("button", {
        type: "button",
        class: "btn mini danger",
        text: "clear",
        onclick: () => {
          setSecret(path, null);
          draw();
        },
      }));
    }
    if (pending === null) {
      box.append(el("button", {
        type: "button",
        class: "btn mini ghost",
        text: "undo",
        onclick: () => {
          setSecret(path, undefined);
          draw();
        },
      }));
    }
  }
  return box;
}

function field(path, label, hint, opts) {
  const f = schemaOf(path) || {};
  return el("div", { class: "f" + (opts && opts.full ? " full" : "") },
    el("div", { class: "fl" }, label || f.label, opts && opts.tag ? opts.tag : null),
    input(path, opts), hint === false ? null : (hint || f.help) ? el("div", { class: "fh", text: hint || f.help }) : null);
}

function card(id, title, accent, lead, ...body) {
  return el("div", { class: "card cfg-card", dataset: { card: id } },
    el("div", { class: "card-head accent-" + accent }, el("h2", { text: title }), ...(Array.isArray(lead) ? lead : [])),
    el("div", { class: "card-body" }, typeof lead === "string" && lead ? el("p", { class: "lead", text: lead }) : null, ...body));
}

const checksFor = (prefix) => ((cfg.view && cfg.view.checks) || []).filter((c) => c.id === prefix || c.id.startsWith(prefix + ":"));

function noteFor(c) {
  const btn = checkAction(c, cfg.bot);
  return el("div", { class: "note " + (c.level === "info" ? "" : c.level) },
    el("div", {}, el("b", { text: c.title })), c.detail ? el("div", { class: "muted", text: c.detail }) : null,
    c.fix && c.level !== "ok" ? el("div", {}, /^(npm|https?:)/.test(c.fix) ? el("code", { text: c.fix }) : c.fix) : null,
    btn ? el("div", { class: "row" }, btn) : null);
}

const modelLists = {};
let openComboCloser = null;

document.addEventListener("mousedown", (ev) => {
  if (openComboCloser && !ev.target.closest(".mcombo")) openComboCloser();
});

function modelKey(role) {
  return (val(role + ".provider") || "") + "|" + (val(role + ".baseUrl") || "");
}

function modelState(role) {
  const key = modelKey(role);
  const st = modelLists[role];
  return st && st.key === key ? st : null;
}

async function listModels(role, opts) {
  opts = opts || {};
  const key = modelKey(role);
  const existing = modelLists[role];
  if (existing && existing.key === key && existing.loading) return existing.promise;
  const q = "?role=" + role + "&provider=" + encodeURIComponent(val(role + ".provider") || "") + "&baseUrl=" + encodeURIComponent(val(role + ".baseUrl") || "");
  const st = { key, models: (existing && existing.key === key && existing.models) || [], loading: true, error: null, loaded: false };
  const p = (async () => {
    try {
      const r = await api("GET", "bots/" + encodeURIComponent(cfg.bot) + "/models" + q);
      st.models = r.models || [];
      st.loaded = true;
      if (!st.models.length && !opts.silent) toast("This provider lists no models; type a custom model id.");
    } catch (e) {
      st.error = e.message;
      if (!opts.silent) toast(e.message, true);
    } finally {
      st.loading = false;
      if (modelLists[role] === st && opts.onDone) opts.onDone(st);
    }
    return st;
  })();
  st.promise = p;
  modelLists[role] = st;
  return p;
}

function highlightMatch(text, terms) {
  if (!terms.length) return [text];
  const lower = text.toLowerCase();
  const spans = [];
  for (const t of terms) {
    let idx = lower.indexOf(t);
    while (idx !== -1) {
      spans.push([idx, idx + t.length]);
      idx = lower.indexOf(t, idx + t.length);
    }
  }
  if (!spans.length) return [text];
  spans.sort((a, b) => a[0] - b[0]);
  const merged = [];
  for (const s of spans) {
    if (!merged.length || s[0] > merged[merged.length - 1][1]) merged.push(s.slice());
    else merged[merged.length - 1][1] = Math.max(merged[merged.length - 1][1], s[1]);
  }
  const nodes = [];
  let pos = 0;
  for (const [start, end] of merged) {
    if (start > pos) nodes.push(text.slice(pos, start));
    nodes.push(el("mark", { text: text.slice(start, end) }));
    pos = end;
  }
  if (pos < text.length) nodes.push(text.slice(pos));
  return nodes;
}

const agentState = {};

async function loadAgent(role, refresh) {
  const provider = val(role + ".provider");
  const st = agentState[role] = { provider, loading: true };
  draw();
  const base = "bots/" + encodeURIComponent(cfg.bot);
  try {
    st.status = await api("GET", base + "/agent?role=" + role + "&provider=" + encodeURIComponent(provider));
    if (st.status.installed && st.status.signedIn !== false) {
      st.answer = await api("GET", base + "/models?role=" + role + "&provider=" + encodeURIComponent(provider) + (refresh ? "&refresh=1" : ""));
    }
  } catch (e) {
    st.error = e.message;
  } finally {
    st.loading = false;
    if (agentState[role] === st) draw();
  }
}

function agentSetup(role, p) {
  let st = agentState[role];
  if (!st || st.provider !== val(role + ".provider")) {
    setTimeout(() => loadAgent(role), 0);
    st = { loading: true };
  }
  const s = st.status || {};
  const a = st.answer;
  const step = (state, title, detail, ...extra) => el(
    "li",
    { class: state },
    el("span", { class: "ic", text: { ok: "✓", bad: "✕", wait: "...", unknown: "?" }[state] }),
    el("div", { class: "grow" }, el("div", { class: "st", text: title }), detail ? el("div", { class: "fh", text: detail }) : null, ...extra),
  );
  const steps = [];

  if (st.loading && !st.status) {
    steps.push(step("wait", "Checking the agent...", null));
  } else if (s.installed) {
    steps.push(step("ok", "Installed", s.path));
  } else {
    const btn = p && p.install ? el("button", {
      type: "button",
      class: "btn mini primary",
      text: "Install",
      onclick: async () => {
        const job = await installAgent(p);
        if (job) {
          track(job.id, (j) => {
            if (j.state !== "running") loadAgent(role, true);
          });
        }
      },
    }) : null;
    steps.push(step("bad", "Not installed", s.error || (p && p.install && p.install.startsWith("npm ") ? p.install : "Google's build from the ACP registry"), btn ? el("div", { class: "row" }, btn) : null));
  }

  if (s.installed) {
    const key = !!fieldOf(role + ".apiKey").set || !!cfg.secrets.get(role + ".apiKey");
    const methods = (a && a.authMethods && a.authMethods.length ? a.authMethods.map((m) => m.id) : (p && p.authMethods) || []);
    const signedOut = s.signedIn === false || (a && a.signIn);
    const signedIn = s.signedIn === true || (a && a.ok);
    const method = val(role + ".acpAuthMethod") || "";
    const methodSel = methods.length ? el("select", { "aria-label": "Sign-in method" }, el("option", { value: "", text: key ? "API key" : "its saved login" }),
      ...methods.map((m) => {
        const x = a && a.authMethods && a.authMethods.find((y) => y.id === m);
        return el("option", { value: m, text: x ? x.name : m });
      })) : null;
    if (methodSel) {
      methodSel.value = method;
      methodSel.addEventListener("change", () => setVal(role + ".acpAuthMethod", methodSel.value, true));
    }
    const signIn = el("button", {
      type: "button",
      class: "btn mini " + (signedOut ? "primary" : "ghost"),
      text: signedIn ? "Sign in again" : "Sign in",
      onclick: async () => {
        // save the auth method so the bot uses it next start too
        const m = method || (p && p.id !== "claude-code" ? methods.find((x) => !/api[-_]?key/.test(x)) : "") || "";
        if (m && m !== method) setVal(role + ".acpAuthMethod", m);
        const job = await agentSignIn(cfg.bot, role, val(role + ".provider"), m || undefined);
        if (job) {
          track(job.id, (j) => {
            if (j.state !== "running") loadAgent(role, true);
          });
        }
      },
    });
    const detail = signedIn ? (key ? "with the API key" : "its saved login works") : (p && p.auth) || "";
    steps.push(step(signedIn ? "ok" : signedOut ? (key ? "ok" : "bad") : (st.loading ? "wait" : "unknown"),
      signedIn ? "Signed in" : signedOut ? (key ? "Uses the API key" : "Not signed in") : st.loading ? "Checking the sign-in..." : "Sign-in not checked yet",
      detail, el("div", { class: "row wrap" }, methodSel, signIn)));
  }

  if (s.installed && a && a.ok) {
    const model = val(role + ".model") || "";
    const offered = (a.models || []).map((m) => m.value);
    const strip = (m) => offered.includes(m) ? m : offered.includes(m.split("/").pop()) ? m.split("/").pop() : null;
    const usable = model ? strip(model) : "";
    const modelSel = el("select", { "aria-label": "Model" }, el("option", { value: "", text: "its default" + (a.currentModel ? " (" + a.currentModel + ")" : "") }),
      ...(a.models || []).map((m) => el("option", { value: m.value, text: m.name + (m.name !== m.value ? " - " + m.value : "") + (m.description ? " - " + m.description : "") })));
    if (model && usable === null) modelSel.append(el("option", { value: model, text: model + " (not offered)" }));
    modelSel.value = usable === null ? model : usable;
    const effortsFor = (m) => (a.modelEfforts && a.modelEfforts[m || a.currentModel]) || [];
    const effort = val(role + ".reasoningEffort") || "";
    const efforts = effortsFor(modelSel.value);
    const effortSel = el("select", { "aria-label": "Reasoning effort", disabled: efforts.length ? null : "" },
      el("option", { value: "", text: efforts.length ? "its default" : "this model has no effort choice" }), ...efforts.map((e) => el("option", { value: e, text: e })));
    if (effort && !efforts.includes(effort)) effortSel.append(el("option", { value: effort, text: effort + " (not offered)" }));
    effortSel.value = effort;
    modelSel.addEventListener("change", () => {
      setVal(role + ".model", modelSel.value);
      if (effort && !effortsFor(modelSel.value).includes(effort)) setVal(role + ".reasoningEffort", "");
      draw();
    });
    effortSel.addEventListener("change", () => setVal(role + ".reasoningEffort", effortSel.value, true));
    const wrong = [
      model && usable === null ? "the model '" + model + "' is not one it offers" : null,
      effort && !efforts.includes(effort) ? "the effort '" + effort + "' is not offered for " + (modelSel.value || a.currentModel) : null,
    ].filter(Boolean);
    const again = el("button", { type: "button", class: "btn mini ghost", text: "check again", onclick: () => loadAgent(role, true) });
    steps.push(step(wrong.length ? "bad" : "ok", "Model", (a.models || []).length + " offered by " + ((a.agent && (a.agent.title || a.agent.name)) || "the agent"),
      el("div", { class: "fgrid" },
        el("div", { class: "f" }, el("div", { class: "fl", text: "Model" }), modelSel),
        el("div", { class: "f" }, el("div", { class: "fl", text: "Reasoning effort" }), effortSel)),
      wrong.length ? el("div", { class: "fe", text: "Fix: " + wrong.join("; ") + ". Pick one above." }) : null,
      el("div", { class: "row" }, again)));
  } else if (s.installed && a && !a.ok && !a.signIn) {
    steps.push(step("bad", "Could not ask the agent", a.error, el("div", { class: "row" }, el("button", { type: "button", class: "btn mini", text: "try again", onclick: () => loadAgent(role, true) }))));
  } else if (s.installed && !st.loading) {
    steps.push(step("unknown", "Model", "sign in first; then its models and efforts show here"));
  }
  if (st.error && s.installed) steps.push(step("bad", "Problem", st.error));
  return [el("ol", { class: "agent-steps" }, ...steps)];
}

async function installAgent(p) {
  const npm = (p.install || "").startsWith("npm ");
  const prompt = npm
    ? "Runs `" + p.install + "` on this machine as a global npm install."
    : "Downloads Google's build from the ACP registry (verified by sha256) into the package agents/ folder.";
  if (!await confirmDialog("Install " + p.label + "?", prompt, "Install")) return null;
  const job = await startJob("POST", "install", { provider: p.id });
  if (job) openJob(job.id);
  return job;
}

function providerKind(id) {
  const p = cfg.providers[id];
  if (!p) return "custom";
  if (p.kind === "acp") return "acp";
  if (p.local) return "local";
  if (p.kind === "replay") return "replay";
  return "cloud";
}

function pickProvider(role, id) {
  const kind = providerKind(id);
  setVal(role + ".provider", id);
  if (val(role + ".baseUrl")) setVal(role + ".baseUrl", "");
  if (kind === "acp") {
    setVal(role + ".nativeToolCalls", !!val(role + ".acpExposeTools"));
    // reset model when switching acp provider so it uses that agent's default
    if (providerKind(fieldOf(role + ".provider").value) !== "acp" || fieldOf(role + ".provider").value !== id) {
      setVal(role + ".model", "");
    }
    if (id === "antigravity" && !val(role + ".acpAuthMethod")) setVal(role + ".acpAuthMethod", "oauth-personal");
    // detach an api key from another provider so it doesn't mess with agent sign-in
    const key = fieldOf(role + ".apiKey");
    if (key.set && key.env && key.env !== (cfg.providers[id] || {}).keyEnv) cfg.detach.add(role + ".apiKey");
    delete agentState[role];
  } else {
    if (id === "andy") {
      const prev = fieldOf(role + ".provider").value;
      const curModel = val(role + ".model") || "";
      if (prev !== "andy" && (!curModel || curModel === "openai/gpt-6-luna" || curModel === "llama3")) {
        setVal(role + ".model", "auto/mindcraft");
      }
      const key = fieldOf(role + ".apiKey");
      if (key.set && key.env && key.env !== "ANDY_API_KEY") cfg.detach.add(role + ".apiKey");
      else cfg.detach.delete(role + ".apiKey");
    } else {
      cfg.detach.delete(role + ".apiKey");
    }
    if (val(role + ".nativeToolCalls") === false && providerKind(fieldOf(role + ".provider").value) === "acp") {
      setVal(role + ".nativeToolCalls", true);
    }
  }
  draw();
}

function modelCard(role) {
  const provider = val(role + ".provider") || "";
  const p = cfg.providers[provider];
  const kind = providerKind(provider);
  const opt = (id) => {
    const x = cfg.providers[id];
    const sub = x.kind === "acp" ? x.acpCommand.split(" ")[0] : x.local ? "on this computer" : x.id === "andy" ? "Mindcraft CE OAuth" : "API key";
    const head = x.id === "andy"
      ? el("span", { class: "opt-top" }, el("span", { text: x.label }), el("span", { class: "opt-pill", text: "Primary" }))
      : x.label.replace(/ \(ACP\)$/, "");
    const b = el("button", { type: "button", class: "opt" + (provider === id ? " on" : "") }, head,
      el("small", { text: sub }));
    b.addEventListener("click", () => pickProvider(role, id));
    return b;
  };
  const others = cfg.schema.providers.filter((x) => ![...SIMPLE_CLOUD, ...SIMPLE_LOCAL, ...SIMPLE_ACP].includes(x.id) && x.kind !== "replay");
  const more = el("select", { "aria-label": "Other provider" }, el("option", { value: "", text: "Other providers..." }),
    ...others.map((x) => el("option", { value: x.id, text: x.label })));
  if (others.some((x) => x.id === provider)) more.value = provider;
  more.addEventListener("change", () => more.value && pickProvider(role, more.value));

  const picker = el("div", { class: "pick" },
    el("div", { class: "pick-group", text: "Cloud" }), ...SIMPLE_CLOUD.map(opt),
    el("div", { class: "pick-group", text: "On this computer" }), ...SIMPLE_LOCAL.map(opt),
    el("div", { class: "pick-group", text: "Agent (uses your Claude / ChatGPT / Google sign-in)" }), ...SIMPLE_ACP.map(opt),
    el("div", { class: "pick-group", text: "More" }), more);

  const parts = [picker];
  // checks show the saved config, hide them once provider settings get edited
  const fresh = !["provider", "baseUrl", "acpCommand"].some((k) => cfg.edits.has(role + "." + k));
  const checksHere = (id) => fresh ? checksFor(role).filter((c) => !id || c.id === role + ":" + id) : [];
  const mc = checksHere().filter((c) => c.level !== "ok" && c.level !== "info");
  if (!fresh) parts.push(el("div", { class: "note", text: "Save to check this setup (keys, the agent CLI, whether the runtime answers)." }));
  if (kind === "acp") {
    parts.push(...agentSetup(role, p));
    parts.push(el("div", { class: "toggles" },
      toggleAcp(role, "acpExposeTools", "Give the agent the bot's tools", "acts in the game directly (needs the dashboard API)"),
      toggle(role + ".acpAutoApprove", "Let it use its own tools", "files and terminal in its sandbox folder")));
    if (val(role + ".acpAutoApprove")) parts.push(el("div", { class: "note warn", text: "The agent may then read and write files and run commands in its working folder on this computer." }));
    parts.push(el("details", {}, el("summary", { text: "Agent command and key" }),
      el("div", { class: "fgrid" }, field(role + ".acpCommand", "Command", "blank runs " + ((p && p.acpCommand) || "the agent")), field(role + ".apiKey", "API key", "optional; else its own sign-in" + (p && p.keyEnv ? " (passed as " + p.keyEnv + ")" : "")))));
  } else if (kind === "local" || kind === "custom") {
    parts.push(el("div", { class: "fgrid" },
      field(role + ".baseUrl", "Address", kind === "custom" ? "an OpenAI-compatible endpoint, ending in /v1" : "blank uses " + (p ? p.baseUrl : "the default"), { placeholder: p && p.baseUrl ? p.baseUrl : "http://host:port/v1" }),
      modelField(role)));
    const up = checksHere("up")[0];
    if (up) parts.push(up.level === "ok" ? el("div", { class: "note ok", text: up.title }) : noteFor(up));
  } else if (provider === "andy") {
    const baseUrl = (val(role + ".baseUrl") || "").trim();
    if (!andyAuth.loading && (andyAuth.data === null || andyAuth.url !== baseUrl)) loadAndyAuth(false, baseUrl);
    const st = andyAuth.data;
    if (st && st.signedIn) {
      const who = st.username || st.email || st.accountId || "your Mindcraft CE account";
      const tier = st.tier ? " (" + st.tier + ")" : "";
      const refreshBtn = el("button", { type: "button", class: "btn mini ghost", text: "Refresh", onclick: () => loadAndyAuth(true, baseUrl) });
      const signOutBtn = el("button", {
        type: "button",
        class: "btn mini ghost",
        text: "Sign out",
        onclick: async () => {
          try {
            andyAuth.data = await api("POST", "andy/logout", baseUrl ? { baseUrl } : {});
            toast("Signed out of Andy API.");
            loadChecks();
            refresh();
            draw();
          } catch (e) {
            toast(e.message, true);
          }
        },
      });
      parts.push(el("div", { class: "note ok flex-row" },
        el("span", { class: "grow", text: "Signed in to Andy API as " + who + tier + "." }),
        refreshBtn, signOutBtn));
    } else {
      const signInBtn = el("button", {
        type: "button",
        class: "btn mini primary",
        text: "Sign in with Mindcraft CE",
        onclick: () => openAndyLogin(baseUrl || undefined),
      });
      parts.push(el("div", { class: "note flex-row" },
        el("span", { class: "grow", text: "Sign in with your Mindcraft CE account (OAuth) for account limits and bonuses. Anonymous requests also work with lower limits." }),
        signInBtn));
    }
    if (andyAuth.error) parts.push(el("div", { class: "note error", text: "Andy account status: " + andyAuth.error }));
    parts.push(el("div", { class: "fgrid" }, modelField(role, "auto/mindcraft", { full: true })));
    parts.push(el("div", { class: "toggles wide" },
      toggle(role + ".dataLogAllowed", "Allow Andy request logging (0.25x sharing bonus)", "Signed in: lets Andy log requests for the 0.25x usage bonus. Anonymous requests are always kept.")));
    parts.push(el("details", {}, el("summary", { text: "Optional API key and custom Andy URL" }),
      el("div", { class: "fgrid" },
        field(role + ".apiKey", "Andy API key", "optional — overrides Mindcraft CE OAuth (kept in .env as ANDY_API_KEY)"),
        field(role + ".baseUrl", "Andy API URL", "blank uses " + p.baseUrl, { placeholder: p.baseUrl })),
      cfg.secrets.get(role + ".apiKey") ? scopeToggle() : null));
  } else {
    parts.push(el("div", { class: "fgrid" }, modelField(role), field(role + ".apiKey", "API key", p && p.keyEnv ? "kept in .env as " + p.keyEnv : "")));
    if (cfg.secrets.get(role + ".apiKey")) parts.push(scopeToggle());
  }
  for (const c of mc) if (!/:(acp|up|auth|native)$/.test(c.id)) parts.push(noteFor(c));
  return parts;
}

function toggleAcp(role, key, label, hint) {
  const on = !!val(role + "." + key);
  const wrap = el("label", { class: "tg" });
  wrap.append(
    sw(on, (v) => {
      setVal(role + "." + key, v);
      setVal(role + ".nativeToolCalls", v);
      if (v && !val("api.enabled")) setVal("api.enabled", true);
      draw();
    }),
    el("span", {}, label, el("small", { text: hint })),
  );
  return wrap;
}

function modelField(role, placeholder, opts) {
  opts = opts || {};
  const path = role + ".model";
  const current = val(path) || "";
  const st0 = modelState(role);

  const valSpan = el("span", { class: "mcombo-val" + (current ? "" : " empty"), text: current || placeholder || "Select or search a model..." });
  const caret = el("span", { class: "mcombo-caret", text: "▾", "aria-hidden": "true" });
  const trigger = el("button", {
    type: "button",
    class: "mcombo-trigger" + (cfg.edits.has(path) ? " dirty" : ""),
    "aria-haspopup": "listbox",
    "aria-expanded": "false",
  }, valSpan, caret);

  const searchInput = el("input", {
    type: "search",
    class: "mcombo-search",
    placeholder: "Search models or type a custom id...",
    autocomplete: "off",
    spellcheck: "false",
    "aria-label": "Search models",
  });
  const countEl = el("span", { class: "mcombo-count" });
  const popRefresh = el("button", { type: "button", class: "btn mini ghost", text: "↻", title: "Reload models from provider" });
  const listEl = el("div", { class: "mcombo-list", role: "listbox" });
  const pop = el("div", { class: "mcombo-pop" },
    el("div", { class: "mcombo-head" }, searchInput, countEl, popRefresh),
    listEl);

  const combo = el("div", { class: "mcombo" }, trigger, pop);
  const countBtn = el("button", {
    type: "button",
    class: "btn mini ghost",
    text: st0 && st0.loaded ? st0.models.length + " models" : (st0 && st0.loading ? "loading..." : "list models"),
  });

  let open = false;
  let activeIdx = -1;
  let visibleItems = [];

  const updateCountBtn = () => {
    const s = modelState(role);
    if (!s) countBtn.textContent = "list models";
    else if (s.loading) countBtn.textContent = "loading...";
    else if (s.loaded) countBtn.textContent = s.models.length + " models";
    else countBtn.textContent = "list models";
  };

  const selectModel = (id) => {
    const clean = id.trim();
    setVal(path, clean);
    valSpan.textContent = clean || placeholder || "Select or search a model...";
    valSpan.classList.toggle("empty", !clean);
    trigger.classList.toggle("dirty", cfg.edits.has(path));
    closePop();
    trigger.focus();
  };

  const setActive = (idx) => {
    if (!visibleItems.length) { activeIdx = -1; return; }
    activeIdx = ((idx % visibleItems.length) + visibleItems.length) % visibleItems.length;
    visibleItems.forEach((it, i) => it.node.classList.toggle("active", i === activeIdx));
    visibleItems[activeIdx].node.scrollIntoView({ block: "nearest" });
  };

  const renderList = () => {
    const s = modelState(role);
    const cur = val(path) || "";
    const q = searchInput.value.trim();
    const terms = q ? q.toLowerCase().split(/\s+/).filter(Boolean) : [];
    const all = (s && s.models) || [];
    const matched = terms.length
      ? all.filter((m) => {
          const low = m.toLowerCase();
          return terms.every((t) => low.includes(t));
        })
      : all;

    countEl.textContent = s && s.loading
      ? "loading..."
      : (terms.length ? matched.length + " / " + all.length : (all.length ? String(all.length) : "0"));

    listEl.replaceChildren();
    visibleItems = [];
    activeIdx = -1;

    if (s && s.loading && !all.length) {
      listEl.append(el("div", { class: "mcombo-empty", text: "Loading models from provider..." }));
      return;
    }

    const routers = matched.filter((m) => m === "auto" || m.startsWith("auto/"));
    const regular = matched.filter((m) => m !== "auto" && !m.startsWith("auto/"));

    const addOption = (id, isCustom) => {
      const selected = !isCustom && id === cur;
      const idx = visibleItems.length;
      const labelNode = isCustom
        ? el("span", { text: "Use custom model \"" + id + "\"" })
        : el("span", {}, ...highlightMatch(id, terms));
      const node = el("button", {
        type: "button",
        role: "option",
        class: "mcombo-item" + (selected ? " selected" : "") + (isCustom ? " custom" : ""),
        "aria-selected": String(selected),
        onclick: () => selectModel(id),
        onmouseenter: () => {
          activeIdx = idx;
          visibleItems.forEach((it, i) => it.node.classList.toggle("active", i === idx));
        },
      }, labelNode, selected ? el("span", { class: "mcombo-check", text: "✓" }) : null);
      visibleItems.push({ id, node });
      listEl.append(node);
    };

    if (routers.length) {
      listEl.append(el("div", { class: "mcombo-group", text: "Routers" }));
      routers.forEach((m) => addOption(m, false));
      if (regular.length) listEl.append(el("div", { class: "mcombo-group", text: "Models" }));
    }
    regular.forEach((m) => addOption(m, false));

    if (q && !all.includes(q)) {
      addOption(q, true);
    }

    if (!visibleItems.length) {
      const msg = s && s.error
        ? "Could not load models: " + s.error + ". Type a model id above and press Enter."
        : "No matching models. Type any custom model id and press Enter.";
      listEl.append(el("div", { class: "mcombo-empty", text: msg }));
    } else {
      const selIdx = visibleItems.findIndex((it) => it.id === cur);
      setActive(selIdx >= 0 ? selIdx : 0);
    }
  };

  const closePop = () => {
    if (!open) return;
    open = false;
    combo.classList.remove("open");
    trigger.setAttribute("aria-expanded", "false");
    const card = combo.closest(".card");
    if (card) card.classList.remove("has-open-combo");
    if (openComboCloser === closePop) openComboCloser = null;
  };

  const openPop = (forceReload) => {
    if (openComboCloser && openComboCloser !== closePop) openComboCloser();
    open = true;
    openComboCloser = closePop;
    combo.classList.add("open");
    trigger.setAttribute("aria-expanded", "true");
    const card = combo.closest(".card");
    if (card) card.classList.add("has-open-combo");
    searchInput.value = "";
    const s = modelState(role);
    if (forceReload || !s || (!s.loaded && !s.loading)) {
      listModels(role, {
        silent: !forceReload,
        onDone: () => {
          updateCountBtn();
          if (open) renderList();
        },
      });
      updateCountBtn();
    }
    renderList();
    setTimeout(() => searchInput.focus(), 0);
  };

  trigger.addEventListener("click", () => (open ? closePop() : openPop(false)));
  countBtn.addEventListener("click", () => openPop(true));
  popRefresh.addEventListener("click", () => {
    listModels(role, {
      silent: false,
      onDone: () => {
        updateCountBtn();
        if (open) renderList();
      },
    });
    updateCountBtn();
    renderList();
  });
  searchInput.addEventListener("input", renderList);
  searchInput.addEventListener("keydown", (ev) => {
    if (ev.key === "ArrowDown") { ev.preventDefault(); setActive(activeIdx + 1); }
    else if (ev.key === "ArrowUp") { ev.preventDefault(); setActive(activeIdx - 1); }
    else if (ev.key === "Enter") {
      ev.preventDefault();
      if (activeIdx >= 0 && visibleItems[activeIdx]) selectModel(visibleItems[activeIdx].id);
      else if (searchInput.value.trim()) selectModel(searchInput.value.trim());
    } else if (ev.key === "Escape") {
      ev.preventDefault();
      closePop();
      trigger.focus();
    }
  });

  // Preload Andy / local model list quietly on first render so the count badge is live immediately
  if (!st0 && (val(role + ".provider") === "andy")) {
    listModels(role, { silent: true, onDone: updateCountBtn });
  }

  return el("div", { class: "f" + (opts.full ? " full" : "") },
    el("div", { class: "fl" }, "Model"),
    el("div", { class: "inline-row" }, combo, countBtn));
}

function scopeToggle() {
  const cb = el("input", { type: "checkbox", checked: cfg.secretScope === "package" || null });
  cb.addEventListener("change", () => { cfg.secretScope = cb.checked ? "package" : "bot"; });
  return el("label", { class: "check" }, cb, "Save new keys for all bots (the package's .env)");
}

function simpleView() {
  const roles = ["taskLlm", "rpLlm"].filter((r) => !inheriting(r));
  const ai = card("ai", "AI model", "pink", [el("span", { class: "muted small", text: "what the bot thinks with" })], ...modelCard("llm"),
    roles.length ? el("div", { class: "note", text: "The " + roles.map((r) => ROLE_NAMES[r]).join(" and ") + " agent" + (roles.length > 1 ? "s use their" : " uses its") + " own model; see Advanced." }) : null);

  const server = card("server", "Server", "blue", "Where the bot plays.",
    el("div", { class: "fgrid" }, field("server.address", "Address", false, { placeholder: "localhost" }), field("server.port", "Port", "a LAN world shows its port in chat when opened")),
    el("div", { class: "toggles" }, toggle("server.autoReconnect", "Rejoin after a disconnect")),
    ...checksFor("server").filter((c) => c.level !== "ok").map(noteFor));

  const pr = cfg.profile || {};
  const setP = (k, v) => {
    cfg.profile = Object.assign({}, cfg.profile, { [k]: v });
    changed();
  };
  const personality = el("textarea", { rows: 4, placeholder: "A friendly, practical Minecraft player who...", "aria-label": "Personality" });
  personality.value = pr.personality || "";
  personality.addEventListener("input", () => setP("personality", personality.value));
  // default profile reads the display name from env:, show blank with a placeholder
  const fromEnv = /^env:/.test(pr.name || "");
  const pname = el("input", { value: fromEnv ? "" : pr.name || "", placeholder: fromEnv ? "its Minecraft name" : "Bot", "aria-label": "Display name" });
  pname.addEventListener("input", () => setP("name", pname.value.trim() || (fromEnv ? (cfg.profileOrig || {}).name : "")));
  const chat = el("div", { class: "seg green" }, ...["quiet", "normal", "chatty"].map((c) => {
    const b = el("button", { type: "button", class: (pr.chattiness || "normal") === c ? "on" : "", text: c });
    b.addEventListener("click", () => {
      setP("chattiness", c);
      chat.querySelectorAll("button").forEach((x) => x.classList.toggle("on", x === b));
    });
    return b;
  }));
  const persona = card("persona", "Personality", "amber", "Who the bot is in chat (profile " + cfg.profileName + ").",
    el("div", { class: "fgrid" },
      el("div", { class: "f" }, el("div", { class: "fl" }, "Name it goes by"), pname, el("div", { class: "fh", text: "what it calls itself in chat" })),
      el("div", { class: "f" }, el("div", { class: "fl" }, "Chattiness"), chat, el("div", { class: "fh", text: "how readily it joins chat not meant for it" })),
      el("div", { class: "f full" }, el("div", { class: "fl" }, "Personality"), personality)));

  const behavior = card("behavior", "Behavior", "green", "What it does on its own.",
    el("div", { class: "toggles" },
      toggle("behavior.autoEat", "Eat when hungry"), toggle("behavior.selfDefense", "Defend itself"),
      toggle("behavior.dangerAvoidance", "Avoid danger"), toggle("behavior.nightSafety", "Sleep or shelter at night"),
      toggle("behavior.equipGear", "Wear the best gear"), toggle("behavior.torchPlace", "Place torches"),
      toggle("behavior.autoCollect", "Pick up drops"), toggle("behavior.idleLook", "Look around when idle"),
      toggle("behavior.greetOnJoin", "Say hello on join"),
      toggle("behavior.autoRespawn", "Respawn after death"), toggle("behavior.selfPrompter", "Work on its own goal")),
    val("behavior.selfPrompter") ? field("behavior.defaultGoal", "Its goal", "what it works on when nobody asks for anything", { placeholder: "like build a small house and gather food" }) : null);

  const voiceOn = !!val("voice.enabled");
  const voice = card("voice", "Voice", "violet", [el("span", { class: "grow" }), sw(voiceOn, (v) => setVal("voice.enabled", v, true))],
    el("p", { class: "lead", text: voiceOn ? "Hears players through Simple Voice Chat or Plasmo Voice and talks back." : "Off: the bot only reads and writes chat. Players should agree to being transcribed." }),
    ...(voiceOn ? [
      el("div", { class: "fgrid" },
        field("voice.reply", "Answer by", false, { labels: REPLY_LABELS, redraw: true }),
        val("voice.reply") === "nearby" ? field("voice.replyDistance", "Talk within (blocks)", false) : el("span")),
      el("h3", { text: "Hearing (speech to text)" }),
      el("div", { class: "fgrid" }, field("voice.stt.baseUrl", "Service URL", false), field("voice.stt.model", "Model", false, { placeholder: "whisper-1" }),
        field("voice.stt.apiKey", "API key", false), field("voice.stt.language", "Language", "blank detects it; set en, tr... if it guesses wrong", { placeholder: "detect" })),
      el("h3", { text: "Talking (text to speech)" }),
      el("div", { class: "fgrid" }, field("voice.tts.baseUrl", "Service URL", false), field("voice.tts.model", "Model", false, { placeholder: "tts-1" }),
        field("voice.tts.voice", "Voice", false, { placeholder: "alloy" }), field("voice.tts.apiKey", "API key", false)),
      ...checksFor("voice").filter((c) => c.level !== "ok").map(noteFor),
    ] : []));

  const budget = card("budget", "Spending limit", "amber", "The bot pauses its models at a limit instead of running up a bill.",
    el("div", { class: "fgrid" }, field("llm.budget.usdPerDay", "USD per day", "blank: no daily limit", { placeholder: "no limit" }),
      field("llm.budget.usdPerSession", "USD per session", "since the game started", { placeholder: "no limit" })));

  const decOn = !!val("decisions.enabled");
  const extras = card("extras", "Extras", "blue", "",
    el("div", { class: "toggles" },
      toggle("vision.enabled", "Vision", "first-person frames for the dashboard"),
      toggle("decisions.enabled", "Decision model", "fast checks: chat triage, noise filter for voice"),
      toggle("api.enabled", "Bot dashboard", "its own page and API on 127.0.0.1")),
    val("vision.enabled") ? el("div", { class: "fgrid" },
      field("vision.renderMode", "Render quality", "headless renderer: eco is cheapest; heavy adds textures and animations",
        { labels: { eco: "eco: colors, entity boxes", standard: "standard: real entity shapes", heavy: "heavy: textures, animations" } }),
      field("vision.llmAttach", "Send frames to the model", "needs a model that accepts images", { labels: { off: "never", tool: "when it asks (captureView)", auto: "with every Task turn" } })) : null,
    decOn ? el("div", { class: "fgrid" }, field("decisions.apiKey", "Decision API key", "optional for Andy OAuth; blank uses the provider's env var"),
      el("div", { class: "toggles" }, toggle("decisions.chatTriage", "Triage player chat"), toggle("decisions.voiceCheck", "Drop voice noise"))) : null,
    ...checksFor("decisions").filter((c) => c.level !== "ok").map(noteFor));

  const memory = el("input", { value: cfg.memory !== null ? cfg.memory : (cfg.settings && cfg.settings.memory) || "", pattern: "[1-9][0-9]*[MmGg]", "aria-label": "Memory" });
  memory.addEventListener("input", () => {
    cfg.memory = memory.value.trim();
    memory.classList.toggle("bad", !/^[1-9][0-9]*[MmGg]$/.test(cfg.memory));
    changed();
  });
  const game = card("game", "Game", "blue", "",
    el("div", { class: "fgrid" }, el("div", { class: "f" }, el("div", { class: "fl" }, "Memory"), memory, el("div", { class: "fh", text: "the game's maximum heap, like 3G" })),
      el("div", { class: "f" }, el("div", { class: "fl" }, "Loader"), el("input", { value: (cfg.settings && cfg.settings.loader) || "", readonly: "" }))));

  return [ai, el("div", { class: "cfg-grid" }, server, persona), el("div", { class: "cfg-grid" }, behavior, voice), el("div", { class: "cfg-grid" }, budget, extras), game, unsafeCard()];
}

function unsafeCard() {
  const on = (k) => !!val("unsafe." + k + ".enabled");
  const any = on("http") || on("webSearch") || on("workspace");
  const row = (k, label, what) => {
    const wrap = el("label", { class: "tg danger" });
    wrap.append(sw(on(k), (v) => setVal("unsafe." + k + ".enabled", v, true)), el("span", {}, label, el("small", { text: what })));
    return wrap;
  };
  const provider = val("unsafe.webSearch.provider") || "searxng";
  return el("div", { class: "card cfg-card unsafe", dataset: { card: "unsafe" } },
    el("div", { class: "card-head accent-red" }, el("h2", { text: "Unsafe: web and files" }), el("span", { class: "tag red", text: any ? "ON" : "all off" })),
    el("div", { class: "card-body" },
      el("div", { class: "note error", text: "These let the bot act beyond the game, on its own: reach the internet and write files on this computer. " +
        "What it reads on the web can try to talk it into things. Turn on only what you need, and only for bots you trust." }),
      el("div", { class: "toggles" },
        row("http", "HTTP requests", "fetch web pages and APIs (GET only unless you allow more)"),
        row("webSearch", "Web search", "search through your SearXNG or Brave Search"),
        row("workspace", "Workspace folder", "its own files, global and per server, with a memory.md it reads first")),
      on("http") ? el("div", { class: "fgrid" },
        field("unsafe.http.allowHosts", "Only these hosts", "empty: any public host; like minecraft.wiki, modrinth.com", { placeholder: "any public host" }),
        el("div", { class: "f" }, el("div", { class: "fl" }, "Local network"), el("div", { class: "toggles" },
          toggle("unsafe.http.allowPrivateNetwork", "Allow this computer and LAN", "off keeps routers and local services out of reach")))) : null,
      on("webSearch") ? el("div", { class: "fgrid" },
        field("unsafe.webSearch.provider", "Search with", false, { labels: { searxng: "SearXNG (your instance)", brave: "Brave Search API" }, redraw: true }),
        provider === "brave" ? field("unsafe.webSearch.apiKey", "Brave API key", false)
          : field("unsafe.webSearch.url", "SearXNG URL", "needs json under search.formats in its settings.yml", { placeholder: "http://localhost:8888" })) : null,
      on("workspace") ? el("div", { class: "fgrid" },
        field("unsafe.workspace.dir", "Folder", "blank: inside the bot's folder (mindcraft/workspace)", { placeholder: "default" }),
        el("div", { class: "f" }, el("div", { class: "fl" }, "Scripts"), el("div", { class: "toggles" },
          toggle("unsafe.workspace.allowRun", "Run its saved .js files", "sandboxed like any script")))) : null,
      ...checksFor("unsafe").filter((c) => c.level === "error").map(noteFor)));
}

function sourceTag(path) {
  const f = fieldOf(path);
  if (cfg.edits.has(path) || cfg.secrets.has(path)) return el("span", { class: "tag amber", text: "changed" });
  if (f.inherited) return el("span", { class: "tag dim", text: "from Brain" });
  if (f.source === "env") return el("span", { class: "tag", title: f.ref, text: (f.env ? "env " + f.env : "reference") + (f.from ? " - " + f.from : "") });
  if (f.source === "default") return el("span", { class: "tag dim", text: "default" });
  return null;
}

function advRow(fdef) {
  const path = fdef.path;
  const role = path.split(".")[0];
  const locked = ROLE_NAMES[role] && role !== "llm" && inheriting(role);
  const f = fieldOf(path);
  const reset = (f.source === "config" || (f.source === "env" && f.from === "bot")) && !locked && fdef.type !== "secret"
    ? el("button", { type: "button", class: "btn mini ghost", text: "default", title: "remove it, so the default applies", onclick: () => setVal(path, null, true) }) : null;
  const undo = cfg.edits.has(path)
    ? el("button", {
      type: "button",
      class: "btn mini ghost",
      text: "undo",
      onclick: () => {
        cfg.edits.delete(path);
        changed(true);
      },
    })
    : null;
  return el("div", { class: "adv-row" + (cfg.edits.has(path) || cfg.secrets.has(path) ? " changed" : ""), dataset: { path, find: (fdef.label + " " + path + " " + (fdef.help || "")).toLowerCase() } },
    el("div", { class: "al" }, el("b", { text: fdef.label }), el("code", { text: path })),
    el("div", { class: "av" }, input(path, { disabled: locked, rows: 6,
      list: /\.model$/.test(path) && ROLE_NAMES[role] ? "models-" + role : /^(llm|taskLlm|rpLlm)\.provider$/.test(path) ? "providers-list" : null }),
      fdef.help ? el("div", { class: "fh", text: fdef.help }) : null),
    el("div", { class: "aa" }, sourceTag(path), undo, reset));
}

function advSection(s) {
  const changedHere = s.fields.filter((f) => cfg.edits.has(f.path) || cfg.secrets.has(f.path)).length;
  const head = [el("h2", { text: s.title }), el("span", { class: "muted", text: s.help })];
  if (changedHere) head.push(el("span", { class: "tag amber", text: changedHere + " changed" }));
  const body = [];
  if (s.id === "taskLlm" || s.id === "rpLlm") {
    const inh = inheriting(s.id);
    body.push(el("label", { class: "tg" }, sw(inh, (v) => {
      setOwn(s.id, !v);
      changed(true);
    }),
      el("span", {}, "Same as the Brain", el("small", { text: inh ? "uses the Brain's endpoint; turn off to give it its own" : "its own endpoint below" }))));
  }
  const issues = (cfg.view.checks || []).filter((c) => c.level !== "ok" && c.action && s.fields.some((f) => c.action === "config:" + f.path));
  body.push(...issues.map(noteFor));
  body.push(...s.fields.map(advRow));
  if (s.id === "unsafe") body.unshift(el("div", { class: "note error", text: "Each of these lets the bot act beyond the game on its own. Off by default; turn on only what you need." }));
  const d = el("details", { class: "card sec" + (s.id === "unsafe" ? " unsafe" : ""), dataset: { sec: s.id } }, el("summary", {}, ...head), el("div", { class: "card-body" }, ...body));
  if (cfg.openSections && cfg.openSections.has(s.id)) d.open = true;
  d.addEventListener("toggle", () => {
    cfg.openSections = cfg.openSections || new Set();
    if (d.open) cfg.openSections.add(s.id);
    else cfg.openSections.delete(s.id);
  });
  return d;
}

function profileAdvanced() {
  const pr = cfg.profile || {};
  const setP = (k, v) => {
    const n = Object.assign({}, cfg.profile);
    if (v === null || v === "") delete n[k];
    else n[k] = v;
    cfg.profile = n;
    changed();
  };
  const sel = el("select", { "aria-label": "Profile file" }, ...(cfg.view.profiles || ["default"]).map((n) => el("option", { value: n, text: n })));
  sel.value = cfg.profileName;
  sel.addEventListener("change", async () => {
    if (profileDirty() && !await confirmDialog("Switch profile?", "Your profile edits are not saved.", "Switch")) {
      sel.value = cfg.profileName;
      return;
    }
    await loadProfile(sel.value);
    draw();
  });
  const text = (k, label, rows, hint) => {
    const t = rows ? el("textarea", { rows }) : el("input");
    t.value = k === "examples" ? (pr.examples || []).join("\n") : pr[k] === undefined || pr[k] === null ? "" : String(pr[k]);
    t.addEventListener("input", () => {
      if (k === "examples") {
        setP(k, t.value.split("\n").map((x) => x.trim()).filter(Boolean));
      } else if (k === "temperatureOverride") {
        const n = Number.parseFloat(t.value);
        setP(k, t.value.trim() === "" ? null : Number.isFinite(n) ? n : t.value);
      } else {
        setP(k, t.value);
      }
    });
    return el("div", { class: "f" + (rows ? " full" : "") }, el("div", { class: "fl", text: label }), t, hint ? el("div", { class: "fh", text: hint }) : null);
  };
  const chatSel = el("select", {}, ...["quiet", "normal", "chatty"].map((c) => el("option", { value: c, text: c })));
  chatSel.value = pr.chattiness || "normal";
  chatSel.addEventListener("change", () => setP("chattiness", chatSel.value));
  const d = el("details", { class: "card sec", dataset: { sec: "profile" } },
    el("summary", {}, el("h2", { text: "Profile" }), el("span", { class: "muted", text: "config/profiles/" + cfg.profileName + ".json" }), profileDirty() ? el("span", { class: "tag amber", text: "changed" }) : null),
    el("div", { class: "card-body" },
      el("div", { class: "fgrid" },
        el("div", { class: "f" }, el("div", { class: "fl", text: "Profile file" }), sel, el("div", { class: "fh", text: "which one the bot uses is profile under General" })),
        text("name", "Name"),
        el("div", { class: "f" }, el("div", { class: "fl", text: "Chattiness" }), chatSel),
        text("modelOverride", "Model override", 0, "blank keeps the endpoint's model"),
        text("temperatureOverride", "Temperature override", 0, "0..2, blank keeps the endpoint's"),
        text("personality", "Personality", 4),
        text("systemPromptPrefix", "System prompt prefix", 4, "text put before the system prompt"),
        text("examples", "Example lines", 5, "one per line"))));
  if (cfg.openSections && cfg.openSections.has("profile")) d.open = true;
  d.addEventListener("toggle", () => {
    cfg.openSections = cfg.openSections || new Set();
    if (d.open) cfg.openSections.add("profile");
    else cfg.openSections.delete("profile");
  });
  return d;
}

function extrasAdvanced() {
  const memory = el("input", { value: cfg.memory !== null ? cfg.memory : (cfg.settings && cfg.settings.memory) || "", "aria-label": "Memory" });
  memory.addEventListener("input", () => {
    cfg.memory = memory.value.trim();
    changed();
  });
  cfgEnv.box = el("div");
  cfgEnv.draw();
  const raw = el("textarea", { rows: 22, spellcheck: "false", "aria-label": "config/mindcraft.json" });
  raw.value = cfg.rawText !== null ? cfg.rawText : JSON.stringify(cfg.view.raw, null, 2);
  raw.addEventListener("input", () => {
    cfg.rawText = raw.value;
    try {
      JSON.parse(raw.value);
      raw.classList.remove("bad");
    } catch (e) {
      raw.classList.add("bad");
    }
    changed();
  });
  const sec = (id, title, help, ...body) => {
    const d = el("details", { class: "card sec", dataset: { sec: id } }, el("summary", {}, el("h2", { text: title }), el("span", { class: "muted", text: help })),
      el("div", { class: "card-body" }, ...body));
    if (cfg.openSections && cfg.openSections.has(id)) d.open = true;
    d.addEventListener("toggle", () => {
      cfg.openSections = cfg.openSections || new Set();
      if (d.open) cfg.openSections.add(id);
      else cfg.openSections.delete(id);
    });
    return d;
  };
  return [
    sec("game", "Game", "memory and loader",
      el("div", { class: "fgrid" }, el("div", { class: "f" }, el("div", { class: "fl", text: "Memory" }), memory, el("div", { class: "fh", text: "maximum heap, like 3G" })),
        el("div", { class: "f" }, el("div", { class: "fl", text: "Folder" }), el("input", { value: (cfg.settings && cfg.settings.dir) || "", readonly: "" })))),
    sec("env", "Bot variables", "bots/" + cfg.bot + "/.env, read through env: references; wins over the package's",
      cfgEnv.box, el("div", { class: "row" }, el("button", { type: "button", class: "btn mini", text: "Add variable", onclick: () => cfgEnv.addRow() })),
      el("div", { class: "row" }, el("span", { class: "fh", text: "New secrets typed into settings go here under the provider's usual name." }), scopeToggle())),
    sec("raw", "Raw mindcraft.json", "every setting, including ones not listed above; literal secrets show as ***",
      raw, el("div", { class: "fh", text: "Saved on its own and checked like the fields above; *** keeps the secret that was there." })),
  ];
}

function advancedView() {
  const out = [];
  for (const s of cfg.schema.sections) {
    out.push(advSection(s));
    if (s.id === "general") out.push(profileAdvanced());
  }
  out.push(...extrasAdvanced());
  return out;
}

function applyFilter() {
  const q = cfg.filter.trim().toLowerCase();
  document.querySelectorAll("#cfg-body .sec").forEach((sec) => {
    let hits = 0;
    sec.querySelectorAll(".adv-row").forEach((r) => {
      const hit = !q || r.dataset.find.includes(q);
      r.hidden = !hit;
      if (hit) hits++;
    });
    const titleHit = !q || sec.querySelector("summary").textContent.toLowerCase().includes(q);
    sec.hidden = !!q && !hits && !titleHit;
    if (q && hits) sec.open = true;
  });
}

function draw() {
  if (!cfg.view) return;
  const body = $("cfg-body");
  const y = window.scrollY;
  if (cfg.view.error) {
    body.replaceChildren(el("div", { class: "note error" }, el("b", { text: "config/mindcraft.json could not be read. " }), cfg.view.error,
      el("div", { class: "fh", text: "Fix the file in a text editor (" + ((cfg.settings && cfg.settings.configFile) || "bots/" + cfg.bot + "/config/mindcraft.json") + ")." })));
    return;
  }
  const checks = (cfg.view.checks || []).filter((c) => c.level === "error" || c.level === "warn");
  $("cfg-checks").replaceChildren(...(checks.length ? [el("div", { class: "card" }, el("div", { class: "card-body" }, checkList(cfg.view.checks, cfg.bot, cfg.bot + " checks")))] : []));
  body.replaceChildren(...(cfg.mode === "simple" ? simpleView() : advancedView()));
  $("cfg-filter").hidden = cfg.mode !== "advanced";
  if (cfg.mode === "advanced") applyFilter();
  window.scrollTo(0, y);
  if (cfg.focus) {
    const path = cfg.focus;
    cfg.focus = null;
    const row = body.querySelector('[data-path="' + CSS.escape(path) + '"]') || body.querySelector('[data-sec="' + CSS.escape(path) + '"]');
    if (row) {
      const sec = row.closest("details");
      if (sec) sec.open = true;
      if (row.tagName === "DETAILS") row.open = true;
      row.scrollIntoView({ block: "center" });
      row.classList.add("changed");
      const i = row.querySelector("input, select, textarea, button");
      if (i) i.focus({ preventScroll: true });
    }
  }
}

function renderBotPicker() {
  const s = state.status;
  const sel = $("cfg-bot");
  const names = s ? s.bots.map((b) => b.name) : [];
  const key = JSON.stringify(names);
  if (sel.dataset.key !== key) {
    sel.dataset.key = key;
    sel.replaceChildren(...names.map((n) => el("option", { value: n, text: n })));
    if (!names.length) sel.append(el("option", { value: "", text: "No bots yet" }));
  }
  if (cfg.bot && names.includes(cfg.bot)) sel.value = cfg.bot;
  return names;
}

async function showConfig() {
  const names = renderBotPicker();
  if (!names.length) {
    $("cfg-body").replaceChildren(el("div", { class: "card" }, el("div", { class: "card-body empty" }, el("p", { text: "Add a bot to configure it." }),
      el("button", { class: "btn primary", type: "button", text: "Add bot", onclick: openAdd }))));
    return;
  }
  const want = cfg.bot && names.includes(cfg.bot) ? cfg.bot : names[0];
  if (want !== cfg.bot || !cfg.view) await loadBot(want);
  else draw();
}

async function openConfig(name, path) {
  if (cfg.bot !== name && dirtyCount() && !await confirmDialog("Leave unsaved changes?", "Your edits to " + cfg.bot + " are not saved.", "Discard")) return;
  if (cfg.bot !== name) {
    cfg.bot = name;
    cfg.view = null;
  }
  if (path) {
    setMode("advanced", true);
    cfg.focus = path;
  }
  setTab("configure");
}

function setMode(mode, quiet) {
  cfg.mode = mode;
  document.querySelectorAll(".cfg-bar .seg button").forEach((b) => b.classList.toggle("on", b.dataset.mode === mode));
  try {
    localStorage.setItem("mcw_cfgmode", mode);
  } catch (e) {
    // ignore storage errors in private mode
  }
  if (!quiet) draw();
}

$("cfg-bot").addEventListener("change", async () => {
  const sel = $("cfg-bot");
  if (dirtyCount() && !await confirmDialog("Leave unsaved changes?", "Your edits to " + cfg.bot + " are not saved.", "Discard")) {
    sel.value = cfg.bot;
    return;
  }
  loadBot(sel.value);
});
document.querySelectorAll(".cfg-bar .seg button").forEach((b) => b.addEventListener("click", () => setMode(b.dataset.mode)));
$("cfg-save").addEventListener("click", save);
$("cfg-revert").addEventListener("click", () => {
  if (cfg.bot) loadBot(cfg.bot);
});
$("cfg-filter").addEventListener("input", () => {
  cfg.filter = $("cfg-filter").value;
  applyFilter();
});
window.addEventListener("keydown", (e) => {
  if (state.tab === "configure" && (e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "s") {
    e.preventDefault();
    save();
  }
});
window.addEventListener("beforeunload", (e) => {
  if (dirtyCount()) {
    e.preventDefault();
    e.returnValue = "";
  }
});

try {
  const savedMode = localStorage.getItem("mcw_cfgmode");
  if (savedMode === "simple" || savedMode === "advanced") setMode(savedMode, true);
} catch (e) {
  // ignore storage errors in private mode
}
window.configPage = { show: showConfig };
if (state.tab === "configure") showConfig();
