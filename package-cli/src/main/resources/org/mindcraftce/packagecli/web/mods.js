"use strict";

const mods = {
  overview: null,
  knowledge: null,
  data: null,
  target: null,
  tab: "installed",
  updates: {},
  checking: false,
  cfg: null,
  search: {
    modrinth: { q: "", hits: null, busy: false },
    curseforge: { q: "", hits: null, busy: false },
  },
  adding: new Set(),
  researching: false,
};

const SIDE_TEXT = { client: "bots only", server: "server only", both: "bots and server" };
const LOADER_TEXT = { fabric: "Fabric", neoforge: "NeoForge" };

function targetLabel(id) {
  return id === "@server" ? "Local server" : id;
}

async function loadOverview() {
  try {
    mods.overview = await api("GET", "mods");
  } catch (e) {
    mods.overview = null;
  }
  if (state.status) {
    renderBots(state.status);
    renderServer(state.status.server);
  }
}

async function loadKnowledge() {
  try {
    mods.knowledge = await api("GET", "knowledge");
  } catch (e) {
    mods.knowledge = { error: e.message, mods: [], researcher: {} };
  }
  renderKnowledge();
}

function modCount(target) {
  const o = mods.overview;
  if (!o) return null;
  if (target === "@server") return o.server && o.server.mods;
  const b = o.bots.find((x) => x.name === target);
  return b ? b.mods : 0;
}

function reloadAll() {
  loadOverview();
  loadKnowledge();
  if ($("dlg-mods").open && mods.target) loadTarget();
}

function modIcon(m, size) {
  const cls = "mod-icon" + (size === "sm" ? " sm" : "");
  if (m.icon) {
    const img = el("img", { class: cls, src: m.icon, alt: "", loading: "lazy", referrerpolicy: "no-referrer" });
    img.addEventListener("error", () => {
      img.replaceWith(el("span", { class: cls + " letter", text: (m.name || "?").charAt(0).toUpperCase() }));
    }, { once: true });
    return img;
  }
  return el("span", { class: cls + " letter", "aria-hidden": "true", text: (m.name || "?").charAt(0).toUpperCase() });
}

function modSwitch(on, label, disabled, onclick) {
  const b = el("button", {
    type: "button",
    class: "sw" + (on ? " on" : ""),
    title: label,
    disabled,
    role: "switch",
    "aria-checked": on ? "true" : "false",
    "aria-label": label,
  });
  b.addEventListener("click", onclick);
  return b;
}

function knowledgeBadge(k) {
  if (!k) return el("span", { class: "kn none", text: "unknown" });
  const tip = k.status === "none"
    ? "No cards yet. Cards are generated from the jar the first time a bot joins with this mod."
    : k.cards + " cards" +
      (k.blocks ? ", " + k.researched + " of " + k.blocks + " blocks tried" : "") +
      (k.items ? ", " + (k.itemsTried || 0) + " of " + k.items + " items used" : "") +
      (k.versionMatches === false ? " (cards of version " + k.version + ")" : "") +
      (k.packTools ? ", " + k.packTools + " bot tools" : "");
  const labels = { none: "none yet", facts: "facts", researching: (k.tried || 0) + "/" + k.cards + " tried", researched: "researched" };
  const badge = el("span", { class: "kn " + k.status, title: tip }, labels[k.status] || k.status);
  const designLabels = {
    queued: "design queued",
    working: "designing...",
    done: "designed v" + (k.packVersion || "?"),
    "nothing needed": "no code needed",
    parked: "design parked",
  };
  const design = k.design
    ? el("span", {
      class: "kn-design " + k.design.replace(/ /g, "-"),
      title: "Design pass for this mod" + (k.packVersion ? " (bot layer v" + k.packVersion + (k.packTools ? ", " + k.packTools + " tools" : "") + ")" : ""),
      text: designLabels[k.design] || k.design,
    })
    : null;
  const dp = typeof deepBadge === "function" ? deepBadge(k) : null;
  if (design || dp) {
    return el("span", { class: "kn-wrap" }, el("span", { class: "row" }, badge, design, dp), k.status === "researching" && k.cards ? progressBar(k) : null);
  }
  if (k.status === "researching" && k.cards) {
    return el("span", { class: "kn-wrap", title: tip }, badge, progressBar(k));
  }
  return badge;
}

function progressBar(k) {
  const fill = el("span");
  fill.style.width = Math.round(100 * (k.tried || 0) / k.cards) + "%";
  return el("span", { class: "kn-bar" }, fill);
}

