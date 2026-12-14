"use strict";

const deep = {
  mod: null,
  data: null,
  tab: "coverage",
  filter: "pending",
  open: null,
  timer: null,
  busy: false,
};

const DEEP_PHASE = {
  none: "not run",
  requested: "requested",
  queued: "queued",
  working: "working",
  done: "done",
  budget: "budget spent",
  stopped: "stopped",
  failed: "failed",
};
const COVERAGE_STATES = ["pending", "covered", "not needed", "parked"];

function deepBadge(k) {
  const u = k && k.update;
  if (u && u.off && u.off.length && !(k.deep && ["requested", "queued", "working", "done"].includes(k.deep.phase))) {
    return el("span", {
      class: "kn-deep failed",
      title: u.from + " -> " + u.to + ": " + u.passed + " of " + u.tests + " tests passed; switched off " + u.off.join(", "),
      text: u.off.length + (u.off.length === 1 ? " file off after update" : " files off after update"),
    });
  }
  const d = k && k.deep;
  if (!d || d.phase === "none") return null;
  const tip =
    (d.rounds ? d.rounds + " rounds, " : "") +
    (d.spentUsd !== undefined ? "$" + Number(d.spentUsd).toFixed(2) + " spent" : "") +
    (k.coverage ? " - " + k.coverage.covered + " covered, " + k.coverage["not needed"] + " not needed, " + k.coverage.pending + " pending" : "");
  return el("span", { class: "kn-deep " + d.phase, title: tip, text: "deep: " + (DEEP_PHASE[d.phase] || d.phase) });
}

function deepButton(mod) {
  const k = mod.knowledge || {};
  const active = k.deep && ["requested", "queued", "working"].includes(k.deep.phase);
  return el("button", {
    class: "btn mini" + (active ? " primary" : ""),
    type: "button",
    text: active ? "Deep..." : "Deep research",
    title: "Read the mod's code, experiment in the research world, and write general tools and knowledge for it",
    onclick: () => openDeep(mod),
  });
}

function openDeep(mod) {
  deep.mod = mod.modId;
  deep.version = mod.version;
  deep.data = null;
  deep.last = null;
  deep.open = null;
  const dlg = $("dlg-deep");
  $("deep-title").textContent = "Deep research - " + mod.name;
  if (!dlg.open) dlg.showModal();
  renderDeep();
  loadDeep();
  clearInterval(deep.timer);
  deep.timer = setInterval(() => {
    if (!dlg.open) {
      clearInterval(deep.timer);
      return;
    }
    loadDeep();
  }, 4000);
}

async function loadDeep() {
  if (!deep.mod) return;
  let next;
  try {
    const query = "knowledge/deep?mod=" + encodeURIComponent(deep.mod) + (deep.version ? "&version=" + encodeURIComponent(deep.version) : "");
    next = await api("GET", query);
  } catch (e) {
    deep.error = e.message;
    renderDeep();
    return;
  }
  // don't rebuild the dialog when polled data didn't change so clicks aren't interrupted
  const text = JSON.stringify(next);
  if (text === deep.last && !deep.error) return;
  deep.last = text;
  deep.data = next;
  deep.error = null;
  renderDeep();
}

async function startDeep() {
  deep.busy = true;
  renderDeep();
  const job = await startJob("POST", "knowledge/deep", { mod: deep.mod }, { quiet: true });
  deep.busy = false;
  if (job) {
    track(job.id, (j) => {
      if (j.state === "running") return;
      if (j.state === "failed") toast(j.lines.join(" "), true);
      loadDeep();
      loadKnowledge();
    });
  }
  loadDeep();
}

async function stopDeep() {
  if (!await confirmDialog("Stop deep research?", "The round in progress finishes and any tools or pages that passed stay.", "Stop")) return;
  try {
    await api("POST", "knowledge/deep", { mod: deep.mod, stop: true });
    toast("The research bot stops after this turn.");
  } catch (e) {
    toast(e.message, true);
  }
  loadDeep();
}

function renderDeep() {
  const body = $("deep-body");
  const d = deep.data;
  if (deep.error && !d) {
    body.replaceChildren(el("div", { class: "banner bad", text: deep.error }));
    return;
  }
  if (!d) {
    body.replaceChildren(el("div", { class: "mods-loading" }, el("span", { class: "spinner" }), "Loading..."));
    return;
  }
  const top = body.scrollTop;
  body.replaceChildren(deepHead(d), deepTabs(d), deepTabBody(d));
  body.scrollTop = top;
}

