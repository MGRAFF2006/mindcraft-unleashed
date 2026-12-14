"use strict";

const $ = (id) => document.getElementById(id);

function el(tag, props, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v === null || v === undefined || v === false) continue;
    if (k === "class") e.className = v;
    else if (k === "text") e.textContent = v;
    else if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
    else if (k === "dataset") Object.assign(e.dataset, v);
    else e.setAttribute(k, v === true ? "" : v);
  }
  for (const c of kids.flat()) if (c !== null && c !== undefined && c !== false) e.append(c instanceof Node ? c : String(c));
  return e;
}

const state = { status: null, tab: "overview", jobs: new Map(), signin: false };

async function api(method, path, body) {
  const opts = { method, headers: {}, credentials: "same-origin" };
  if (method !== "GET") {
    opts.headers["Content-Type"] = "application/json";
    opts.body = JSON.stringify(body || {});
  }
  const res = await fetch("/api/" + path, opts);
  let data = null;
  try {
    data = await res.json();
  } catch (e) {
    data = null;
  }
  if (res.status === 401) showSignin(true);
  if (!res.ok) {
    const err = new Error((data && data.error) || ("HTTP " + res.status));
    err.status = res.status;
    err.data = data;
    throw err;
  }
  return data;
}

function toast(text, bad) {
  const t = el("div", { class: "toast" + (bad ? " bad" : ""), text });
  $("toasts").append(t);
  setTimeout(() => t.remove(), bad ? 9000 : 5000);
}

function outputText(r) {
  return (r && r.output && r.output.length) ? r.output.join("\n") : "Done.";
}

function track(id, onUpdate) {
  let job = state.jobs.get(id);
  if (!job) {
    job = { id, lines: [], next: 0, state: "running", title: "...", listeners: [] };
    state.jobs.set(id, job);
    poll(job);
  }
  if (onUpdate) {
    job.listeners.push(onUpdate);
    onUpdate(job);
  }
  return job;
}

async function poll(job) {
  try {
    const r = await api("GET", "jobs/" + job.id + "?since=" + job.next);
    job.lines.push(...r.lines);
    Object.assign(job, {
      next: r.next,
      state: r.state,
      title: r.title,
      kind: r.kind,
      error: r.error,
      keys: r.keys || [],
      loginUrl: r.loginUrl,
      loginCode: r.loginCode,
    });
    job.listeners.forEach((f) => f(job));
    renderJobs();
    if (state.status) {
      renderBots(state.status);
      renderServer(state.status.server);
    }
    if (job.state === "running") {
      setTimeout(() => poll(job), 700);
    } else {
      if (job.state === "failed") toast(job.title + " failed: " + (job.error || "see its output"), true);
      else if (job.state === "done" && !job.quiet) toast(job.title + ": " + (job.lines[job.lines.length - 1] || "done"));
      if (window.modsPage) window.modsPage.reload();
      refresh();
      loadChecks();
    }
  } catch (e) {
    if (e.status === 404) {
      job.state = "gone";
      renderJobs();
      return;
    }
    setTimeout(() => poll(job), 2000);
  }
}

async function startJob(method, path, body, opts) {
  try {
    const r = await api(method, path, body);
    const job = track(r.job);
    if (opts && opts.quiet) job.quiet = true;
    renderJobs();
    refresh();
    return job;
  } catch (e) {
    toast(e.message, true);
    return null;
  }
}

function busyKeys() {
  const keys = new Set();
  for (const j of state.jobs.values()) if (j.state === "running") (j.keys || []).forEach((k) => keys.add(k));
  for (const j of (state.status && state.status.jobs) || []) (j.keys || []).forEach((k) => keys.add(k));
  return keys;
}

function renderJobs() {
  const box = $("jobs");
  const list = [...state.jobs.values()].reverse().slice(0, 8);
  for (const j of (state.status && state.status.jobs) || []) if (!state.jobs.has(j.id)) list.unshift(Object.assign({ lines: [] }, j));
  const key = JSON.stringify(list.map((j) => [j.id, j.state, j.title, j.error, j.lines[j.lines.length - 1]]));
  if (box.dataset.key === key) return;
  box.dataset.key = key;
  box.replaceChildren();
  if (!list.length) {
    box.append(el("p", { class: "muted", text: "Nothing running." }));
    return;
  }
  for (const j of list) {
    const badge = j.state === "running" ? el("span", { class: "spinner" })
      : el("span", { class: "badge " + (j.state === "done" ? "running" : j.state === "failed" ? "failed" : "stopped"), text: j.state });
    const last = j.error || j.lines[j.lines.length - 1] || "";
    box.append(el("div", { class: "job" }, badge,
      el("div", { class: "grow" }, el("div", { class: "title", text: j.title }), el("div", { class: "last", text: last })),
      el("button", { class: "btn mini", type: "button", text: "Output", onclick: () => openJob(j.id) })));
  }
}

function openJob(id) {
  const job = track(id);
  if (job.kind === "login" || job.kind === "andy-login") return openLoginDialog(job);
  const d = $("dlg-job");
  const render = (j) => {
    if (d.dataset.job !== id) return;
    $("job-title").textContent = j.title;
    $("job-state").replaceChildren(j.state === "running" ? el("span", {}, el("span", { class: "spinner" }), " running")
      : el("span", { class: "badge " + (j.state === "done" ? "running" : "failed"), text: j.state + (j.error ? ": " + j.error : "") }));
    setOutput($("job-out"), j.lines);
    $("job-cancel").hidden = j.state !== "running" || !["update", "install"].includes(j.kind);
  };
  d.dataset.job = id;
  $("job-cancel").onclick = () => api("POST", "jobs/" + id + "/cancel").catch((e) => toast(e.message, true));
  track(id, render);
  if (!d.open) d.showModal();
}

function setOutput(pre, lines) {
  const atEnd = pre.scrollTop + pre.clientHeight >= pre.scrollHeight - 20;
  pre.textContent = lines.join("\n");
  pre.hidden = false;
  if (atEnd) pre.scrollTop = pre.scrollHeight;
}

function confirmDialog(title, text, yes) {
  const d = $("dlg-confirm");
  $("confirm-title").textContent = title;
  $("confirm-text").textContent = text;
  $("confirm-yes").textContent = yes || "Confirm";
  d.returnValue = "";
  d.showModal();
  return new Promise((resolve) => d.addEventListener("close", () => resolve(d.returnValue === "yes"), { once: true }));
}

let refreshTimer = null;
let refreshing = false;
let refreshAgain = false;

// merge overlapping refreshes so old responses never overwrite newer state
async function refresh() {
  clearTimeout(refreshTimer);
  if (refreshing) {
    refreshAgain = true;
    return;
  }
  refreshing = true;
  refreshAgain = false;
  try {
    const s = await api("GET", "status");
    showSignin(false);
    setLive(true);
    if (!refreshAgain) {
      state.status = s;
      render();
    }
  } catch (e) {
    if (e.status !== 401) setLive(false);
  } finally {
    refreshing = false;
    if (refreshAgain) {
      refresh();
      return;
    }
    const running = [...state.jobs.values()].some((j) => j.state === "running");
    if (!document.hidden && !state.signin) refreshTimer = setTimeout(refresh, running ? 1500 : 3000);
  }
}

function setLive(ok) {
  $("live").className = "live " + (ok ? "ok" : "bad");
  $("live-text").textContent = ok ? "connected" : "offline";
  $("live").title = ok ? "This page is connected to mindcraft web and refreshes every few seconds" : "This page lost contact with mindcraft web";
  const lost = $("banner-lost");
  if (!ok && !lost) $("banners").prepend(el("div", { class: "banner bad", id: "banner-lost", text: "Lost contact with mindcraft web. Is it still running?" }));
  if (ok && lost) lost.remove();
}

function showSignin(on) {
  if (state.signin === on) return;
  state.signin = on;
  $("signin").hidden = !on;
  document.querySelectorAll(".page").forEach((p) => { p.hidden = on || p.dataset.page !== state.tab; });
  $("tabs").hidden = on;
  if (on) $("signin-token").focus();
}

function render() {
  const s = state.status;
  const p = s.package;
  $("brand-sub").textContent = (p.modVersion || "?") + " - Minecraft " + (p.minecraft || "?");
  renderBanners(s);
  renderAndy(p.andy);
  renderOnboard();
  renderSetup(p);
  renderBots(s);
  renderServer(s.server);
  renderJobs();
  renderPackage(p);
  renderWebInfo(s.web);
  renderLogTargets(s);
}