function researchButton(m, k, small) {
  const r = (mods.knowledge && mods.knowledge.researcher) || {};
  if (k && k.status === "researched") return null;
  if (k && k.wanted && r.running) return el("span", { class: "muted small", text: "next in line" });
  const label = k && k.wanted ? "Queued" : "Research";
  return el("button", {
    class: "btn mini" + (small ? "" : " green"),
    type: "button",
    text: mods.researching ? "Starting..." : label,
    disabled: mods.researching,
    title: "Queue this mod next for the research bot",
    onclick: () => research(m),
  });
}

function renderKnowledge() {
  const box = $("knowledge");
  const acts = $("knowledge-actions");
  const k = mods.knowledge;
  if (!k) return;
  const r = k.researcher || {};
  acts.replaceChildren();
  if (r.exists) {
    const statusText = r.running
      ? (r.finished ? "finishing" : r.active ? "researching" : "starting")
      : (r.finished ? "research finished" : "researcher stopped");
    acts.append(el("span", {
      class: "badge " + (r.running ? "running" : r.finished ? "ok" : "stopped"),
      title: r.note || "",
      text: statusText,
    }));
    if (r.running) {
      acts.append(el("button", { class: "btn mini", type: "button", text: "Stop", onclick: () => startJob("POST", "bots/" + r.name + "/stop") }));
    } else if (!r.account) {
      acts.append(el("button", { class: "btn mini primary", type: "button", text: "Log in researcher", onclick: () => loginThenStart(r.name) }));
    } else {
      acts.append(el("button", { class: "btn mini primary", type: "button", text: "Start researcher", disabled: mods.researching, onclick: () => research(null) }));
    }
  } else if (k.mods.length) {
    acts.append(el("button", { class: "btn mini primary", type: "button", text: "Add researcher", disabled: mods.researching, onclick: () => research(null) }));
  }

  const parts = [];
  if (k.error) parts.push(el("div", { class: "banner bad", text: k.error }));
  if (r.running && (r.current || r.note)) {
    parts.push(el("p", { class: "small kn-now" }, el("span", { class: "spinner" }), " " + (r.note || ("trying " + r.current))));
  }
  if (!k.mods.length) {
    parts.push(el("p", { class: "muted small", text: "Mod knowledge is shared across all bots. Add a mod to a bot and its cards will appear here." }));
    box.replaceChildren(...parts);
    return;
  }
  const rows = k.mods.map((m) => el(
    "tr",
    {},
    el("td", { class: "first", "data-label": "Mod" }, el("div", { class: "mod-cell" }, modIcon(m, "sm"), el("div", {},
      el("div", { class: "mod-name", text: m.name }),
      el("div", { class: "sub", text: LOADER_TEXT[m.loader] + " - " + m.version })))),
    el("td", { "data-label": "Used by", class: "small" }, m.usedBy.length ? m.usedBy.map(targetLabel).join(", ") : el("span", { class: "muted", text: "only as a dependency" })),
    el("td", { "data-label": "Knowledge" }, knowledgeBadge(m.knowledge)),
    el("td", { "data-label": "" }, el("div", { class: "row-actions" }, researchButton(m, m.knowledge, true), deepButton(m))),
  ));
  parts.push(el("div", { class: "table-scroll" }, el(
    "table",
    { class: "mods-table kn-table" },
    el("thead", {}, el("tr", {}, ["Mod", "Used by", "Knowledge", ""].map((h) => el("th", { text: h })))),
    el("tbody", {}, ...rows),
  )));
  parts.push(el("p", { class: "muted small", text: "Shared across all bots: jar facts extracted on first join plus blocks tested by the research bot." }));
  box.replaceChildren(...parts);
}

async function research(m) {
  mods.researching = true;
  renderKnowledge();
  if ($("dlg-mods").open) renderMods();
  const body = m ? { mod: m.modId, loader: m.loader } : {};
  const job = await startJob("POST", "knowledge/researcher", body, { quiet: true });
  if (!job) {
    mods.researching = false;
    reloadAll();
    return;
  }
  track(job.id, (j) => {
    if (j.state === "running") return;
    mods.researching = false;
    const text = j.lines.join(" ");
    if (j.state === "done" && /needs a Minecraft account/.test(text)) {
      toast("The research bot needs a Minecraft account; a playing bot's works.");
      loginThenStart("research");
    } else if (j.state === "done") {
      toast(m ? m.name + " is next for the research bot." : "The research bot is starting.");
    }
    reloadAll();
  });
}

async function loginThenStart(name) {
  const job = await startJob("POST", "bots/" + name + "/login", {}, { quiet: true });
  if (!job) return;
  openLoginDialog(job);
  track(job.id, (j) => {
    if (j.state === "done") startJob("POST", "bots/" + name + "/start").then(() => reloadAll());
  });
}