function deepHead(d) {
  const run = d.run || { phase: "none" };
  const r = d.researcher || {};
  const active = ["requested", "queued", "working"].includes(run.phase);
  const budget = Number(run.budgetUsd || d.budgetUsd || 1);
  const spent = Number(run.spentUsd || 0);
  const counts = {};
  for (const s of COVERAGE_STATES) {
    counts[s] = d.coverage.filter((e) => e.state === s).length;
  }
  const total = d.coverage.length;
  const done = total - counts.pending;

  const acts = el("div", { class: "row-actions" });
  if (active) {
    acts.append(el("button", {
      class: "btn danger",
      type: "button",
      text: run.stopping ? "Stopping..." : "Stop",
      disabled: run.stopping,
      onclick: stopDeep,
    }));
  } else {
    acts.append(el("button", {
      class: "btn primary",
      type: "button",
      disabled: deep.busy,
      text: deep.busy ? "Starting..." : run.phase === "none" ? "Start deep research" : "Deep research again",
      onclick: startDeep,
    }));
  }

  const money = el(
    "div",
    { class: "deep-meter" },
    el("div", { class: "deep-meter-l" }, el("span", { text: "Spent" }), el("b", { text: "$" + spent.toFixed(2) + " of $" + budget.toFixed(2) })),
    bar(spent / budget, "gold"),
  );
  const cover = el(
    "div",
    { class: "deep-meter" },
    el("div", { class: "deep-meter-l" }, el("span", { text: "Coverage" }), el("b", { text: total ? done + " of " + total : "no list yet" })),
    bar(total ? done / total : 0, "green"),
  );
  const status = el(
    "div",
    { class: "deep-status" },
    el("span", { class: "kn-deep " + run.phase, text: DEEP_PHASE[run.phase] || run.phase }),
    run.rounds ? el("span", { class: "muted small", text: run.rounds + (run.rounds === 1 ? " round" : " rounds") }) : null,
    run.current ? el("span", { class: "small deep-now" }, el("span", { class: "spinner" }), " " + run.current) : null,
    run.reason && !active ? el("span", { class: "muted small", text: run.reason }) : null,
  );

  const notes = [];
  const u = d.update;
  if (u && u.to) {
    const off = u.off || [];
    const reopened = u.reopened ? " " + u.reopened + " coverage " + (u.reopened === 1 ? "entry is" : "entries are") + " pending again." : "";
    notes.push(el(
      "div",
      { class: "banner " + (off.length ? "bad" : "warn") + " col small" },
      el(
        "div",
        {},
        el("b", { text: "Updated " + u.from + " -> " + u.to + ": " }),
        u.passed + " of " + u.tests + " tests passed in the new version" +
          (off.length ? "; switched off " + off.join(", ") + "." : "; nothing was switched off.") +
          reopened +
          (off.length && !active ? " Run deep research to cover them again." : ""),
      ),
      (u.failures || []).length
        ? el("details", {}, el("summary", { text: "What failed" }), el("pre", { class: "output", text: u.failures.join("\n") }))
        : null,
    ));
  }
  if (!r.exists) {
    notes.push(el("div", { class: "banner warn small", text: "No research bot yet. Starting adds one (needs a Minecraft account; a playing bot's account works)." }));
  } else if (active && !r.running) {
    notes.push(el("div", { class: "banner warn small", text: "The research bot is stopped and will resume deep research when started." }));
  }
  if (run.phase === "none") {
    notes.push(el("p", {
      class: "muted small",
      text: "Works through the mod's coverage list in rounds, experimenting in the research world and writing tested tools and knowledge pages until finished, out of budget, or stopped.",
    }));
  }
  return el("div", { class: "deep-head" }, el("div", { class: "deep-top" }, status, acts), el("div", { class: "deep-meters" }, money, cover), ...notes);
}

function bar(frac, color) {
  const fill = el("span");
  fill.style.width = Math.max(0, Math.min(100, Math.round(100 * frac))) + "%";
  return el("span", { class: "deep-bar " + color }, fill);
}

function deepTabs(d) {
  const tabs = [
    ["coverage", "Coverage", d.coverage.length],
    ["log", "Step log", (d.log || []).length],
    ["files", "Tools & pages", d.files.length],
  ];
  return el("div", { class: "seg deep-tabs", role: "tablist" }, ...tabs.map(([id, label, count]) =>
    el("button", {
      type: "button",
      role: "tab",
      class: deep.tab === id ? "on" : "",
      "aria-selected": deep.tab === id ? "true" : "false",
      onclick: () => {
        deep.tab = id;
        renderDeep();
        $("deep-body").scrollTop = 0;
      },
    }, label, el("span", { class: "count", text: String(count) })),
  ));
}

function deepTabBody(d) {
  if (deep.tab === "log") return deepLog(d);
  if (deep.tab === "files") return deepFiles(d);
  return deepCoverage(d);
}