function renderBanners(s) {
  const box = $("banners");
  const busy = busyKeys().has("setup");
  const key = JSON.stringify([s.package.setup, busy]);
  if (box.dataset.key === key) return;
  box.dataset.key = key;
  [...box.querySelectorAll(".banner:not(#banner-lost)")].forEach((b) => b.remove());
  if (!s.package.setup) box.append(el("div", { class: "banner warn" },
    el("span", { class: "grow", text: "Setup is not complete: the game needs Java " + (s.package.javaRequired || "") + " and Minecraft " + (s.package.minecraft || "") + "." }),
    busy ? el("span", {}, el("span", { class: "spinner" }), " setting up...")
      : el("button", { class: "btn mini primary", type: "button", text: "Set up now", onclick: runSetup })));
}

async function runSetup(loaders) {
  const body = Array.isArray(loaders) ? { loaders } : {};
  const job = await startJob("POST", "setup", body);
  if (job) openJob(job.id);
}

const checksState = { data: null, loading: false, at: 0 };

async function loadChecks() {
  if (state.signin || checksState.loading) return;
  checksState.loading = true;
  try {
    checksState.data = await api("GET", "checks");
    checksState.at = Date.now();
    renderChecks();
    renderOnboard();
  } catch (e) {
    $("checks").replaceChildren(el("p", { class: "error", text: e.message }));
  } finally {
    checksState.loading = false;
  }
}

const CHECK_ICON = { ok: "✓", info: "i", warn: "!", error: "✕" };

function checkAction(c, bot) {
  const a = c.action;
  if (!a) return null;
  let label = null;
  let fn = null;
  if (a === "setup") {
    label = "Set up";
    fn = () => runSetup();
  } else if (a === "login" && bot) {
    label = "Log in";
    fn = () => openLogin(bot);
  } else if (a === "andy-login") {
    label = "Sign in";
    fn = () => openAndyLogin();
  } else if (a.startsWith("install:")) {
    label = "Install";
    fn = async () => {
      const text = /^npm /.test(c.fix || "")
        ? "Runs `" + c.fix + "` on this machine as a global npm install."
        : (c.fix || "Downloads the agent") + ". Replaces any previous install.";
      if (!await confirmDialog("Install " + a.slice(8) + "?", text, "Install")) return;
      const job = await startJob("POST", "install", { provider: a.slice(8) });
      if (job) openJob(job.id);
    };
  } else if (a.startsWith("config:") && bot) {
    label = "Open";
    fn = () => openConfig(bot, a.slice(7));
  } else if (a.startsWith("signin:") && bot) {
    label = "Sign in";
    fn = () => agentSignIn(bot, a.slice(7));
  } else if (a.startsWith("mods:") && window.modsPage) {
    label = "Open mods";
    fn = () => window.modsPage.open(a.slice(5));
  }
  return label ? el("button", { class: "btn mini " + (c.level === "error" ? "primary" : ""), type: "button", text: label, onclick: fn }) : null;
}

async function agentSignIn(bot, role, provider, method) {
  if (!await confirmDialog("Sign in to the agent?", "Opens a browser on the computer running mindcraft web. Finish sign-in there while this page tracks progress.", "Sign in")) return null;
  const job = await startJob("POST", "bots/" + encodeURIComponent(bot) + "/agent/signin", { role, provider, method });
  if (job) openJob(job.id);
  return job;
}

function checkRow(c, bot) {
  return el("div", { class: "check-row " + c.level },
    el("span", { class: "ic", text: CHECK_ICON[c.level] || "·" }),
    el("div", {}, el("div", { class: "ct", text: c.title }),
      c.detail ? el("div", { class: "cd", text: c.detail }) : null,
      c.fix && c.level !== "ok" ? el("div", { class: "cf" }, /^(npm|https?:)/.test(c.fix) ? el("code", { text: c.fix }) : c.fix) : null),
    checkAction(c, bot) || el("span"));
}

function checkList(list, bot, title) {
  const order = { error: 0, warn: 1, info: 2, ok: 3 };
  const sorted = [...list].sort((a, b) => order[a.level] - order[b.level]);
  const bad = sorted.filter((c) => c.level !== "ok");
  const ok = sorted.filter((c) => c.level === "ok");
  const counts = ["error", "warn"].map((l) => [l, list.filter((c) => c.level === l).length]).filter(([, n]) => n);
  return el("div", { class: "checks" },
    title ? el("h3", {}, title, " ", ...counts.map(([l, n]) => el("span", { class: "badge " + l, text: n + " " + (l === "error" ? "to fix" : "to check") })),
      !counts.length ? el("span", { class: "badge ok", text: "ready" }) : null) : null,
    ...bad.map((c) => checkRow(c, bot)),
    ok.length ? el("details", { class: "okfold" }, el("summary", { text: ok.length + " passed" }), ...ok.map((c) => checkRow(c, bot))) : null);
}

function renderChecks() {
  const d = checksState.data;
  if (!d) return;
  const parts = [checkList(d.package, null, "Package")];
  for (const [name, list] of Object.entries(d.bots)) parts.push(checkList(list, name, name));
  $("checks").replaceChildren(...parts);
}

function renderAndy(andy) {
  const pill = $("andy-pill");
  const pillText = $("andy-pill-text");
  const body = $("andy-body");
  const acts = $("andy-actions");
  if (!pill || !body || !acts) return;
  const info = andy || { signedIn: false, origin: "https://andy.mindcraft-ce.com" };
  const busy = busyKeys().has("andy-login");
  const key = JSON.stringify([info, busy]);
  if (body.dataset.key === key) return;
  body.dataset.key = key;

  const who = info.username || info.email || info.accountId || "Mindcraft CE";
  pill.className = "andy-pill" + (info.signedIn ? " ok" : "");
  pillText.textContent = info.signedIn ? ("Andy: " + who) : (busy ? "Signing in..." : "Sign in · Andy API");
  pill.onclick = info.signedIn
    ? () => {
        setTab("overview");
        $("andy-card").scrollIntoView({ behavior: "smooth", block: "nearest" });
      }
    : () => openAndyLogin();

  acts.replaceChildren();
  if (busy) {
    acts.append(el("span", { class: "sub" }, el("span", { class: "spinner" }), " signing in"));
  } else if (info.signedIn) {
    acts.append(
      el("button", { class: "btn mini ghost", type: "button", text: "Refresh", onclick: async () => {
        try {
          await api("GET", "andy/auth?refresh=1");
          toast("Refreshed Andy API account.");
          refresh();
          loadChecks();
          if (window.refreshAndyAuth) window.refreshAndyAuth();
        } catch (e) { toast(e.message, true); }
      } }),
      el("button", { class: "btn mini", type: "button", text: "Sign out", onclick: async () => {
        try {
          await api("POST", "andy/logout");
          toast("Signed out of Andy API.");
          refresh();
          loadChecks();
          if (window.refreshAndyAuth) window.refreshAndyAuth();
        } catch (e) { toast(e.message, true); }
      } }),
    );
  } else {
    acts.append(el("button", { class: "btn mini primary", type: "button", text: "Sign in", onclick: () => openAndyLogin() }));
  }

  if (info.signedIn) {
    const rows = [
      el("dt", { text: "Status" }), el("dd", {}, el("span", { class: "badge ok", text: "signed in" })),
      el("dt", { text: "Account" }), el("dd", { text: who + (info.email && info.email !== who ? " (" + info.email + ")" : "") }),
    ];
    if (info.tier) rows.push(el("dt", { text: "Tier" }), el("dd", { text: info.tier }));
    rows.push(el("dt", { text: "Endpoint" }), el("dd", { text: info.origin || "https://andy.mindcraft-ce.com" }));
    body.replaceChildren(
      el("dl", { class: "facts" }, ...rows),
      el("p", { class: "muted small andy-note", text: "Primary cloud provider. Shared automatically by every bot using Andy API (OAuth refreshes tokens automatically)." }),
    );
  } else {
    body.replaceChildren(
      el("p", { class: "muted small andy-desc", text: "Andy API is the default cloud provider. Sign in with Mindcraft CE (OAuth) for account limits and 0.25x data-sharing bonuses, or run anonymously with lower limits." }),
      el("div", { class: "row wrap" },
        el("span", { class: "badge warn", text: "anonymous" }),
        el("span", { class: "grow" }),
        el("button", { class: "btn mini primary", type: "button", text: "Sign in with Mindcraft CE", disabled: busy, onclick: () => openAndyLogin() })),
    );
  }
}