function openMods(target, tab) {
  mods.target = target;
  mods.tab = tab || "installed";
  mods.cfg = null;
  mods.data = null;
  for (const s of Object.values(mods.search)) {
    s.hits = null;
    s.error = null;
  }
  fillTargets();
  const d = $("dlg-mods");
  if (!d.open) d.showModal();
  renderMods();
  loadTarget().then(() => {
    if (mods.tab !== "installed" && mods.tab !== "upload") runSearch(mods.tab);
  });
}

async function loadTarget() {
  try {
    mods.data = await api("GET", "mods?target=" + encodeURIComponent(mods.target));
  } catch (e) {
    mods.data = { mods: [], warnings: [], knowledge: {}, target: { id: mods.target, label: targetLabel(mods.target) }, error: e.message };
  }
  renderMods();
}

function fillTargets() {
  const sel = $("mods-target");
  const o = mods.overview || { bots: [], server: {} };
  const opts = o.bots.filter((b) => !b.research).map((b) => el("option", { value: b.name, text: b.name + " - " + (LOADER_TEXT[b.loader] || b.loader) }));
  const research = o.bots.find((b) => b.research);
  if (research) opts.push(el("option", { value: research.name, text: research.name + " (research bot) - " + LOADER_TEXT[research.loader] }));
  if (o.server && o.server.type && o.server.type !== "vanilla") opts.push(el("option", { value: "@server", text: "Local server - " + LOADER_TEXT[o.server.type] }));
  if (![...opts].some((x) => x.value === mods.target)) opts.unshift(el("option", { value: mods.target, text: targetLabel(mods.target) }));
  sel.replaceChildren(...opts);
  sel.value = mods.target;
}

$("mods-target").addEventListener("change", (ev) => openMods(ev.target.value, mods.tab === "config" ? "installed" : mods.tab));

function renderMods() {
  document.querySelectorAll("#mods-tabs button").forEach((b) => {
    const on = b.dataset.tab === mods.tab && !mods.cfg;
    b.classList.toggle("on", on);
    b.setAttribute("aria-selected", on ? "true" : "false");
  });
  const d = mods.data;
  const t = d && d.target;
  $("mods-sub").textContent = t && t.loader ? [d.mods.filter((m) => m.here).length + " mod" + (d.mods.filter((m) => m.here).length === 1 ? "" : "s"),
    t.running ? "running: changes load after a restart" : "stopped", d.minecraft ? "Minecraft " + d.minecraft : null].filter(Boolean).join(" - ") : "";
  const body = $("mods-body");
  if (!d) {
    body.replaceChildren(el("div", { class: "mods-loading" }, el("span", { class: "spinner" }), " Loading..."));
    return;
  }
  if (d.error) {
    body.replaceChildren(el("div", { class: "banner bad", text: d.error }));
    return;
  }
  if (mods.cfg) return renderConfig(body);
  if (mods.tab === "installed") return renderInstalled(body);
  if (mods.tab === "upload") return renderUpload(body);
  return renderBrowse(body, mods.tab);
}

function switchTab(tab) {
  mods.tab = tab;
  mods.cfg = null;
  renderMods();
  if ((tab === "modrinth" || tab === "curseforge") && !mods.search[tab].hits) runSearch(tab);
}

async function post(path, body) {
  try {
    const r = await api("POST", path, Object.assign({ target: mods.target }, body));
    Object.assign(mods.data, r);
    if (r.note) toast(r.note);
  } catch (e) {
    toast(e.message, true);
  }
  renderMods();
  loadOverview();
  loadKnowledge();
}

function emptyState(text, sub, buttons) {
  return el("div", { class: "empty-state" }, el("div", { class: "empty-t", text }), sub ? el("p", { class: "muted small", text: sub }) : null,
    buttons && buttons.length ? el("div", { class: "empty-actions" }, ...buttons) : null);
}