function deepCoverage(d) {
  if (!d.coverage.length) {
    return el(
      "div",
      { class: "empty-state" },
      el("div", { class: "empty-t", text: "No coverage list yet" }),
      el("p", { class: "muted small", text: "Generated during mod research with entries for each system, block, item, recipe type, and cross-mod integration." }),
    );
  }
  const filters = el("div", { class: "seg" }, ...["all", ...COVERAGE_STATES].map((stateName) => {
    const count = stateName === "all" ? d.coverage.length : d.coverage.filter((e) => e.state === stateName).length;
    return el("button", {
      type: "button",
      class: deep.filter === stateName ? "on" : "",
      onclick: () => {
        deep.filter = stateName;
        renderDeep();
      },
    }, stateName, el("span", { class: "count", text: String(count) }));
  }));

  const shown = d.coverage.filter((e) => deep.filter === "all" || e.state === deep.filter);
  const groups = new Map();
  for (const entry of shown) {
    const key = entry.kind === "system" ? entry.id.slice(7) : entry.kind === "cross" ? "working with other mods" : entry.system || "(no system: " + entry.kind + "s)";
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(entry);
  }
  const sections = [...groups.entries()].map(([key, list]) => el(
    "div",
    { class: "deep-group" },
    el(
      "div",
      { class: "deep-group-h" },
      el("span", { class: "deep-group-name", title: key, text: key.includes(".") ? key.slice(key.lastIndexOf(".") + 1) : key }),
      el("span", { class: "muted small", text: list.length + (list.length === 1 ? " entry" : " entries") }),
    ),
    ...list.map((entry) => el(
      "div",
      { class: "deep-entry" },
      el("span", { class: "cov " + entry.state.replace(/ /g, "-"), text: entry.state }),
      el("div", { class: "deep-entry-t" }, el("code", { text: entry.id.replace(/^[a-zA-Z]+:/, "") }), el("span", { class: "muted small", text: entry.why })),
      entry.by ? el("span", { class: "small deep-by", title: entry.by, text: entry.by }) : null,
    )),
  ));
  return el("div", { class: "deep-list" }, filters, sections.length ? sections : el("p", { class: "muted small", text: "Nothing " + deep.filter + "." }));
}

function deepLog(d) {
  const log = d.log || [];
  if (!log.length) {
    return el("p", { class: "muted small", text: "Nothing yet. Each round logs its group, model tool calls, and outcome." });
  }
  return el("div", { class: "deep-log" }, ...log.slice().reverse().map((line) => el(
    "div",
    { class: "deep-log-l" + (line.text.startsWith("  ") ? " call" : "") },
    el("span", { class: "muted", text: new Date(line.time).toLocaleTimeString() }),
    el("span", { text: line.text.trim() }),
  )));
}

function deepFiles(d) {
  if (!d.files.length) {
    return el("p", { class: "muted small", text: "The mod's bot layer has no files yet." });
  }
  const byFolder = new Map();
  for (const file of d.files) {
    if (!byFolder.has(file.folder)) byFolder.set(file.folder, []);
    byFolder.get(file.folder).push(file);
  }
  const order = ["tools", "tests", "knowledge", "machines", "recipes", "providers"];
  return el(
    "div",
    { class: "deep-files" },
    el("p", { class: "muted small", text: "Bot layer v" + d.packVersion + " loaded by all bots in the package. Tests run only in the research world." }),
    ...order.filter((folder) => byFolder.has(folder)).map((folder) => el(
      "div",
      { class: "deep-group" },
      el("div", { class: "deep-group-h" }, el("span", { class: "deep-group-name", text: folder }), el("span", { class: "muted small", text: String(byFolder.get(folder).length) })),
      ...byFolder.get(folder).map((file) => {
        const key = folder + "/" + file.name;
        const open = deep.open === key;
        return el(
          "div",
          { class: "deep-file" + (open ? " open" : "") },
          el("button", {
            type: "button",
            class: "deep-file-h",
            "aria-expanded": open ? "true" : "false",
            onclick: () => {
              deep.open = open ? null : key;
              renderDeep();
            },
          }, el("code", { text: file.name }), el("span", { class: "muted small", text: describeFile(file) })),
          open ? el("pre", { class: "output deep-pre", text: file.text }) : null,
        );
      }),
    )),
  );
}

function describeFile(file) {
  const text = file.text || "";
  const name = /name:\s*["']([^"']+)["']/.exec(text);
  const desc = /description:\s*["']([^"']{0,140})/.exec(text);
  if (file.folder === "tools" && name) return name[1] + (desc ? " - " + desc[1] : "");
  if (file.folder === "tests" && name) return "test " + name[1];
  if (file.folder === "knowledge") {
    const heading = /^#\s+(.+)$/m.exec(text);
    return heading ? heading[1] : (text.split("\n")[0] || "").slice(0, 120);
  }
  return (text.length / 1024).toFixed(1) + " KB";
}