function renderOnboard() {
  const s = state.status;
  if (!s) return;
  const p = s.package;
  const bots = s.bots;
  const first = bots[0];
  const botChecks = (name) => (checksState.data && checksState.data.bots[name]) || [];
  const modelBad = (name) => botChecks(name).some((c) => c.level === "error" && /:(key|acp|model|url)$/.test(c.id));
  const needsAndyLogin = (name) => botChecks(name).some((c) => c.id === "llm:auth" && c.action === "andy-login");
  const anyStarted = bots.some((b) => b.state !== "stopped" && b.state !== "failed");
  const steps = [
    { t: "Set up the game", d: "Java " + (p.javaRequired || "") + " and Minecraft " + (p.minecraft || "") + " through HeadlessMc.", done: p.setup,
      b: () => el("button", { class: "btn mini primary", type: "button", text: "Set up", disabled: busyKeys().has("setup"), onclick: runSetup }) },
    { t: "Add a bot", d: "Each bot is its own Minecraft client — online (Microsoft) or offline for a local offline server.", done: bots.length > 0,
      b: () => el("div", { class: "row wrap" },
        el("button", { class: "btn mini primary", type: "button", text: "Add bot", onclick: () => openAdd() }),
        el("button", { class: "btn mini", type: "button", text: "Add offline bot", onclick: () => openAdd({ offline: true }) })) },
    {
      t: "Log it in",
      d: "Sign in with Microsoft, or switch a bot to offline for an offline-mode server.",
      done: bots.length > 0 && bots.every((b) => b.account || b.offline),
      b: () => {
        const b = bots.find((x) => !x.account && !x.offline);
        return b ? el("div", { class: "row wrap" },
          el("button", { class: "btn mini primary", type: "button", text: "Log in " + b.name, onclick: () => openLogin(b.name) }),
          el("button", { class: "btn mini", type: "button", text: "Use offline", onclick: () => setBotOffline(b.name, true) })) : null;
      },
    },
    {
      t: "Connect AI (Andy API)",
      d: "Sign in to Mindcraft CE for Andy API (primary cloud), or pick another provider / local model.",
      done: bots.length > 0 && !!checksState.data && bots.every((b) => !modelBad(b.name) && (!needsAndyLogin(b.name) || anyStarted)),
      b: () => {
        if (!first) return null;
        const target = bots.find((b) => modelBad(b.name) || needsAndyLogin(b.name)) || first;
        return el("div", { class: "row wrap" },
          needsAndyLogin(target.name) ? el("button", { class: "btn mini primary", type: "button", text: "Sign in to Andy API", onclick: () => openAndyLogin() }) : null,
          el("button", { class: "btn mini" + (needsAndyLogin(target.name) ? "" : " primary"), type: "button", text: "Configure", onclick: () => openConfig(target.name) }));
      },
    },
    { t: "Start it", d: "It joins its server and keeps running when you close this page.", done: anyStarted,
      b: () => first ? el("button", { class: "btn mini green", type: "button", text: "Start " + first.name, onclick: () => startJob("POST", "bots/" + first.name + "/start") }) : null },
  ];
  const now = steps.findIndex((x) => !x.done);
  const box = $("onboard");
  const key = JSON.stringify([steps.map((x) => x.done), now, bots.map((b) => [b.name, b.offline, b.account]), !!(p.andy && p.andy.signedIn), busyKeys().has("setup")]);
  if (box.dataset.key === key) return;
  box.dataset.key = key;
  box.hidden = now < 0;
  if (now < 0) return;
  $("onboard-sub").textContent = steps.filter((x) => x.done).length + " of " + steps.length + " done";
  $("steps").replaceChildren(...steps.map((x, i) => el("li", { class: x.done ? "done" : i === now ? "now" : "" },
    el("div", { class: "t", text: x.t }), el("p", { text: x.d }), !x.done && i === now ? x.b() : null)));
}

function renderSetup(p) {
  const busy = busyKeys().has("setup");
  const key = JSON.stringify([p.loaders, p.setup, busy]);
  const box = $("setup-loaders");
  if (box.dataset.key === key) return;
  box.dataset.key = key;
  const boxes = (p.loaders || []).map((l) => el("label", { class: "check" },
    el("input", { type: "checkbox", value: l.name, checked: !l.installed || null }),
    l.name + " " + l.version + (l.installed ? " (installed)" : "")));
  box.replaceChildren(...boxes);
  $("setup-actions").replaceChildren(busy ? el("span", { class: "sub" }, el("span", { class: "spinner" }), " running")
    : el("button", { class: "btn mini primary", type: "button", text: p.setup ? "Run setup again" : "Run setup",
      onclick: () => runSetup([...box.querySelectorAll("input:checked")].map((i) => i.value)) }));
}

function fmtDuration(sec) {
  if (sec === null || sec === undefined) return "-";
  if (sec < 60) return sec + " s";
  const m = Math.floor(sec / 60);
  if (m < 60) return m + " min";
  const h = Math.floor(m / 60);
  if (h < 48) return h + " h " + (m % 60) + " min";
  return Math.floor(h / 24) + " d " + (h % 24) + " h";
}

function stateBadge(st) {
  return el("span", { class: "badge " + st, text: st });
}

// reuse unchanged cells so clicks aren't interrupted while polling
function patchCells(tr, cells) {
  cells.forEach(([key, build], i) => {
    const old = tr.cells[i];
    if (old && old.dataset.key === key) return;
    const td = build();
    td.dataset.key = key;
    if (old) old.replaceWith(td);
    else tr.append(td);
  });
}

function botCells(b, isBusy) {
  const alive = b.state !== "stopped" && b.state !== "failed";
  const needsLogin = !b.account && !b.offline;
  const cost = b.today ? b.today + (b.session ? " (session " + b.session + ")" : "") : "-";
  const doing = [b.action, b.objective].filter(Boolean).join(" - ");
  const uptime = fmtDuration(b.uptimeSeconds);
  const sub = [b.loader, b.memory, b.api ? "API " + b.api : null].filter(Boolean).join(" - ");
  const actions = () => {
    const acts = el("div", { class: "row-actions" });
    if (isBusy) acts.append(el("span", { class: "sub" }, el("span", { class: "spinner" }), " working"));
    const btn = (text, fn, cls, title) => el("button", { class: "btn mini " + (cls || ""), type: "button", text, title, disabled: isBusy, onclick: fn });
    if (alive) {
      acts.append(btn("Stop", () => startJob("POST", "bots/" + b.name + "/stop")));
      acts.append(btn("Restart", () => startJob("POST", "bots/" + b.name + "/restart")));
      if (b.dashboard) acts.append(el("button", { class: "btn mini", type: "button", text: "Dashboard", title: "The bot's own dashboard (" + b.dashboard + ")", onclick: () => openDashboard(b.name) }));
      if (b.dashboard) acts.append(el("button", { class: "btn mini", type: "button", text: "Share data", title: "Share this bot's recorded sessions for training", onclick: () => openShare(b.name, "share") }));
      if (b.dashboard) acts.append(el("button", { class: "btn mini", type: "button", text: "Auto-share", title: "Share every future session automatically", onclick: () => openShare(b.name, "auto") }));
    } else {
      acts.append(btn("Start", () => startJob("POST", "bots/" + b.name + "/start"), needsLogin ? "" : "primary", needsLogin ? "Log in first" : null));
    }
    if (!b.offline) acts.append(btn(needsLogin ? "Log in" : "Re-login", () => openLogin(b.name), needsLogin ? "primary" : ""));
    if (!alive && needsLogin) acts.append(btn("Use offline", () => setBotOffline(b.name, true), "", "Use an offline account instead of Microsoft login"));
    acts.append(el("button", { class: "btn mini", type: "button", text: "Logs", onclick: () => showLogs(b.name, "client") }));
    const n = window.modsPage ? window.modsPage.count(b.name) : null;
    acts.append(el("button", { class: "btn mini", type: "button", title: b.name + "'s mods", "aria-label": "Mods of " + b.name + (n ? " (" + n + ")" : ""), onclick: () => window.modsPage && window.modsPage.open(b.name) },
      "Mods", n ? el("span", { class: "count", text: String(n) }) : null));
    acts.append(el("button", { class: "btn mini", type: "button", text: "Configure", onclick: () => openConfig(b.name) }));
    acts.append(btn("Remove", () => removeBot(b.name, alive), "danger"));
    return el("td", { "data-label": "" }, acts);
  };
  return [
    [sub, () => el("td", { class: "first", "data-label": "Bot" }, el("div", {}, el("div", { class: "bot-name", text: b.name }), el("div", { class: "sub", text: sub })))],
    [JSON.stringify([b.state, b.budgetPaused, b.budget, b.reason, b.modProblems]), () => el("td", { "data-label": "State" }, el("div", {}, stateBadge(b.state),
      b.budgetPaused ? el("div", { class: "sub", text: b.budget }) : null,
      b.reason ? el("div", { class: "reason", text: b.reason }) : null,
      b.modProblems ? el("div", { class: "reason link", title: "It will not start until these are switched off or removed", text: b.modProblems + " mod" + (b.modProblems === 1 ? "" : "s") + " cannot load",
        onclick: () => window.modsPage && window.modsPage.open(b.name) }) : null))],
    [JSON.stringify([b.account, b.offline]), () => el("td", { "data-label": "Account" }, b.account ? el("span", { text: b.account }) : b.offline ? el("span", { class: "badge info plain", text: "offline" }) : el("span", { class: "muted", text: "not logged in" }))],
    [JSON.stringify([b.connected, b.health]), () => el("td", { "data-label": "Connected" }, b.connected === "yes" ? el("span", { class: "badge running plain", text: "yes" + (b.health ? " - ♥ " + b.health : "") })
      : el("span", { class: "muted", text: b.connected === "no" ? "no" : "-" }))],
    [doing, () => el("td", { "data-label": "Doing" }, el("div", { class: "objective", title: doing, text: doing || "-" }))],
    [cost, () => el("td", { "data-label": "Today", text: cost })],
    [uptime, () => el("td", { "data-label": "Uptime", text: uptime })],
    [String(b.restarts || 0), () => el("td", { "data-label": "Restarts", text: String(b.restarts || 0) })],
    [JSON.stringify([alive, needsLogin, b.offline, !!b.dashboard, isBusy, window.modsPage ? window.modsPage.count(b.name) : null]), actions],
  ];
}