function renderInstalled(body) {
  const d = mods.data;
  const here = d.mods.filter((m) => m.here);
  const along = d.mods.filter((m) => !m.here && m.placed);
  const parts = [];
  for (const w of d.warnings) parts.push(el("div", { class: "banner warn", text: w }));
  const problems = d.problems || [];
  const jars = d.jars || [];
  const behind = d.loaderVersion && d.packLoaderVersion && d.loaderVersion !== d.packLoaderVersion && mods.target === "@server";
  if (problems.length) {
    const b = el("div", { class: "banner bad col" },
      el("strong", { text: targetLabel(mods.target) + " will not start: " + problems.length + " mod" + (problems.length === 1 ? "" : "s") + " cannot load" }),
      el("ul", { class: "left-out" }, ...problems.map((p) => el("li", { text: p }))),
      el("div", { class: "row wrap" },
        el("span", { class: "grow small", text: behind ? "The server runs " + LOADER_TEXT[d.target.loader] + " " + d.loaderVersion + "; the package has " + d.packLoaderVersion + ". Update its loader, or switch these mods off."
          : "Switch them off (their jars stay in mods/ as .disabled) or remove them; then start it again yourself." }),
        behind ? el("button", {
          class: "btn primary mini",
          type: "button",
          text: "Update server loader",
          onclick: () => {
            $("dlg-mods").close();
            updateServerLoader();
          },
        }) : null,
        el("button", { class: "btn danger mini", type: "button", text: "Switch these off", onclick: disableProblems })));
    parts.push(b);
  }
  if (!here.length && !jars.length) {
    parts.push(emptyState(targetLabel(mods.target) + " has no mods yet",
      "Add mods from Modrinth or CurseForge, or upload a jar. " + (mods.target === "@server" ? "The server" : "This bot") + " loads them at its next start.",
      [el("button", { class: "btn primary", type: "button", text: "Browse Modrinth", onclick: () => switchTab("modrinth") }),
        el("button", { class: "btn", type: "button", text: "Browse CurseForge", onclick: () => switchTab("curseforge") }),
        el("button", { class: "btn", type: "button", text: "Upload a jar", onclick: () => switchTab("upload") })]));
    body.replaceChildren(...parts);
    return;
  }
  parts.push(el("div", { class: "mods-bar" },
    el("span", { class: "muted small", text: here.length + " mod" + (here.length === 1 ? "" : "s") + (along.length ? " and " + along.length + " " + (along.length === 1 ? "dependency" : "dependencies") : "") +
      (jars.length ? ", " + jars.length + " jar" + (jars.length === 1 ? "" : "s") + " placed by hand" : "") }),
    el("span", { class: "grow" }),
    el("button", { class: "btn mini", type: "button", text: mods.checking ? "Checking..." : "Check for updates", disabled: mods.checking || !here.some((m) => m.source !== "upload"), onclick: checkUpdates })));
  const table = el("table", { class: "mods-table" },
    el("thead", {}, el("tr", {}, ["Mod", "Runs on", "Knowledge", "On", ""].map((h) => el("th", { text: h })))));
  const tbody = el("tbody");
  for (const m of [...here].sort((a, b) => a.name.localeCompare(b.name))) tbody.append(modRow(m, d));
  for (const m of [...along].sort((a, b) => a.name.localeCompare(b.name))) tbody.append(depRow(m));
  for (const j of jars) tbody.append(jarRow(j));
  table.append(tbody);
  parts.push(el("div", { class: "table-scroll" }, table));
  parts.push(el("p", { class: "muted small", text: "Dependencies come along on their own. A mod another bot also has is downloaded once and shared; updating it updates it for all." }));
  body.replaceChildren(...parts);
}

function modRow(m, d) {
  const upd = mods.updates[m.key];
  const others = m.usedBy.filter((x) => x !== mods.target);
  const sub = [m.version, m.source === "upload" ? "uploaded" : m.source === "modrinth" ? "Modrinth" : "CurseForge", others.length ? "also on " + others.map(targetLabel).join(", ") : null].filter(Boolean).join(" - ");
  const name = m.url ? el("a", { href: m.url, target: "_blank", rel: "noopener noreferrer", text: m.name }) : el("span", { text: m.name });
  const k = d.knowledge[m.key];
  return el("tr", { class: m.on ? "" : "off" },
    el("td", { class: "first", "data-label": "Mod" }, el("div", { class: "mod-cell" }, modIcon(m), el("div", { class: "mod-text" },
      el("div", { class: "mod-name" }, name, upd ? el("span", { class: "tag amber", text: "update " + upd.name }) : null),
      el("div", { class: "sub", text: sub }),
      m.problem ? el("div", { class: "sub bad-text", text: "cannot load: " + m.problem }) : null))),
    el("td", { "data-label": "Runs on" }, el("span", { class: "tag dim", text: SIDE_TEXT[m.side] || m.side })),
    el("td", { "data-label": "Knowledge" }, el("div", { class: "kn-cell" }, knowledgeBadge(k), mods.target !== "@server" ? researchButton(m, k, true) : null)),
    el("td", { "data-label": "On" }, modSwitch(m.on, (m.on ? "Turn off " : "Turn on ") + m.name + " for " + targetLabel(mods.target), false, () => post("mods/assign", { key: m.key, on: !m.on }))),
    el("td", { "data-label": "" }, el("div", { class: "row-actions" },
      el("button", {
        class: "btn mini",
        type: "button",
        text: "Config",
        onclick: () => {
          mods.cfg = { key: m.key, name: m.name };
          renderMods();
        },
      }),
      upd ? el("button", { class: "btn mini primary", type: "button", text: mods.adding.has(m.key) ? "Updating..." : "Update", disabled: mods.adding.has(m.key), onclick: () => updateMod(m) }) : null,
      el("button", { class: "btn mini danger", type: "button", text: "Remove", onclick: () => removeMod(m) }))));
}