function renderBots(s) {
  const box = $("bots");
  const busy = busyKeys();
  if (!s.bots.length) {
    if (box.dataset.mode !== "empty") {
      box.dataset.mode = "empty";
      box.replaceChildren(el("div", { class: "empty" }, el("p", { text: "No bots yet." }),
        el("div", { class: "row wrap center" },
          el("button", { class: "btn primary", type: "button", text: "Add your first bot", onclick: () => openAdd() }),
          el("button", { class: "btn", type: "button", text: "Add offline bot", onclick: () => openAdd({ offline: true }) }))));
    }
  } else {
    let table = box.querySelector("table.bots");
    if (box.dataset.mode !== "table" || !table) {
      box.dataset.mode = "table";
      table = el("table", { class: "bots" },
        el("thead", {}, el("tr", {}, ["Bot", "State", "Account", "Connected", "Doing", "Today", "Uptime", "Restarts", ""].map((h) => el("th", { text: h })))),
        el("tbody"));
      box.replaceChildren(table);
    }
    const body = table.tBodies[0];
    const old = new Map([...body.rows].map((r) => [r.dataset.bot, r]));
    let prev = null;
    for (const b of s.bots) {
      let tr = old.get(b.name);
      old.delete(b.name);
      if (!tr) tr = el("tr", { dataset: { bot: b.name } });
      patchCells(tr, botCells(b, busy.has("bot:" + b.name)));
      const at = prev ? prev.nextSibling : body.firstChild;
      if (at !== tr) body.insertBefore(tr, at);
      prev = tr;
    }
    old.forEach((r) => r.remove());
  }
  const anyStopped = s.bots.some((b) => b.state === "stopped" || b.state === "failed");
  const anyAlive = s.bots.some((b) => b.state !== "stopped" && b.state !== "failed");
  $("start-all").disabled = !anyStopped;
  $("stop-all").disabled = !anyAlive;
}

async function setBotOffline(name, offline) {
  try {
    toast(outputText(await api("POST", "bots/" + encodeURIComponent(name) + "/offline", { offline })));
    refresh();
    loadChecks();
  } catch (e) {
    toast(e.message, true);
  }
}

async function setServerOfflineMode(offlineMode) {
  try {
    toast(outputText(await api("POST", "server/mode", { offlineMode })));
    refresh();
  } catch (e) {
    toast(e.message, true);
  }
}

async function removeBot(name, alive) {
  if (alive) return toast(name + " is running; stop it first.", true);
  if (!await confirmDialog("Remove " + name + "?", "This deletes bots/" + name + "/ (game folder, config, logs, memory) and its Minecraft account login. It cannot be undone.", "Remove " + name)) return;
  try {
    toast(outputText(await api("POST", "bots/" + name + "/remove", { confirm: true })));
  } catch (e) {
    toast(e.message, true);
  }
  refresh();
}

async function openDashboard(name) {
  const w = window.open("about:blank", "_blank");
  try {
    const r = await api("POST", "bots/" + name + "/dashboard");
    if (w) {
      w.opener = null;
      w.location.href = r.url;
    } else {
      window.location.href = r.url;
    }
  } catch (e) {
    if (w) w.close();
    toast(e.message, true);
  }
}

function fmtBytes(n) {
  if (n < 1024) return n + " B";
  if (n < 1024 * 1024) return Math.round(n / 1024) + " KB";
  return (n / 1024 / 1024).toFixed(1) + " MB";
}

async function openShare(name, mode) {
  const d = $("dlg-share");
  const auto = mode === "auto";
  const base = "bots/" + name + "/training";
  const f = { picked: new Set(), others: null, inc: null, adult: false, terms: false, all: false, busy: false };
  let st = null;
  const msg = (text, ok) => {
    const m = $("share-msg");
    m.textContent = text || "";
    m.className = "small " + (text ? (ok ? "ok" : "bad") : "");
  };
  const ready = () => f.adult && f.terms && f.others !== null && (auto ? f.all : f.picked.size > 0);
  const options = () => Object.assign({ othersAgreed: f.others === true }, f.inc);
  const consent = () => ({ adult: f.adult, providerTerms: f.terms, understandsAll: f.all });
  const check = (text, checked, onchange, disabled) => el(
    "label",
    { class: "tr-row" },
    el("input", {
      type: "checkbox",
      checked: checked || null,
      disabled: disabled || null,
      onchange: (e) => {
        onchange(e.target.checked);
        renderActions();
      },
    }),
    el("span", {}, text),
  );
  const radio = (text, value) => el(
    "label",
    { class: "tr-row" },
    el("input", {
      type: "radio",
      name: "share-others",
      checked: f.others === value || null,
      onchange: () => {
        f.others = value;
        renderActions();
      },
    }),
    el("span", {}, text),
  );
  const run = async (fn) => {
    f.busy = true;
    renderActions();
    msg("");
    try {
      await fn();
    } catch (e) {
      msg(e.message, false);
    }
    f.busy = false;
    renderActions();
  };

  function render() {
    const body = $("share-body");
    if (!st) return;
    const kids = [el("p", { class: "muted small", text: "Shared sessions help us train and evaluate Minecraft agent models. They hold every LLM call " +
      "of the session (prompts, tool calls, replies), the bot's events and, if you include them, the vision frames. Secrets, your home " +
      "folder, the server address, emails and IPs are removed first. The data may be published as an open dataset later. You can delete " +
      "everything you shared at any time." })];
    kids.push(el("div", { class: "tr-h", text: "Recording" }),
      check("Record sessions for sharing (saved on this computer only, under mindcraft/traces/)", st.capture, (on) => run(async () => {
        st = await api("POST", base + "/capture", { on });
        render();
      })));
    if (st.blockedReason) kids.push(el("p", { class: "error small", text: "Training capture is off for this session: " + st.blockedReason + "." }));
    if (!auto) {
      kids.push(el("div", { class: "tr-h", text: "Sessions" }));
      if (!(st.sessions || []).length) kids.push(el("p", { class: "muted small", text: "No recorded sessions yet." }));
      for (const x of st.sessions || []) {
        const bits = [new Date(x.startedAt).toLocaleString(), x.calls + " calls", fmtBytes(x.bytes)];
        if (x.decisions) bits.splice(2, 0, x.decisions + " decisions");
        if (x.id === st.current) bits.push("this session (still recording)");
        if ((st.uploads || []).some((u) => u.sessionId === x.id)) bits.push("shared");
        if (x.truncated) bits.push("cut at the size limit");
        if (!x.shareable) bits.push("can't be shared: " + (x.notShareableReason || ""));
        bits.push((x.endpoints || []).map((e) => e.role + " " + e.model).join(", "));
        kids.push(check(bits.join(" - "), f.picked.has(x.id), (on) => on ? f.picked.add(x.id) : f.picked.delete(x.id), !x.shareable));
      }
    }
    kids.push(el("div", { class: "tr-h", text: "Other players" }),
      el("p", { class: "small", text: "Do you have permission from the other players in " + (auto ? "your future sessions" : "these sessions") + " to share their chat messages?" }),
      radio("Yes: keep their names and messages as they are.", true),
      radio("No: replace every player name (theirs and the bot's) with a made-up username, in the text and in the vision frames. " +
        "Real-screen screenshots can't be redrawn, so those frames are left out.", false));
    kids.push(el("div", { class: "tr-h", text: "Include" }),
      check("Vision frames", f.inc.includeImages, (v) => { f.inc.includeImages = v; }),
      check("Output of the web and workspace tools", f.inc.includeToolOutput, (v) => { f.inc.includeToolOutput = v; }),
      check("Voice transcripts of other players", f.inc.includeVoice, (v) => { f.inc.includeVoice = v; }));
    kids.push(el("div", { class: "tr-h", text: "Your providers" }));
    for (const e of st.endpoints || []) {
      kids.push(el("div", { class: "tr-ep" + (e.restricted ? " restricted" : "") },
        el("span", { class: "muted", text: e.role }), el("span", { text: e.provider + " - " + e.model + " - " + e.host }),
        e.restricted ? el("a", { href: e.termsUrl, target: "_blank", rel: "noopener noreferrer", text: e.vendor + " restricts training ↗" }) : null));
    }
    kids.push(el("div", { class: "tr-warn" }, el("b", { text: "Read this. " }), st.warning));
    kids.push(el("div", { class: "tr-h", text: "Confirm" }),
      check(el("b", { text: "I am 18 or older." }), f.adult, (v) => { f.adult = v; }),
      check(el("b", { text: "I am sure that the settings used in " + (auto ? "my future sessions" : "these sessions") +
        " do not violate the training data rules of any provider I used." }), f.terms, (v) => { f.terms = v; }));
    if (auto) {
      kids.push(el("div", { class: "tr-warn" }, el("b", { text: "You are about to share ALL of your future sessions, not just this one. " }),
        "Every session from now on will be uploaded automatically when it ends, until you turn this off. You will not be asked again " +
        "for each one. Auto-share turns itself off if you change any model, provider or endpoint."),
        check(el("b", { text: "I understand that all future sessions will be shared." }), f.all, (v) => { f.all = v; }));
    }
    kids.push(el("div", { class: "tr-h", text: "Your shared data" }),
      el("p", { class: "muted small", text: (st.uploads || []).length + " uploads" + (st.contributor ? " - contributor id " + st.contributor : "") +
        (!st.uploadConfigured ? " - no upload server is set (training.uploadUrl), so sessions can only be exported" : "") }));
    if ((st.uploads || []).length) {
      kids.push(el("div", { class: "row" }, el("button", {
        class: "btn mini danger",
        type: "button",
        text: "Delete all my shared data",
        onclick: async () => {
          if (!await confirmDialog("Delete your shared data?", "This deletes everything you shared from " + name + ", on the server too, and turns auto-share off.", "Delete")) return;
          run(async () => {
            st = await api("POST", base + "/delete");
            render();
            msg("your shared data was deleted", true);
          });
        },
      })));
    }
    body.replaceChildren(...kids);
    renderActions();
  }

  function renderActions() {
    const acts = $("share-actions");
    const one = f.picked.size === 1 && f.others !== null;
    const first = [...f.picked][0];
    const btn = (text, cls, disabled, fn, title) => el("button", { class: "btn " + cls, type: "button", text, title, disabled: disabled || f.busy || null, onclick: fn });
    const kids = [el("button", { class: "btn ghost", type: "button", text: "Close", onclick: () => d.close() })];
    if (st && !auto) {
      kids.push(btn("Export", "", !one, () => run(async () => {
        const res = await fetch("/api/" + base + "/export", {
          method: "POST",
          credentials: "same-origin",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ session: first, options: options() }),
        });
        if (!res.ok) throw new Error(((await res.json().catch(() => null)) || {}).error || ("HTTP " + res.status));
        const url = URL.createObjectURL(await res.blob());
        const a = el("a", { href: url, download: name + "-trace-" + first + ".zip" });
        document.body.append(a);
        a.click();
        a.remove();
        setTimeout(() => URL.revokeObjectURL(url), 5000);
        msg("exported; nothing was sent", true);
      }), "Save the scrubbed bundle as a file; nothing is sent"));
      kids.push(btn("Share " + f.picked.size, "primary", !ready() || !st.uploadConfigured, () => run(async () => {
        const res = await api("POST", base + "/share", { sessions: [...f.picked], options: options(), consent: consent() });
        const vals = Object.values(res || {});
        const ok = vals.filter((v) => v === "uploaded").length;
        msg(ok + " of " + vals.length + " uploaded" + (ok < vals.length ? " - " + vals.filter((v) => v !== "uploaded").join("; ") : ""), ok === vals.length);
        f.picked.clear();
        st = await api("GET", base);
        render();
      })));
    }
    if (st && auto) {
      kids.push(st.autoShare
        ? btn("Turn auto-share off", "danger", false, () => run(async () => {
          st = await api("POST", base + "/autoshare", { enable: false });
          render();
          msg("auto-share is off", true);
        }))
        : btn("Turn on auto-share", "danger", !ready() || !st.uploadConfigured, () => run(async () => {
          st = await api("POST", base + "/autoshare", { enable: true, options: options(), consent: consent() });
          render();
          msg("auto-share is on", true);
        })));
    }
    acts.replaceChildren(...kids);
  }

  $("share-title").textContent = (auto ? "Auto-share" : "Share") + " training data - " + name;
  $("share-body").replaceChildren(el("p", { class: "muted small", text: "Loading..." }));
  $("share-actions").replaceChildren(el("button", { class: "btn ghost", type: "button", text: "Close", onclick: () => d.close() }));
  msg("");
  d.showModal();
  try {
    st = await api("GET", base);
    f.inc = Object.assign({}, st.defaults);
    render();
  } catch (e) {
    msg(e.message, false);
  }
}