function jarRow(j) {
  return el("tr", { class: j.on ? "" : "off" },
    el("td", { class: "first", "data-label": "Jar" }, el("div", { class: "mod-cell" }, modIcon({ name: j.name || j.file }, "sm"), el("div", { class: "mod-text" },
      el("div", { class: "mod-name" }, el("span", { text: j.name || j.file }), el("span", { class: "tag dim", text: "placed by hand" })),
      el("div", { class: "sub", text: j.file + (j.on ? "" : ".disabled") + (j.version ? " - " + j.version : "") + (j.name ? "" : " - not a Fabric or NeoForge mod") }),
      j.problem ? el("div", { class: "sub bad-text", text: "cannot load: " + j.problem.replace(j.file + ": ", "") }) : null))),
    el("td", { "data-label": "Runs on" }, el("span", { class: "tag dim", text: (j.loaders || []).map((l) => LOADER_TEXT[l]).join(", ") || "-" })),
    el("td", { "data-label": "Knowledge" }, el("span", { class: "muted small", text: "-" })),
    el("td", { "data-label": "On" }, modSwitch(j.on, (j.on ? "Switch off " : "Switch on ") + j.file + " (renames it to .disabled)", false, () => post("mods/jar", { file: j.file, on: !j.on }))),
    el("td", { "data-label": "" }));
}

async function disableProblems() {
  const n = (mods.data.problems || []).length;
  if (!await confirmDialog("Switch off " + n + " mod" + (n === 1 ? "" : "s") + "?", "For " + targetLabel(mods.target) + " only: their jars stay in its mods/ folder as .disabled, and you can switch them on again here. Nothing is started.", "Switch off")) return;
  post("mods/disable-problems", {});
}

function depRow(m) {
  return el("tr", { class: "dep" },
    el("td", { class: "first", "data-label": "Dependency" }, el("div", { class: "mod-cell" }, modIcon(m, "sm"), el("div", { class: "mod-text" },
      el("div", { class: "mod-name" }, el("span", { text: m.name }), el("span", { class: "tag dim", text: "dependency" })),
      el("div", { class: "sub", text: m.version + (m.requiredBy.length ? " - needed by " + m.requiredBy.join(", ") : "") }),
      m.problem ? el("div", { class: "sub bad-text", text: "cannot load: " + m.problem }) : null))),
    el("td", { "data-label": "Runs on" }, el("span", { class: "tag dim", text: SIDE_TEXT[m.side] || m.side })),
    el("td", { "data-label": "Knowledge" }, el("span", { class: "muted small", text: "-" })),
    el("td", { "data-label": "On" }, el("span", { class: "muted small", text: "auto" })),
    el("td", { "data-label": "" }));
}

async function checkUpdates() {
  mods.checking = true;
  renderMods();
  try {
    mods.updates = (await api("GET", "mods/updates")).updates || {};
    const n = Object.keys(mods.updates).length;
    toast(n ? n + (n === 1 ? " update available" : " updates available") : "Every mod is up to date");
  } catch (e) {
    toast(e.message, true);
  }
  mods.checking = false;
  renderMods();
}

function afterJob(job, key, done) {
  if (!job) {
    if (key) mods.adding.delete(key);
    renderMods();
    return;
  }
  job.quiet = true;
  track(job.id, (j) => {
    if (j.state === "running") return;
    if (key) mods.adding.delete(key);
    if (j.state === "done") toast(j.lines[j.lines.length - 1] || "Done");
    if (done) done(j);
    reloadAll();
  });
}

async function updateMod(m) {
  mods.adding.add(m.key);
  renderMods();
  afterJob(await startJob("POST", "mods/update", { key: m.key }, { quiet: true }), m.key, () => {
    delete mods.updates[m.key];
  });
}

async function removeMod(m) {
  const others = m.usedBy.filter((x) => x !== mods.target);
  const text = "Removed from " + targetLabel(mods.target) + "'s mods at next start" +
    (others.length ? "; kept on " + others.map(targetLabel).join(", ") + "." : " and deleted from the package since nothing else uses it.");
  if (!await confirmDialog("Remove " + m.name + "?", text, "Remove")) return;
  post("mods/unassign", { key: m.key });
}

async function runSearch(source) {
  const st = mods.search[source];
  if (!mods.data || !mods.data.target.loader) return;
  if (source === "curseforge" && !mods.data.curseforgeKey) {
    renderMods();
    return;
  }
  st.busy = true;
  renderMods();
  try {
    const res = await api("GET", "mods/search?source=" + source + "&loader=" + mods.data.target.loader + "&q=" + encodeURIComponent(st.q));
    st.hits = res.hits;
    st.error = null;
  } catch (e) {
    st.error = e.message;
    st.hits = [];
  }
  st.busy = false;
  if (mods.tab === source) renderMods();
}