function renderServer(sv) {
  const box = $("server");
  const acts = $("server-actions");
  const busy = busyKeys().has("server");
  if (!sv || !sv.type) {
    if (box.dataset.mode === "add") return;
    box.dataset.mode = "add";
    box.dataset.key = "";
    acts.replaceChildren();
    const form = el("form", { class: "form" },
      el("p", { class: "muted small", text: "Optional: a Minecraft server on this machine for your bots, installed through HeadlessMc into server/. It listens on 127.0.0.1 without a whitelist unless you make it public. A Fabric or NeoForge server gets the mod library's server mods at every start." }),
      el("div", { class: "row2" },
        el("label", {}, "Type", el("select", { name: "type" }, el("option", { value: "vanilla", text: "Vanilla" }), el("option", { value: "fabric", text: "Fabric" }), el("option", { value: "neoforge", text: "NeoForge" }))),
        el("label", {}, "Port", el("input", { name: "port", type: "number", min: 1, max: 65535, value: 25565 }))),
      el("label", { class: "check" }, el("input", { type: "checkbox", name: "offlineMode" }), "Offline mode (online-mode=false; lets offline bots join)"),
      el("label", { class: "check" }, el("input", { type: "checkbox", name: "public" }), "Public: listen on every network interface"),
      el("div", { class: "row end" }, el("button", { class: "btn primary", type: "submit", text: "Install server" })));
    form.addEventListener("submit", async (ev) => {
      ev.preventDefault();
      const f = new FormData(form);
      const job = await startJob("POST", "server", { type: f.get("type"), port: Number(f.get("port")), offlineMode: f.get("offlineMode") === "on", public: f.get("public") === "on" });
      if (job) openJob(job.id);
    });
    box.replaceChildren(form);
    return;
  }
  const key = JSON.stringify(sv) + busy + (window.modsPage ? window.modsPage.count("@server") : "");
  if (box.dataset.mode === "show" && box.dataset.key === key) return;
  box.dataset.mode = "show";
  box.dataset.key = key;
  const running = sv.state === "running";
  acts.replaceChildren();
  acts.append(el("button", { class: "btn mini", type: "button", text: "Logs", onclick: () => showLogs("@server", "console") }));
  if (running) acts.append(el("button", { class: "btn mini", type: "button", text: "Stop", disabled: busy, onclick: () => startJob("POST", "server/stop") }));
  else acts.append(el("button", { class: "btn mini primary", type: "button", text: "Start", disabled: busy || !sv.eulaAccepted, title: sv.eulaAccepted ? null : "Accept the EULA first", onclick: () => startJob("POST", "server/start") }));
  const sn = window.modsPage ? window.modsPage.count("@server") : null;
  if (sv.type !== "vanilla") acts.append(el("button", { class: "btn mini", type: "button", title: "The server's mods", "aria-label": "Mods of the server" + (sn ? " (" + sn + ")" : ""), onclick: () => window.modsPage && window.modsPage.open("@server") },
    "Mods", sn ? el("span", { class: "count", text: String(sn) }) : null));
  if (!running) acts.append(el("button", { class: "btn mini danger", type: "button", text: "Remove", disabled: busy, onclick: removeServer }));
  const facts = el("dl", { class: "facts" },
    el("dt", { text: "State" }), el("dd", {}, busy ? el("span", {}, el("span", { class: "spinner" }), " working") : stateBadge(sv.state)),
    el("dt", { text: "Type" }), el("dd", { text: sv.type + (sv.version ? " " + sv.version : "") }),
    el("dt", { text: "Address" }), el("dd", { text: (sv.address || ("127.0.0.1:" + sv.port)) + (sv.public ? " (public)" : " (this machine only)") }),
    el("dt", { text: "Mode" }), el("dd", {},
      el("span", { class: "row wrap" },
        el("span", { class: "badge plain " + (sv.onlineMode === false ? "info" : "ok"), text: sv.onlineMode === false ? "offline (online-mode=false)" : "online (Microsoft accounts)" }),
        el("button", {
          class: "btn mini",
          type: "button",
          text: sv.onlineMode === false ? "Switch to online" : "Switch to offline",
          disabled: busy || running,
          title: running ? "Stop the server first" : null,
          onclick: () => setServerOfflineMode(sv.onlineMode !== false),
        }))),
    el("dt", { text: "EULA" }), el("dd", { text: sv.eulaAccepted ? "accepted" : "not accepted" }));
  const parts = [facts];
  if (sv.modProblems && sv.modProblems.length) {
    parts.push(el("div", { class: "banner bad col" },
      el("strong", { text: "The server will not start: " + sv.modProblems.length + " mod" + (sv.modProblems.length === 1 ? "" : "s") + " cannot load" }),
      el("ul", { class: "left-out" }, ...sv.modProblems.map((p) => el("li", { text: p }))),
      el("div", { class: "row end" }, el("button", { class: "btn mini primary", type: "button", text: "Open mods", onclick: () => window.modsPage && window.modsPage.open("@server") }))));
  }
  if (sv.version && sv.packVersion && sv.version !== sv.packVersion) {
    const upd = el("button", { class: "btn primary", type: "button", text: "Update loader", disabled: busy || running, title: running ? "Stop the server first" : null });
    upd.addEventListener("click", updateServerLoader);
    parts.push(el("div", { class: "banner warn" }, el("span", { class: "grow", text: "The server runs " + sv.type + " " + sv.version + "; the package has " + sv.packVersion +
      ". Mods that need the newer one are left out until you update it (the world stays)." }), upd));
  }
  if (!sv.eulaAccepted) {
    const cb = el("input", { type: "checkbox", id: "eula-check" });
    const accept = el("button", { class: "btn primary", type: "button", text: "Accept EULA", disabled: true });
    cb.addEventListener("change", () => { accept.disabled = !cb.checked; });
    accept.addEventListener("click", async () => {
      accept.disabled = true;
      try {
        toast(outputText(await api("POST", "server/eula", { accept: true })));
      } catch (e) {
        toast(e.message, true);
      }
      refresh();
    });
    parts.push(el("div", { class: "banner warn" },
      el("label", { class: "check" }, cb, el("span", {}, "I have read and accept the ",
        el("a", { href: sv.eulaUrl || "https://aka.ms/MinecraftEULA", target: "_blank", rel: "noopener noreferrer", text: "Minecraft EULA" }), ".")),
      accept));
  }
  box.replaceChildren(...parts);
}

async function updateServerLoader() {
  if (!await confirmDialog("Update the server's loader?", "The server folder is moved to hmc/backup/ first (it stays there), the new loader installed, then its world, settings and mods copied back.", "Update")) return;
  const job = await startJob("POST", "server/update", { confirm: true });
  if (job) openJob(job.id);
}

async function removeServer() {
  if (!await confirmDialog("Remove the local server?", "Its folder, world included, moves to hmc/backup/ (nothing is deleted). Then you can add another, for example NeoForge instead of Fabric.", "Remove server")) return;
  try {
    toast(outputText(await api("POST", "server/remove", { confirm: true })));
  } catch (e) {
    toast(e.message, true);
  }
  refresh();
  if (window.modsPage) window.modsPage.reload();
}

function renderPackage(p) {
  const rows = [
    ["Version", (p.modVersion || "?") + " for Minecraft " + (p.minecraft || "?")],
    ["Loaders", (p.loaders || []).map((l) => l.name + " " + l.version + (l.installed ? "" : " (not installed)")).join(", ") || "-"],
    ["HeadlessMc", p.headlessmc || "-"],
    ["Java", "game: Java " + (p.javaRequired || "?") + " at " + (p.javaHome || "not set up") + "; this CLI: Java " + p.cliJava],
    ["Platform", p.platform],
    ["Folder", p.home],
  ];
  $("package").replaceChildren(...rows.flatMap(([k, v]) => [el("dt", { text: k }), el("dd", { text: v })]));
}

function renderWebInfo(w) {
  $("webinfo").replaceChildren(
    el("dt", { text: "Listening on" }), el("dd", { text: w.host + ":" + w.port }),
    el("dt", { text: "Access" }), el("dd", { text: w.token ? "token required (hmc/web.token)" : "this machine only (loopback, no token)" }),
    el("dt", { text: "Bots" }), el("dd", { text: "run under their own supervisors and keep running when you stop mindcraft web" }));
  $("signout").hidden = !w.token;
}

function openAdd(opts) {
  const d = $("dlg-add");
  const form = $("add-form");
  form.reset();
  if (form.elements.offline) form.elements.offline.checked = !!(opts && typeof opts === "object" && opts.offline === true);
  const loaders = (state.status && state.status.package.loaders) || [{ name: "fabric" }];
  form.elements.loader.replaceChildren(...loaders.map((l) => el("option", { value: l.name, text: l.name + (l.installed ? "" : " (installs first)") })));
  $("add-out").hidden = true;
  $("add-login").hidden = true;
  $("add-submit").disabled = false;
  d.showModal();
  form.elements.name.focus();
}

$("add-form").addEventListener("submit", async (ev) => {
  ev.preventDefault();
  const form = ev.target;
  const f = Object.fromEntries(new FormData(form));
  const body = { name: f.name.trim(), loader: f.loader, memory: f.memory.trim() || "3G", server: f.server.trim(), apiBind: f.apiBind.trim(), offline: form.elements.offline.checked };
  if (f.apiPort) body.apiPort = Number(f.apiPort);
  $("add-submit").disabled = true;
  const job = await startJob("POST", "bots", body, { quiet: true });
  if (!job) {
    $("add-submit").disabled = false;
    return;
  }
  track(job.id, (j) => {
    setOutput($("add-out"), j.lines.concat(j.error ? ["Error: " + j.error] : []));
    if (j.state === "done" && !body.offline) {
      $("add-login").hidden = false;
      $("add-login").onclick = () => {
        $("dlg-add").close();
        openLogin(body.name);
      };
    }
    if (j.state === "failed") $("add-submit").disabled = false;
  });
});

async function openLogin(name) {
  const job = await startJob("POST", "bots/" + name + "/login", {}, { quiet: true });
  if (job) openLoginDialog(job, "login");
}

async function openAndyLogin(baseUrl) {
  const body = baseUrl ? { baseUrl } : {};
  const job = await startJob("POST", "andy/login", body, { quiet: true });
  if (job) openLoginDialog(job, "andy-login");
}

function openLoginDialog(job, kindHint) {
  const d = $("dlg-login");
  d.dataset.job = job.id;
  const applyKind = (k, title) => {
    const isAndy = (k || kindHint) === "andy-login";
    $("login-title").textContent = title || (isAndy ? "Sign in to Mindcraft CE (Andy API)" : "Log in");
    $("login-hint").textContent = isAndy
      ? "Sign in with your Mindcraft CE account to connect Mindcraft Unleashed to Andy API. Every bot in this package shares this sign-in."
      : /^Log in research$/.test(title || "")
        ? "Sign in with a Microsoft account that owns Minecraft Java Edition. The research bot plays alone in its own world, so a playing bot's account works."
        : "Sign in with the Microsoft account that owns Minecraft Java Edition for this bot. Every bot that runs at the same time needs its own account.";
    if ($("login-wait-text")) $("login-wait-text").textContent = isAndy ? "Asking Mindcraft CE for a code..." : "Asking Microsoft for a code...";
    if ($("login-out-summary")) $("login-out-summary").textContent = isAndy ? "Sign-in output" : "HeadlessMc output";
    return isAndy;
  };
  applyKind(job.kind, job.title);
  $("login-url").href = "#";
  $("login-url").textContent = "";
  $("login-code").textContent = "";
  $("login-wait").hidden = false;
  $("login-code-box").hidden = true;
  $("login-result").hidden = true;
  $("login-out").textContent = "";
  $("login-cancel").onclick = () => api("POST", "jobs/" + job.id + "/cancel").catch((e) => toast(e.message, true));
  let finished = false;
  track(job.id, (j) => {
    if (d.dataset.job !== j.id) return;
    const andy = applyKind(j.kind, j.title);
    setOutput($("login-out"), j.lines);
    if (j.state === "running" && (j.loginCode || j.loginUrl)) {
      $("login-wait").hidden = true;
      $("login-code-box").hidden = false;
      const fallback = andy ? "https://auth.mindcraft-ce.com/device" : "https://www.microsoft.com/link";
      const validUrl = j.loginUrl && (andy ? /^https?:\/\//.test(j.loginUrl) : /^https:\/\//.test(j.loginUrl));
      const url = validUrl ? j.loginUrl : fallback;
      $("login-url").href = url;
      $("login-url").textContent = url.replace(/^https?:\/\/(www\.)?/, "").replace(/\?.*$/, "");
      $("login-code").textContent = j.loginCode || "(see the output below)";
    }
    $("login-cancel").hidden = j.state !== "running";
    if (j.state !== "running") {
      $("login-wait").hidden = true;
      $("login-code-box").hidden = true;
      const r = $("login-result");
      r.hidden = false;
      r.className = "device-result " + (j.state === "done" ? "ok" : "bad");
      const doneLine = andy
        ? (j.lines.filter((l) => /^Signed in to Andy API/.test(l)).pop() || "Signed in to Andy API.")
        : (j.lines.filter((l) => / plays as /.test(l)).pop() || "Logged in.");
      r.textContent = j.state === "done" ? doneLine
        : j.state === "cancelled" ? "Sign-in cancelled." : "Sign-in failed: " + (j.error || "see the output");
      if (!finished) {
        finished = true;
        if (andy && j.state === "done") {
          refresh();
          loadChecks();
          if (window.refreshAndyAuth) window.refreshAndyAuth();
        }
      }
    }
  });
  if (!d.open) d.showModal();
}

$("login-copy").addEventListener("click", async () => {
  try {
    await navigator.clipboard.writeText($("login-code").textContent);
    toast("Code copied");
  } catch (e) {
    toast("Copy failed; select the code instead", true);
  }
});

class EnvEditor {
  constructor(box, onChange) {
    this.box = box;
    this.onChange = onChange || (() => {});
    this.rows = [];
  }

  load(vars) {
    this.rows = vars.map((v) => ({
      name: v.name,
      secret: v.secret,
      set: v.set,
      orig: v.value,
      value: v.value,
      removed: false,
      fresh: false,
    }));
    this.draw();
  }

  addRow(name) {
    if (name && this.rows.some((r) => r.name === name && !r.removed)) {
      const input = this.box.querySelector('[data-name="' + name + '"]');
      if (input) input.focus();
      return;
    }
    this.rows.push({ name: name || "", secret: false, set: false, orig: null, value: "", removed: false, fresh: true });
    this.draw();
    const inputs = this.box.querySelectorAll(".env-new input");
    const last = inputs[inputs.length - (name ? 1 : 2)];
    if (last) last.focus();
  }

  draw() {
    const t = el("table", { class: "env-table" });
    if (!this.rows.length) {
      this.box.replaceChildren(el("p", { class: "muted small", text: "No variables yet." }));
      return;
    }
    this.rows.forEach((r) => {
      const changed = () => this.onChange();
      let nameCell;
      let valueInput;
      if (r.fresh) {
        const n = el("input", { value: r.name, placeholder: "NAME", "aria-label": "Variable name", spellcheck: "false" });
        n.addEventListener("input", () => {
          r.name = n.value.trim();
          r.secret = /key|token|secret|passw|credential|auth/i.test(r.name);
          valueInput.type = r.secret ? "password" : "text";
          changed();
        });
        nameCell = el("td", { class: "name" }, n);
        r.secret = /key|token|secret|passw|credential|auth/i.test(r.name);
      } else {
        nameCell = el("td", { class: "name", text: r.name });
      }
      valueInput = el("input", {
        type: r.secret ? "password" : "text",
        "data-name": r.name,
        autocomplete: "off",
        spellcheck: "false",
        placeholder: r.secret ? (r.set && !r.fresh ? "•••••• set - type to replace" : "value") : "",
        "aria-label": "Value of " + (r.name || "new variable"),
      });
      if (!r.secret || r.fresh || r.replaced) valueInput.value = r.value || "";
      valueInput.addEventListener("input", () => {
        r.value = valueInput.value;
        if (r.secret) r.replaced = true;
        changed();
      });
      const rm = el("button", { class: "btn mini " + (r.removed ? "" : "danger"), type: "button", text: r.removed ? "Undo" : "Remove" });
      rm.addEventListener("click", () => {
        if (r.fresh) this.rows.splice(this.rows.indexOf(r), 1);
        else r.removed = !r.removed;
        this.draw();
        changed();
      });
      valueInput.disabled = r.removed;
      t.append(el("tr", { class: r.fresh ? "env-new" : (r.removed ? "muted" : "") }, nameCell, el("td", {}, valueInput), el("td", { class: "act" }, rm)));
    });
    this.box.replaceChildren(t);
  }

  changes() {
    const out = {};
    for (const r of this.rows) {
      if (!r.name) continue;
      if (r.removed) out[r.name] = null;
      else if (r.fresh) out[r.name] = r.value || "";
      else if (r.secret) {
        if (r.replaced && r.value) out[r.name] = r.value;
      } else if ((r.value || "") !== (r.orig || "")) {
        out[r.name] = r.value || "";
      }
    }
    return out;
  }
}

const envEditor = new EnvEditor($("env"), () => {
  $("env-save").disabled = !Object.keys(envEditor.changes()).length;
});

async function loadEnv() {
  if (state.signin) return;
  try {
    envEditor.load((await api("GET", "env")).env);
  } catch (e) {
    toast(e.message, true);
  }
  $("env-save").disabled = true;
}

$("env-add").addEventListener("click", () => envEditor.addRow());
$("env-save").addEventListener("click", async () => {
  try {
    toast(outputText(await api("POST", "env", { env: envEditor.changes() })));
    loadEnv();
    refresh();
  } catch (e) {
    toast(e.message, true);
  }
});

const logState = { target: null, offset: null, file: null, lines: [], timer: null, gen: 0 };
const BOT_SOURCES = [["client", "Game (latest.log)"], ["console", "HeadlessMc console"], ["supervisor", "Supervisor"], ["session", "Session transcript"]];
const SERVER_SOURCES = [["console", "Console"], ["latest", "latest.log"]];

function renderLogTargets(s) {
  const sel = $("log-target");
  const opts = s.bots.map((b) => [b.name, b.name]).concat(s.server && s.server.type ? [["@server", "Local server"]] : []);
  const key = JSON.stringify(opts);
  if (sel.dataset.key === key) return;
  sel.dataset.key = key;
  const cur = logState.target || sel.value;
  sel.replaceChildren(...opts.map(([v, t]) => el("option", { value: v, text: t })));
  if (!opts.length) sel.append(el("option", { value: "", text: "No bots yet" }));
  if (opts.some(([v]) => v === cur)) sel.value = cur;
  fillSources();
}

function fillSources() {
  const target = $("log-target").value;
  const list = target === "@server" ? SERVER_SOURCES : BOT_SOURCES;
  const sel = $("log-source");
  const cur = sel.value;
  sel.replaceChildren(...list.map(([v, t]) => el("option", { value: v, text: t })));
  if (list.some(([v]) => v === cur)) sel.value = cur;
}

function logPath(offset) {
  const target = $("log-target").value;
  const src = $("log-source").value;
  const base = target === "@server" ? "server/logs" : "bots/" + encodeURIComponent(target) + "/logs";
  return base + "?source=" + src + (offset === null ? "&lines=" + $("log-lines").value : "&offset=" + offset);
}

async function loadLog() {
  clearTimeout(logState.timer);
  const gen = ++logState.gen;
  logState.lines = [];
  logState.offset = null;
  if (!$("log-target").value) {
    $("log").textContent = "";
    $("log-file").textContent = "";
    return;
  }
  try {
    const r = await api("GET", logPath(null));
    if (gen !== logState.gen) return;
    logState.file = r.file;
    logState.offset = r.offset;
    logState.lines = r.lines;
    $("log-file").textContent = r.exists ? r.file : r.file + " (not written yet)";
    drawLog(true);
  } catch (e) {
    if (gen !== logState.gen) return;
    $("log-file").textContent = e.message;
    $("log").textContent = "";
  }
  scheduleLog(gen);
}

function scheduleLog(gen) {
  if (state.tab === "logs" && $("log-follow").checked) logState.timer = setTimeout(() => followLog(gen), 1000);
}

async function followLog(gen) {
  if (gen !== logState.gen) return;
  try {
    const r = await api("GET", logPath(logState.offset || 0));
    if (gen !== logState.gen) return;
    if (r.file !== logState.file || r.reset || (!r.exists && logState.lines.length)) return loadLog();
    if (!r.exists) { $("log-file").textContent = r.file + " (not written yet)"; }
    else if (logState.offset === 0 && !logState.lines.length) $("log-file").textContent = r.file;
    logState.offset = r.offset;
    if (r.lines.length) {
      logState.lines.push(...r.lines);
      if (logState.lines.length > 20000) logState.lines.splice(0, logState.lines.length - 20000);
      drawLog(false);
    }
  } catch (e) { /* the next poll retries */ }
  scheduleLog(gen);
}

function drawLog(jump) {
  const pre = $("log");
  const atEnd = jump || pre.scrollTop + pre.clientHeight >= pre.scrollHeight - 30;
  const f = $("log-filter").value.toLowerCase();
  const frag = document.createDocumentFragment();
  for (const line of logState.lines) {
    if (f && !line.toLowerCase().includes(f)) continue;
    const cls = /\b(ERROR|FATAL|SEVERE)\b|Exception/.test(line) ? "e" : /\bWARN(ING)?\b/.test(line) ? "w" : null;
    frag.append(cls ? el("span", { class: cls, text: line + "\n" }) : line + "\n");
  }
  pre.replaceChildren(frag);
  if (atEnd) pre.scrollTop = pre.scrollHeight;
}

function showLogs(target, source) {
  setTab("logs");
  const sel = $("log-target");
  if (![...sel.options].some((o) => o.value === target)) sel.append(el("option", { value: target, text: target === "@server" ? "Local server" : target }));
  sel.value = target;
  logState.target = target;
  fillSources();
  $("log-source").value = source;
  loadLog();
}

$("log-target").addEventListener("change", () => {
  logState.target = $("log-target").value;
  fillSources();
  loadLog();
});
$("log-source").addEventListener("change", loadLog);
$("log-lines").addEventListener("change", loadLog);
$("log-reload").addEventListener("click", loadLog);
$("log-follow").addEventListener("change", () => {
  clearTimeout(logState.timer);
  if ($("log-follow").checked) scheduleLog(logState.gen);
});
$("log-wrap").addEventListener("change", () => $("log").classList.toggle("wrap", $("log-wrap").checked));
$("log-filter").addEventListener("input", () => drawLog(false));

let ghUpdate = null;

$("update-gh-check").addEventListener("click", async () => {
  const btn = $("update-gh-check");
  const apply = $("update-gh-apply");
  const status = $("update-gh-status");
  btn.disabled = true;
  apply.hidden = true;
  status.textContent = "Checking GitHub...";
  try {
    const res = await api("GET", "update/latest");
    ghUpdate = res;
    status.textContent = "";
    const mb = res.asset && res.asset.size ? " (" + (res.asset.size / (1024 * 1024)).toFixed(1) + " MB)" : "";
    if (res.updateAvailable && res.asset) {
      status.append(document.createTextNode(res.currentVersion + " -> " + res.latestVersion + " available for mc " + res.targetCompat + mb + " - "));
      apply.textContent = "Download & update to " + res.latestVersion;
      apply.hidden = false;
    } else if (res.updateAvailable) {
      status.append(document.createTextNode(res.latestVersion + " is out, but no " + res.platform + " package for mc " + res.targetCompat + " yet - "));
    } else {
      status.append(document.createTextNode("Up to date (" + res.currentVersion + ", latest " + res.latestVersion + ") - "));
    }
    if (res.url) {
      status.append(el("a", { href: res.url, target: "_blank", rel: "noopener noreferrer", text: res.tag || "Release" }));
    }
  } catch (e) {
    ghUpdate = null;
    status.textContent = "Error: " + e.message;
  } finally {
    btn.disabled = false;
  }
});

$("update-gh-apply").addEventListener("click", async () => {
  if (!ghUpdate || !ghUpdate.asset) return;
  const ver = ghUpdate.latestVersion;
  if (!await confirmDialog("Download and apply " + ver + "?", "This downloads " + ghUpdate.asset.name + " from GitHub, verifies its checksum, replaces pack/, lib/ and bin/ (old ones go to hmc/backup/), then migrates every bot. Afterwards restart mindcraft web.", "Update")) return;
  const job = await startJob("POST", "update/github", { version: ghUpdate.tag, mc: ghUpdate.targetCompat, confirm: true });
  if (job) openJob(job.id);
});

$("update-form").addEventListener("submit", async (ev) => {
  ev.preventDefault();
  const out = $("update-out");
  try {
    const res = await api("POST", "update/check", { path: $("update-path").value.trim() });
    setOutput(out, res.output);
  } catch (e) {
    setOutput(out, ["Error: " + e.message]);
  }
});

$("update-apply").addEventListener("click", async () => {
  const path = $("update-path").value.trim();
  if (!path) return toast("Enter the path of the new package first", true);
  if (!await confirmDialog("Apply the update?", "This replaces pack/, lib/ and bin/ with the package at " + path + " (the old ones go to hmc/backup/), then migrates every bot. Afterwards restart mindcraft web.", "Update")) return;
  const job = await startJob("POST", "update/apply", { path, confirm: true });
  if (job) openJob(job.id);
});

function setTab(tab) {
  if (state.tab !== tab) window.scrollTo(0, 0);
  state.tab = tab;
  document.querySelectorAll("#tabs button").forEach((b) => b.classList.toggle("active", b.dataset.tab === tab));
  document.querySelectorAll(".page").forEach((p) => { p.hidden = state.signin || p.dataset.page !== tab; });
  try {
    localStorage.setItem("mcw_tab", tab);
  } catch (e) {
    // ignore storage errors in private mode
  }
  clearTimeout(logState.timer);
  if (tab === "logs") {
    if (logState.offset === null) loadLog();
    else scheduleLog(logState.gen);
  }
  if (tab === "configure" && window.configPage) window.configPage.show();
  if (tab === "overview" && Date.now() - checksState.at > 15000) loadChecks();
  return tab === "package" ? loadEnv() : Promise.resolve();
}

document.querySelectorAll("#tabs button").forEach((b) => b.addEventListener("click", () => setTab(b.dataset.tab)));

$("recheck").addEventListener("click", loadChecks);

$("signin-form").addEventListener("submit", async (ev) => {
  ev.preventDefault();
  $("signin-error").hidden = true;
  try {
    await api("POST", "session", { token: $("signin-token").value.trim() });
    $("signin-token").value = "";
    showSignin(false);
    setTab(state.tab);
    refresh();
    loadChecks();
  } catch (e) {
    $("signin-error").textContent = e.message;
    $("signin-error").hidden = false;
  }
});

$("signout").addEventListener("click", async () => {
  await api("POST", "logout").catch(() => {});
  showSignin(true);
});

$("add-bot").addEventListener("click", () => openAdd());
$("add-offline-bot").addEventListener("click", () => openAdd({ offline: true }));
$("start-all").addEventListener("click", () => startJob("POST", "all/start"));
$("stop-all").addEventListener("click", async () => {
  if (await confirmDialog("Stop all bots?", "Every running bot disconnects and its supervisor exits.", "Stop all")) startJob("POST", "all/stop");
});

document.querySelectorAll("dialog [data-close]").forEach((b) => b.addEventListener("click", () => b.closest("dialog").close()));
document.addEventListener("visibilitychange", () => {
  if (!document.hidden) refresh();
});

try {
  const savedTab = localStorage.getItem("mcw_tab");
  if (savedTab && document.querySelector('#tabs [data-tab="' + savedTab + '"]')) state.tab = savedTab;
} catch (e) {
  // ignore storage errors in private mode
}
setTab(state.tab);
refresh();
loadChecks();