function renderBrowse(body, source) {
  const st = mods.search[source];
  const d = mods.data;
  const parts = [];
  if (!d.target.loader) {
    body.replaceChildren(emptyState("No mods for a vanilla server", "Install a Fabric or NeoForge server to give it mods."));
    return;
  }
  if (source === "curseforge" && !d.curseforgeKey) {
    const input = el("input", { type: "password", placeholder: "CurseForge API key", "aria-label": "CurseForge API key", autocomplete: "off" });
    const save = el("button", { class: "btn primary", type: "submit", text: "Save key" });
    const form = el("form", { class: "key-form" }, input, save);
    form.addEventListener("submit", async (ev) => {
      ev.preventDefault();
      if (!input.value.trim()) return;
      try {
        await api("POST", "env", { env: { CURSEFORGE_API_KEY: input.value.trim() } });
        toast("Saved CURSEFORGE_API_KEY in the package's variables");
        await loadTarget();
        runSearch("curseforge");
      } catch (e) {
        toast(e.message, true);
      }
    });
    parts.push(el("div", { class: "key-card" },
      el("div", { class: "empty-t", text: "CurseForge needs an API key" }),
      el("p", { class: "muted small" }, "Get one at ", el("a", { href: "https://console.curseforge.com/", target: "_blank", rel: "noopener noreferrer", text: "console.curseforge.com" }),
        ". Stored in the package .env as CURSEFORGE_API_KEY and never shown again."),
      form));
    body.replaceChildren(...parts);
    return;
  }
  const q = el("input", { type: "search", value: st.q, placeholder: "Search " + (source === "modrinth" ? "Modrinth" : "CurseForge"), "aria-label": "Search " + LOADER_TEXT[d.target.loader] + " mods for Minecraft " + (d.minecraft || "") });
  const form = el("form", { class: "mods-search" }, q, el("button", { class: "btn primary", type: "submit", text: st.busy ? "Searching..." : "Search", disabled: st.busy }));
  form.addEventListener("submit", (ev) => {
    ev.preventDefault();
    st.q = q.value.trim();
    runSearch(source);
  });
  parts.push(form);
  if (st.error) parts.push(el("div", { class: "banner bad", text: st.error }));
  if (st.busy && !st.hits) parts.push(el("div", { class: "mods-loading" }, el("span", { class: "spinner" }), " Searching..."));
  else if (st.hits && !st.hits.length && !st.error) parts.push(emptyState("Nothing found", "No " + LOADER_TEXT[d.target.loader] + " mod for Minecraft " + (d.minecraft || "") + " matches."));
  const list = el("div", { class: "mod-hits" });
  for (const h of st.hits || []) list.append(hitRow(h, source));
  parts.push(list);
  body.replaceChildren(...parts);
}

function hitRow(h, source) {
  const d = mods.data;
  const inPkg = d.mods.find((m) => m.source === source && m.project === h.project && m.loader === d.target.loader);
  const here = inPkg && inPkg.here;
  const norm = (s) => (s || "").toLowerCase().replace(/[^a-z0-9]/g, "");
  const inPack = (d.packIds || []).some((p) => norm(p) === norm(h.slug));
  const key = source + ":" + h.project;
  const busy = mods.adding.has(key);
  const version = el("select", { class: "ver", "aria-label": "Version of " + h.name, disabled: here || inPack }, el("option", { value: "", text: inPack ? "-" : "Newest" }));
  let loaded = false;
  version.addEventListener("focus", async () => {
    if (loaded) return;
    loaded = true;
    try {
      const files = (await api("GET", "mods/files?source=" + source + "&project=" + encodeURIComponent(h.project) + "&loader=" + d.target.loader)).files;
      for (const f of files.slice(0, 30)) version.append(el("option", { value: f.id, text: f.name + (f.stable ? "" : " (beta)") + (f.downloadable ? "" : " - upload only") }));
    } catch (e) { toast(e.message, true); }
  });
  const add = el("button", { class: "btn mini " + (here || inPack ? "ghost" : "primary"), type: "button", text: busy ? "Adding..." : inPack ? "In the pack" : here ? "Added" : "Add",
    disabled: busy || here || inPack, title: inPack ? "Every bot already has it: it comes with the package" : null });
  add.addEventListener("click", async () => {
    mods.adding.add(key);
    renderMods();
    afterJob(await startJob("POST", "mods/install", { target: mods.target, source, project: h.project, fileId: version.value || null, name: h.name }, { quiet: true }), key);
  });
  const stats = [h.author ? "by " + h.author : null, fmtCount(h.downloads) + " downloads", h.side ? SIDE_TEXT[h.side] : null].filter(Boolean).join(" - ");
  return el("div", { class: "mod-hit" + (here ? " have" : "") }, modIcon(h),
    el("div", { class: "hit-text" },
      el("div", { class: "mod-name" }, h.url ? el("a", { href: h.url, target: "_blank", rel: "noopener noreferrer", text: h.name }) : el("span", { text: h.name }),
        inPkg && !here ? el("span", { class: "tag dim", text: "in package" }) : null),
      el("div", { class: "sub", text: stats }),
      el("div", { class: "summary", text: h.summary })),
    el("div", { class: "hit-actions" }, version, add));
}

function fmtCount(n) {
  if (n >= 1e6) return (n / 1e6).toFixed(1) + "M";
  if (n >= 1e3) return Math.round(n / 1e3) + "k";
  return String(n || 0);
}

function renderUpload(body) {
  const d = mods.data;
  if (!d.target.loader) {
    body.replaceChildren(emptyState("No mods for a vanilla server", "Install a Fabric or NeoForge server to give it mods."));
    return;
  }
  const input = el("input", { type: "file", accept: ".jar,application/java-archive", multiple: true, hidden: true });
  const out = el("div", { class: "upload-out" });
  const zone = el(
    "div",
    { class: "drop", tabindex: "0", role: "button", "aria-label": "Choose mod jars to upload" },
    el("div", { class: "drop-ic", "aria-hidden": "true", text: "⇪" }),
    el("div", { class: "drop-t", text: "Drop " + LOADER_TEXT[d.target.loader] + " mod jars here, or click to choose" }),
    el("div", { class: "muted small", text: ".jar files only. Checked for " + (d.target.loader === "fabric" ? "fabric.mod.json" : "neoforge.mods.toml") + " before installing." }),
  );
  zone.addEventListener("click", () => input.click());
  zone.addEventListener("keydown", (ev) => {
    if (ev.key === "Enter" || ev.key === " ") {
      ev.preventDefault();
      input.click();
    }
  });
  zone.addEventListener("dragover", (ev) => {
    ev.preventDefault();
    zone.classList.add("over");
  });
  zone.addEventListener("dragleave", () => zone.classList.remove("over"));
  zone.addEventListener("drop", (ev) => {
    ev.preventDefault();
    zone.classList.remove("over");
    upload([...ev.dataTransfer.files], out);
  });
  input.addEventListener("change", () => {
    upload([...input.files], out);
    input.value = "";
  });
  body.replaceChildren(zone, input, out);
}

async function upload(files, out) {
  for (const f of files) {
    const line = el("div", { class: "upload-line" }, el("span", { class: "spinner" }), el("span", { text: f.name }));
    out.prepend(line);
    if (!f.name.toLowerCase().endsWith(".jar")) {
      line.replaceChildren(el("span", { class: "bad-text", text: f.name + ": only .jar files" }));
      continue;
    }
    try {
      const res = await fetch("/api/mods/upload?name=" + encodeURIComponent(f.name) + "&target=" + encodeURIComponent(mods.target), {
        method: "POST",
        credentials: "same-origin",
        headers: { "Content-Type": "application/java-archive" },
        body: f,
      });
      const data = await res.json().catch(() => null);
      if (!res.ok) throw new Error((data && data.error) || "HTTP " + res.status);
      line.replaceChildren(el("span", { class: "ok-text", text: (data.output || []).join(" ") }));
    } catch (e) {
      line.replaceChildren(el("span", { class: "bad-text", text: f.name + ": " + e.message }));
    }
  }
  reloadAll();
}

async function renderConfig(body) {
  const c = mods.cfg;
  const head = el(
    "div",
    { class: "mods-bar" },
    el("button", {
      class: "btn mini ghost",
      type: "button",
      text: "← Mods",
      onclick: () => {
        mods.cfg = null;
        renderMods();
      },
    }),
    el("h3", { class: "cfg-title", text: c.name + " - config files" }),
  );
  if (!c.data) {
    body.replaceChildren(head, el("div", { class: "mods-loading" }, el("span", { class: "spinner" }), " Looking for its config files..."));
    try {
      c.data = await api("GET", "mods/configs?key=" + encodeURIComponent(c.key));
    } catch (e) {
      c.data = { files: [], places: [], error: e.message };
    }
    if (mods.cfg !== c) return;
  }
  const parts = [head];
  if (c.data.error) parts.push(el("div", { class: "banner bad", text: c.data.error }));
  if (!c.data.files.length) {
    parts.push(emptyState("No config files yet", "Start " + targetLabel(mods.target) + " once with " + c.name + " so the mod writes its default config files."));
    body.replaceChildren(...parts);
    return;
  }
  const list = el("div", { class: "cfg-files" });
  for (const f of c.data.files) {
    list.append(el(
      "button",
      {
        type: "button",
        class: "cfg-file" + (c.path === f.path ? " on" : ""),
        onclick: () => {
          c.path = f.path;
          c.place = null;
          c.text = null;
          renderMods();
        },
      },
      el("div", { class: "cfg-path", text: f.path.replace(/^config\//, "") }),
      el("div", { class: "sub", text: f.places.map((p) => p.scope === "package" ? "package copy" : p.label).join(", ") }),
    ));
  }
  const editor = el("div", { class: "cfg-edit" });
  parts.push(el("div", { class: "cfg-split" }, list, editor));
  body.replaceChildren(...parts);
  if (!c.path) {
    editor.append(emptyState("Pick a file", "Available copies for each bot, the server, and the package are listed under each file."));
    return;
  }
  const file = c.data.files.find((f) => f.path === c.path);
  const pkg = c.data.places.find((p) => p.scope === "package");
  const places = [pkg].concat(c.data.places.filter((p) => p.scope !== "package"));
  const id = (p) => p.scope + ":" + (p.bot || "");
  const mine = mods.target === "@server" ? "server:" : "bot:" + mods.target;
  if (!c.place) c.place = file.places.some((p) => id(p) === mine) ? mine : id(file.places[0]);
  const place = places.find((p) => id(p) === c.place) || places[0];
  const select = el(
    "select",
    { "aria-label": "Copy to edit" },
    ...places.map((p) => el("option", {
      value: id(p),
      text: (p.scope === "package" ? "Package copy: every bot and the server" : p.label) +
        (file.places.some((q) => id(q) === id(p)) ? "" : " (new)") +
        (p.running ? " - running" : ""),
    })),
  );
  select.value = id(place);
  select.addEventListener("change", () => {
    c.place = select.value;
    c.text = null;
    renderMods();
  });
  const area = el("textarea", { class: "cfg-text", spellcheck: "false", "aria-label": c.path });
  const note = el("p", { class: "muted small" });
  const save = el("button", { class: "btn primary", type: "button", text: "Save" });
  const del = place.scope === "package" && file.places.some((q) => q.scope === "package")
    ? el("button", { class: "btn danger", type: "button", text: "Delete package copy" })
    : null;
  editor.append(
    el("div", { class: "cfg-bar2" }, el("label", { class: "inline" }, el("span", { text: "Copy" }), select), el("span", { class: "grow" }), del, save),
    area,
    note,
  );
  if (c.text === null || c.text === undefined) {
    area.value = "Loading...";
    area.disabled = true;
    const from = file.places.find((p) => id(p) === id(place)) || file.places[0];
    try {
      const r = await api("GET", "mods/config?scope=" + from.scope + (from.bot ? "&bot=" + encodeURIComponent(from.bot) : "") + "&path=" + encodeURIComponent(c.path));
      c.text = r.text;
      c.from = id(from) === id(place) ? null : (from.scope === "package" ? "the package copy" : from.label + "'s copy");
    } catch (e) {
      c.text = "";
      c.from = null;
      toast(e.message, true);
    }
    if (mods.cfg !== c) return;
    area.disabled = false;
  }
  area.value = c.text;
  area.addEventListener("input", () => { c.text = area.value; });
  note.textContent = (c.from ? "Starting from " + c.from + ". " : "") + (place.scope === "package"
    ? "Copied into every bot and the server on their next start, overwriting local copies."
    : "Applies only to " + place.label + ". A package copy, if present, overrides this on next start.");
  save.addEventListener("click", async () => {
    try {
      const r = await api("POST", "mods/config", { scope: place.scope, bot: place.bot, path: c.path, text: area.value });
      toast(r.note);
      c.data = null;
      renderMods();
    } catch (e) {
      toast(e.message, true);
    }
  });
  if (del) {
    del.addEventListener("click", async () => {
      if (!await confirmDialog("Delete the package copy?", "Bots and the server keep their own copies of " + c.path + ".", "Delete")) return;
      try {
        await api("POST", "mods/config", { scope: "package", path: c.path, delete: true });
        c.data = null;
        c.text = null;
        c.place = null;
        renderMods();
      } catch (e) {
        toast(e.message, true);
      }
    });
  }
}

document.querySelectorAll("#mods-tabs button").forEach((b) => b.addEventListener("click", () => switchTab(b.dataset.tab)));
$("dlg-mods").addEventListener("close", () => { mods.cfg = null; });

window.modsPage = { reload: reloadAll, open: openMods, count: modCount };
reloadAll();
