import React, { useState, useEffect, useRef, useMemo, useCallback } from 'react'
import { apiFetch, AUTH_TOKEN } from './api.js'

export { PanelHeader, Toggle, TrainingPanel, PackDevPanel, SettingsModal, ShareModal, PackDevModal,
  BEHAVIOR_GROUPS, BEHAVIOR_LABELS, BEHAVIOR_DESCS, PROACTIVENESS_LEVELS, PLAYSTYLE_PREFS, ItemIcon }
const ITEMS = {
  oak_log:        ["#7a5a36","#5a3f23","#9c7544"],
  birch_log:      ["#d4cbb5","#8a8272","#f0ece3"],
  spruce_log:     ["#4a3a2a","#2e2218","#6b5440"],
  dark_oak_log:   ["#3a2a1a","#221810","#5a4030"],
  oak_planks:     ["#b8945f","#8a6a3e","#d4b278"],
  cobblestone:    ["#6a6f76","#4a4e54","#8a8f96"],
  stone:          ["#7a7a7a","#5a5a5a","#9a9a9a"],
  dirt:           ["#7a5a3c","#4a3522","#9c7a52"],
  grass_block:    ["#4a8a3a","#2c5224","#5fae4c"],
  sand:           ["#dbc67b","#b8a060","#f0dca0"],
  gravel:         ["#858585","#636363","#a0a0a0"],
  leaf_litter:    ["#4a6e3a","#33502a","#6a8f4f"],
  oak_sapling:    ["#6a8f4a","#3a5026","#92ba6e"],
  wheat_seeds:    ["#b89a52","#7c6334","#d4b86b"],
  apple:          ["#c8302a","#7d1a16","#e85a4f"],
  bread:          ["#c89a52","#8a6630","#e4b96e"],
  stick:          ["#9c7a4a","#6e4e2a","#b89968"],
  torch:          ["#3a2f24","#1f1812","#f5b13e"],
  coal:           ["#2a2a2a","#1a1a1a","#404040"],
  coal_ore:       ["#6a6a6a","#363636","#8a8a8a"],
  iron_ingot:     ["#d4c4b0","#9a8a76","#f0e0d0"],
  iron_ore:       ["#8a7a6a","#6a5a4a","#c4a882"],
  gold_ingot:     ["#fcdb5a","#c4a030","#ffe880"],
  diamond:        ["#58c8c8","#2a8a8a","#80e8e8"],
  diamond_ore:    ["#7a7a8a","#58c8c8","#9a9aaa"],
  wooden_pickaxe: ["#b8945f","#6e4e2a","#d4b278"],
  wooden_axe:     ["#b8945f","#6e4e2a","#d4b278"],
  wooden_sword:   ["#b8945f","#6e4e2a","#d4b278"],
  stone_pickaxe:  ["#7a7a7a","#5a5a5a","#9c7a4a"],
  stone_sword:    ["#7a7a7a","#5a5a5a","#9c7a4a"],
  iron_pickaxe:   ["#d4c4b0","#6e4e2a","#f0e0d0"],
  iron_sword:     ["#d4c4b0","#6e4e2a","#f0e0d0"],
  crafting_table: ["#b8945f","#6e4e2a","#8a3a1a"],
  furnace:        ["#6a6f76","#4a4e54","#f59e0b"],
  chest:          ["#8a6a3e","#5a4020","#b8945f"],
  raw_iron:       ["#c4a882","#8a7060","#e0c8a8"],
  raw_gold:       ["#fcdb5a","#c4a030","#ffe880"],
  leather:        ["#8a5030","#5a3020","#b07050"],
  bone:           ["#e0dcc8","#b0a890","#f8f4e0"],
  string:         ["#c8c8c8","#909090","#f0f0f0"],
  rotten_flesh:   ["#7a4a2a","#4a2a1a","#9a6a4a"],
  oak_leaves:     ["#3a8020","#2a6018","#50a030"],
};

function shortId(id) {
  if (!id) return id;
  return id.includes(":") ? id.slice(id.indexOf(":") + 1) : id;
}

function iconUrl(id) {
  return "/api/icon?item=" + encodeURIComponent(id) + (AUTH_TOKEN ? "&token=" + encodeURIComponent(AUTH_TOKEN) : "");
}

function VoxelIcon({ id, size = 22 }) {
  const [top, left, right] = ITEMS[id] || ["#3a4250","#23272f","#525c6c"];
  const s = size;
  return (
    <div style={{ width:s, height:s, position:"relative", display:"inline-block" }}>
      <svg width={s} height={s} viewBox="0 0 22 22" style={{display:"block"}}>
        <polygon points="11,2 20,7 11,12 2,7" fill={top} stroke="#0008" strokeWidth=".4"/>
        <polygon points="2,7 11,12 11,20 2,15" fill={left} stroke="#0008" strokeWidth=".4"/>
        <polygon points="20,7 11,12 11,20 20,15" fill={right} stroke="#0006" strokeWidth=".4"/>
        <polyline points="3,7 11,3 19,7" fill="none" stroke="#fff3" strokeWidth=".5"/>
      </svg>
    </div>
  );
}

// track failedId not a bool so slot changes reset the fallback
function ItemIcon({ id, size = 20 }) {
  const [failedId, setFailedId] = useState(null);
  if (!id || failedId === id) return <VoxelIcon id={shortId(id)} size={size} />;
  return (
    <img
      src={iconUrl(id)}
      width={size}
      height={size}
      alt=""
      draggable={false}
      onError={() => setFailedId(id)}
      style={{
        width:size, height:size, display:"block", objectFit:"contain",
        imageRendering:"pixelated",
        filter:"drop-shadow(0 1px 1px #0009)",
      }}
    />
  );
}

function PanelHeader({ title, accent, right }) {
  return (
    <div className="ph">
      <span className="tick" style={accent ? {background:accent, boxShadow:"0 0 7px " + accent} : null}></span>
      <span className="t">{title}</span>
      <div style={{flex:1}}></div>
      {right}
    </div>
  );
}

function Toggle({ on, onChange }) {
  return (
    <button className={"sw" + (on ? " on" : "")} onClick={onChange} aria-pressed={on}>
      <span className="knob"></span>
    </button>
  );
}

const BEHAVIOR_GROUPS = [
  { label: "control",  keys: ["brainEnabled"] },
  { label: "survival", keys: ["waterSafety", "autoEat", "selfDefense", "dangerAvoidance"] },
  { label: "autonomy", keys: ["torchPlace", "autoCollect", "selfPrompter", "autoRespawn"] },
  { label: "social",   keys: ["rpAgent", "greetOnJoin", "idleLook"] },
];
const BEHAVIOR_KEYS = BEHAVIOR_GROUPS.flatMap(g => g.keys);
const BEHAVIOR_LABELS = {
  brainEnabled: "brain (3-agent)",
  waterSafety: "water safety",
  autoEat: "auto eat",
  selfDefense: "self defense",
  dangerAvoidance: "danger avoidance",
  torchPlace: "torch placing",
  autoCollect: "auto collect",
  rpAgent: "roleplay filter",
  selfPrompter: "self prompting",
  autoRespawn: "auto respawn",
  greetOnJoin: "greet on join",
  idleLook: "idle look",
};
const BEHAVIOR_DESCS = {
  brainEnabled: "Brain supervises: plans goals, briefs & steers the Task, speaks via RP. Off = legacy single loop.",
  waterSafety: "Swim up and stay afloat in water",
  autoEat: "Eat food automatically when hunger is low",
  selfDefense: "Fight back against hostile mobs in range",
  dangerAvoidance: "Avoid lava, equip armor, retreat from threats",
  torchPlace: "Drop torches automatically in dark areas",
  autoCollect: "Pick up nearby item drops on the ground",
  rpAgent: "Filter chat through the roleplay personality",
  selfPrompter: "Set and pursue its own goals when idle",
  autoRespawn: "Respawn and react instead of freezing on death",
  greetOnJoin: "Introduce itself in chat when joining a server",
  idleLook: "Watch nearby players or ones looking at it; glance around when idle",
};

const PROACTIVENESS_LEVELS = ["passive", "balanced", "proactive", "autonomous"];
const PLAYSTYLE_PREFS = ["auto", "chill", "expedition", "aggressive"];

const ROLE_META = {
  brain: { label: "BRAIN", color: "var(--brain)", hex: "#f471b5", dim: "var(--brain-dim)", hint: "strategist" },
  task:  { label: "TASK",  color: "var(--task)",  hex: "#ffb224", dim: "var(--task-dim)",  hint: "hands" },
  rp:    { label: "RP",    color: "var(--rp)",    hex: "#3ddc97", dim: "var(--rp-dim)",    hint: "voice" },
};
const EFFORTS = ["", "none", "minimal", "low", "medium", "high", "xhigh"];
const LLM_FIELDS = ["provider", "baseUrl", "model", "maxTokens", "temperature", "reasoningEffort", "dataLogAllowed"];
const DECISION_FIELDS = ["enabled", "provider", "model", "url", "timeoutMs", "minConfidence", "minProbability",
  "chatTriage", "taskStatus", "goalCheck", "social", "attachVision", "voiceCheck", "dataLogAllowed"];
const DECISION_TOGGLES = {
  chatTriage: "triage player chat", taskStatus: "task status checks", goalCheck: "goal checks",
  social: "social / worth saying", attachVision: "attach vision frame", voiceCheck: "voice clarity check",
};
const SETTINGS_TABS = [["models", "Models"], ["routing", "Decisions & selection"], ["voice", "Voice"], ["endpoints", "Endpoints"]];
const SPEECH_FIELDS = ["provider", "baseUrl", "model", "voice", "language", "timeoutSeconds"];
const VOICE_FLAGS = ["enabled", "transport", "listen", "listenToOther", "reply", "bargeIn"];
const VOICE_NUMBERS = { maxDistance: false, replyDistance: false, batchWindowMs: true };
const SEGMENTER_FIELDS = [["endSilenceMs", "end silence ms", "silence that ends an utterance"],
  ["minUtteranceMs", "min utterance ms", "shorter sounds (coughs, clicks) are dropped"],
  ["maxUtteranceMs", "max utterance ms", "longer speech is cut and sent in parts"],
  ["silenceRms", "silence level", "quieter frames are trimmed off both ends"],
  ["voicedRms", "speech level", "frames this loud count as speech"],
  ["minVoicedMs", "min speech ms", "less speech than this is never transcribed (stops made-up sentences from noise)"]];
const VOICE_LISTEN = [["all", "everyone"], ["allow", "only the allow list"], ["off", "nobody (speak only)"]];
const VOICE_REPLY = [["nearby", "nearby: talk to close players, type to far ones"], ["mirror", "mirror: answer the way you were spoken to"],
  ["voice", "always talk"], ["chat", "always type"], ["both", "talk and type"]];

function llmDraft(x) {
  return { provider: x.provider, baseUrl: x.baseUrl, model: x.model, maxTokens: x.maxTokens, temperature: x.temperature,
    reasoningEffort: x.reasoningEffort || "", dataLogAllowed: !!x.dataLogAllowed, hasKey: x.apiKey === "***", key: null, clearKey: false };
}

function speechDraft(x) {
  return { provider: x.provider, baseUrl: x.baseUrl, model: x.model, voice: x.voice, language: x.language,
    timeoutSeconds: x.timeoutSeconds, hasKey: x.apiKey === "***", key: null, clearKey: false };
}

function voiceDraft(v) {
  if (!v) return null;
  return { enabled: v.enabled, transport: v.transport, listen: v.listen, allow: v.allow.join(", "), ignore: v.ignore.join(", "),
    maxDistance: v.maxDistance, listenToOther: v.listenToOther, reply: v.reply, replyDistance: v.replyDistance, bargeIn: v.bargeIn,
    batchWindowMs: v.batchWindowMs, stt: speechDraft(v.stt), tts: speechDraft(v.tts), segmenter: { ...v.segmenter } };
}

const namesOut = (s) => s.split(/[\s,]+/).map(x => x.trim()).filter(Boolean);

function settingsDraft(d) {
  const roles = {};
  for (const r of Object.keys(ROLE_META)) roles[r] = { inherit: !!d.roles[r].inherit, ...llmDraft(d.roles[r]) };
  return {
    roles,
    modelSelection: {
      enabled: d.modelSelection.enabled, defaultTaskModel: d.modelSelection.defaultTaskModel,
      models: d.modelSelection.models.map(m => ({ id: m.id, enabled: m.enabled, notes: m.notes, ...llmDraft(m.llm) })),
    },
    decisions: { ...d.decisions, hasKey: d.decisions.apiKey === "***", key: null, clearKey: false },
    voice: voiceDraft(d.voice),
  };
}

// send bad numbers as is so server validation names the field
function numOut(v, int) {
  const n = int ? Number.parseInt(v, 10) : Number.parseFloat(v);
  return Number.isFinite(n) && String(v).trim() !== "" ? n : String(v);
}

function keyOut(x, out) {
  if (x.clearKey) out.clearApiKey = true;
  else if (x.key !== null && x.key.trim()) out.apiKey = x.key.trim();
  return out;
}

function TrainingPanel({ training, onOpen }) {
  if (!training) return null;
  const state = training.blockedReason ? "not recording: " + training.blockedReason
    : training.recording ? "recording this session" : training.capture ? "not recording" : "off";
  return (
    <div className="pnl rise" style={{flexShrink:0, animationDelay:".32s"}}>
      <PanelHeader title="Training data" accent="var(--violet)" right={
        training.autoShare ? <span title="every finished session is shared automatically"
          style={{fontSize:9, color:"var(--red)", border:"1px solid #ff6b6b66", borderRadius:3, padding:"1px 5px", letterSpacing:".1em"}}>AUTO-SHARE ON</span> : null
      } />
      <div style={{padding:"7px 12px 9px", fontSize:10.5}}>
        <div className="dim" style={{marginBottom:6}}>{state} · {(training.sessions || []).length} saved session{(training.sessions || []).length === 1 ? "" : "s"}
          {training.pendingUploads ? " | " + training.pendingUploads + " waiting to upload" : ""}</div>
        <div style={{display:"flex", gap:6, flexWrap:"wrap"}}>
          <button className="btn mini" onClick={() => onOpen("share")}>share data</button>
          <button className={"btn mini " + (training.autoShare ? "red" : "ghost")} onClick={() => onOpen("auto")}>
            {training.autoShare ? "auto-share: on" : "auto-share"}</button>
        </div>
      </div>
    </div>
  );
}

function PackDevPanel({ packDev, onOpen }) {
  if (!packDev) return null;
  const inbox = packDev.inbox || [];
  const blocking = inbox.filter(i => i.blocking).length;
  const open = (packDev.gaps || []).filter(g => g.status === "open").length;
  const b = packDev.budget || {};
  return (
    <div className="pnl rise" style={{flexShrink:0, animationDelay:".34s"}}>
      <PanelHeader title="Pack developer" accent="var(--cyan, #4dd0e1)" right={
        blocking ? <span title="needs your decision" style={{fontSize:9, color:"var(--amber, #ffb74d)", border:"1px solid #ffb74d66",
          borderRadius:3, padding:"1px 5px", letterSpacing:".1em"}}>{blocking} WAITING</span> : null} />
      <div style={{padding:"7px 12px 9px", fontSize:10.5}}>
        <div className="dim" style={{marginBottom:4}}>{packDev.host === "off" ? "off (gaps are still logged)" : packDev.status}</div>
        <div className="dim" style={{marginBottom:6}}>{open} open gap{open === 1 ? "" : "s"} · {inbox.length} in the inbox
          {packDev.host !== "off" ? " · $" + (b.todayUsd || 0).toFixed(2) + " of $" + (b.dailyUsd || 0).toFixed(2) + " today" : ""}</div>
        <button className="btn mini" onClick={onOpen}>open</button>
      </div>
    </div>
  );
}

function PackDevModal({ onClose, onChanged }) {
  const [st, setSt] = useState(null);
  const [tab, setTab] = useState("inbox");
  const [err, setErr] = useState("");
  const [diff, setDiff] = useState(null);
  const [kq, setKq] = useState("");
  const [kAnswer, setKAnswer] = useState("");
  const [kStatus, setKStatus] = useState(null);
  const loadKnowledge = () => apiFetch("/api/knowledge/status").then(r => r.ok ? r.json() : null).then(setKStatus).catch(() => {});
  useEffect(() => { if (tab === "knowledge") loadKnowledge(); }, [tab]);
  const searchKnowledge = () => kq.trim() && apiFetch("/api/knowledge?q=" + encodeURIComponent(kq.trim())).then(r => r.text()).then(setKAnswer);
  const research = (mod) => apiFetch("/api/knowledge/research?mod=" + encodeURIComponent(mod), { method:"POST" }).then(() => loadKnowledge());
  const load = () => apiFetch("/api/packdev")
    .then(r => r.ok ? r.json() : Promise.reject(r.status))
    .then(j => {
      setSt(j);
      onChanged(j);
    })
    .catch(e => setErr("could not load: " + e));
  useEffect(() => { load(); }, []);
  const post = (path) => apiFetch(path, { method:"POST" }).then(async r => {
    const j = await r.json().catch(() => ({}));
    if (!r.ok) setErr(j.error || ("HTTP " + r.status));
    else setErr("");
    load();
  });
  const q = encodeURIComponent;
  const showDiff = (mod, version) => apiFetch("/api/packdev/diff?mod=" + q(mod) + "&version=" + version)
    .then(r => r.text()).then(t => setDiff({ title: mod + " v" + version, text: t }));
  const when = t => t ? new Date(t).toLocaleString() : "";
  const exportLayer = async (mod) => {
    const scrub = await apiFetch("/api/packdev/export?mod=" + q(mod), { method:"POST" }).then(r => r.json()).catch(() => null);
    if (!scrub || scrub.error) {
      setErr((scrub && scrub.error) || "export failed");
      return;
    }
    const flags = scrub.flags || [];
    if (flags.length && !window.confirm(flags.length + " line(s) flagged:\n\n" + flags.slice(0, 12).map(f => f.file + ":" + f.line + " - " + f.why + "\n  " + f.text).join("\n") + "\n\nExport anyway?")) return;
    const done = await apiFetch("/api/packdev/export?mod=" + q(mod) + "&confirm=true", { method:"POST" }).then(r => r.json()).catch(() => null);
    setDiff({ title: "export of " + mod, text: done && done.path ? "written to " + done.path : "export failed" });
  };
  return (
    <div className="modal-back" onMouseDown={e => { if (e.target === e.currentTarget) onClose(); }}>
      <div className="pnl modal" role="dialog" aria-modal="true" aria-label="Pack developer" tabIndex={-1}>
        <PanelHeader title="Pack developer" accent="var(--cyan, #4dd0e1)" right={
          <button className="btn mini ghost" onClick={onClose} aria-label="close">✕</button>} />
        <div className="mbody" style={{fontSize:11}}>
          {err && <div style={{color:"var(--red)"}}>{err}</div>}
          {!st && !err && <div className="shimmer-text">loading...</div>}
          {st && <>
            <div className="dim" style={{marginBottom:8}}>{st.host === "off" ? "The pack developer is off (packDev.host); gaps are still logged." : st.status}
              {" · $" + (st.budget.todayUsd || 0).toFixed(2) + " of $" + (st.budget.dailyUsd || 0).toFixed(2) + " today, " + st.budget.units + " unit(s)"}</div>
            <div role="tablist" style={{display:"flex", gap:6, marginBottom:8}}>
              {[["inbox", "Inbox (" + st.inbox.length + ")"], ["gaps", "Gaps (" + st.gaps.length + ")"], ["layers", "Bot layers (" + st.layers.length + ")"], ["knowledge", "Knowledge"]].map(([id, label]) =>
                <button key={id} role="tab" aria-selected={tab === id} className={"btn mini " + (tab === id ? "" : "ghost")} onClick={() => setTab(id)}>{label}</button>)}
            </div>
            {tab === "inbox" && <>
              {st.inbox.length === 0 && <div className="dim">Nothing waiting for you.</div>}
              {st.inbox.map(i => (
                <div key={i.id} style={{borderTop:"1px solid #ffffff14", padding:"6px 0"}}>
                  <div><b>{i.blocking ? "[waiting] " : ""}{i.title}</b> <span className="dim">· {i.kind} · {when(i.created)}</span></div>
                  {i.detail && <div className="dim" style={{whiteSpace:"pre-wrap", margin:"3px 0"}}>{i.detail}</div>}
                  <div style={{display:"flex", gap:6, marginTop:3}}>
                    {i.kind === "prefix" && <button className="btn mini" onClick={() => post("/api/packdev/inbox?id=" + i.id + "&action=approve")}>approve {i.data.prefixes}</button>}
                    {i.kind === "parked" && <button className="btn mini" onClick={() => post("/api/packdev/inbox?id=" + i.id + "&action=retry")}>retry</button>}
                    {i.version && <button className="btn mini ghost" onClick={() => showDiff(i.mod, i.version)}>diff v{i.version}</button>}
                    <button className="btn mini ghost" onClick={() => post("/api/packdev/inbox?id=" + i.id + "&action=dismiss")}>dismiss</button>
                  </div>
                </div>))}
            </>}
            {tab === "gaps" && <>
              {st.gaps.length === 0 && <div className="dim">No gaps logged yet.</div>}
              {st.gaps.map(g => (
                <div key={g.id} style={{borderTop:"1px solid #ffffff14", padding:"5px 0"}}>
                  <div><span className="dim">[{g.status}]</span> <b>{g.mod}</b> {g.subject}
                    <span className="dim"> · {g.kind} · seen {g.count}×{g.blocked.length ? " · blocked " + g.blocked.length + "×" : ""}
                      {g.fixedIn ? " · fixed in v" + g.fixedIn : ""}{g.spentUsd ? " · $" + g.spentUsd.toFixed(2) : ""}</span></div>
                  {g.notes.length > 0 && <div className="dim" style={{whiteSpace:"pre-wrap"}}>{g.notes[g.notes.length - 1]}</div>}
                  <div style={{display:"flex", gap:6, marginTop:3}}>
                    {g.status !== "open" && g.status !== "working" && <button className="btn mini ghost" onClick={() => post("/api/packdev/gap?id=" + g.id + "&status=open")}>reopen</button>}
                    {g.status !== "wontfix" && <button className="btn mini ghost" onClick={() => post("/api/packdev/gap?id=" + g.id + "&status=wontfix")}>won't fix</button>}
                  </div>
                </div>))}
            </>}
            {tab === "layers" && <>
              {st.layers.length === 0 && <div className="dim">No bot layers yet.</div>}
              {st.layers.map(l => (
                <div key={l.mod} style={{borderTop:"1px solid #ffffff14", padding:"6px 0"}}>
                  <div><b>{l.mod}</b> <span className="dim">· v{l.version}{l.madeFor ? " · made for " + l.madeFor : ""}</span>
                    {" "}<button className="btn mini ghost" title="scrub, then write a shareable bundle (untrusted) under the library's exports/" onClick={() => exportLayer(l.mod)}>export</button></div>
                  {l.files.map(f => (
                    <div key={f} style={{display:"flex", gap:6, alignItems:"center"}}><code>{f}</code>
                      <button className="btn mini ghost" title="put this file back to its previous version" onClick={() => post("/api/packdev/rollback?mod=" + q(l.mod) + "&file=" + q(f))}>roll back</button></div>))}
                  {l.changes.map(c => (
                    <div key={c.version} className="dim">v{c.version} · {c.kind} by {c.by} · {when(c.time)} · {c.reason}
                      {" "}<button className="btn mini ghost" onClick={() => showDiff(l.mod, c.version)}>diff</button></div>))}
                </div>))}
            </>}
            {tab === "knowledge" && <>
              <div className="dim" style={{marginBottom:6}}>What knowledge(query) answers the bot: cards per mod (facts, observed by the research bot) and the packs' notes.</div>
              <div style={{display:"flex", gap:6, marginBottom:8}}>
                <input value={kq} onChange={e => setKq(e.target.value)} onKeyDown={e => { if (e.key === "Enter") searchKnowledge(); }}
                  placeholder="battery box, energy storage, how do cables connect" style={{flex:1}} aria-label="knowledge search" />
                <button className="btn mini" onClick={searchKnowledge}>search</button>
              </div>
              {kAnswer && <pre style={{maxHeight:260, overflow:"auto", fontSize:10, background:"#00000040", padding:8, whiteSpace:"pre-wrap"}}>{kAnswer}</pre>}
              {kStatus && <>
                {kStatus.researching && <div className="dim">building cards for {kStatus.researching}...</div>}
                <div className="dim" style={{margin:"4px 0"}}>{kStatus.researchBotActive
                  ? "Research bot " + kStatus.researchBot.bot + ": " + (kStatus.researchBot.note || "running")
                  : "No research bot running (mindcraft research add)."}</div>
                {(kStatus.questions || []).length > 0 && <div style={{margin:"6px 0"}}>
                  <b>Questions to the research bot</b>
                  {kStatus.questions.map(q => (
                    <div key={q.id} style={{borderTop:"1px solid #ffffff14", padding:"3px 0"}}>
                      <span className="dim">[{q.status}] {q.from}:</span> {q.question}{q.item ? " (" + q.item + ")" : ""}
                      {q.answer && <div className="dim" style={{whiteSpace:"pre-wrap"}}>→ {q.answer.slice(0, 400)}</div>}
                    </div>))}
                </div>}
                {(kStatus.mods || []).map(m => (
                  <div key={m.mod} style={{display:"flex", gap:6, alignItems:"center", borderTop:"1px solid #ffffff14", padding:"3px 0"}}>
                    <b>{m.mod}</b><span className="dim">{m.version} · {m.cards} card(s){m.researched ? ", " + m.researched + " observed" : ""}</span>
                    <button className="btn mini ghost" onClick={() => research(m.mod)}>{m.cards ? "rebuild" : "build"} cards</button>
                  </div>))}
              </>}
            </>}
            {diff && <div style={{marginTop:10}}>
              <div style={{display:"flex", justifyContent:"space-between"}}><b>{diff.title}</b>
                <button className="btn mini ghost" onClick={() => setDiff(null)}>close diff</button></div>
              <pre style={{maxHeight:320, overflow:"auto", fontSize:10, background:"#00000040", padding:8}}>{diff.text}</pre>
            </div>}
          </>}
        </div>
      </div>
    </div>
  );
}

function fmtBytes(n) {
  if (n < 1024) return n + " B";
  if (n < 1024 * 1024) return (n / 1024).toFixed(0) + " KB";
  return (n / 1024 / 1024).toFixed(1) + " MB";
}

function ShareModal({ mode, onClose, onChanged }) {
  const [st, setSt] = useState(null);
  const [err, setErr] = useState("");
  const [msg, setMsg] = useState(null);
  const [busy, setBusy] = useState(false);
  const [picked, setPicked] = useState(() => new Set());
  const [others, setOthers] = useState(null);
  const [inc, setInc] = useState(null);
  const [adult, setAdult] = useState(false);
  const [terms, setTerms] = useState(false);
  const [all, setAll] = useState(false);
  const [preview, setPreview] = useState(null);
  const auto = mode === "auto";

  const call = (path, body) => apiFetch(path, body === undefined ? {} : { method:"POST", headers:{"Content-Type":"application/json"}, body: JSON.stringify(body) })
    .then(async r => {
      const ct = r.headers.get("Content-Type") || "";
      const j = ct.includes("json") ? await r.json() : null;
      if (!r.ok) throw new Error((j && j.error) || ("HTTP " + r.status));
      return j;
    });
  const load = () => call("/api/training")
    .then(j => {
      setSt(j);
      onChanged(j);
      if (!inc) setInc(j.defaults);
    })
    .catch(e => setErr(e.message));
  useEffect(() => { load(); }, []);
  useEffect(() => {
    const onKey = e => { if (e.key === "Escape") onClose(); };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  const options = () => ({ othersAgreed: others === true, ...inc });
  const consent = () => ({ adult, providerTerms: terms, understandsAll: all });
  const run = (fn) => {
    setBusy(true);
    setMsg(null);
    fn()
      .catch(e => setMsg({ ok:false, text: e.message }))
      .finally(() => setBusy(false));
  };
  const toggle = (id) => setPicked(p => {
    const n = new Set(p);
    n.has(id) ? n.delete(id) : n.add(id);
    return n;
  });
  const sessions = (st && st.sessions) || [];
  const first = [...picked][0];
  const ready = adult && terms && others !== null && (auto ? all : picked.size > 0);

  const share = () => run(() => call("/api/training/share", { sessions: [...picked], options: options(), consent: consent() }).then(res => {
    const vals = Object.values(res || {});
    const ok = vals.filter(v => v === "uploaded").length;
    setMsg({ ok: ok === vals.length, text: ok + " of " + vals.length + " uploaded" + (ok < vals.length ? " | " + vals.filter(v => v !== "uploaded").join("; ") : "") });
    setPicked(new Set());
    load();
  }));
  const enableAuto = () => run(() => call("/api/training/autoshare", { enable: true, options: options(), consent: consent() })
    .then(j => {
      setSt(j);
      onChanged(j);
      setMsg({ ok:true, text:"auto-share is on" });
    }));
  const disableAuto = () => run(() => call("/api/training/autoshare", { enable: false })
    .then(j => {
      setSt(j);
      onChanged(j);
      setMsg({ ok:true, text:"auto-share is off" });
    }));
  const showPreview = () => run(() => call("/api/training/preview", { session: first, options: options() }).then(setPreview));
  const exportZip = () => run(() => apiFetch("/api/training/export", { method:"POST", headers:{"Content-Type":"application/json"},
      body: JSON.stringify({ session: first, options: options() }) })
    .then(async r => {
      if (!r.ok) throw new Error((await r.json()).error || ("HTTP " + r.status));
      const url = URL.createObjectURL(await r.blob());
      const a = document.createElement("a");
      a.href = url;
      a.download = "mindcraft-trace-" + first + ".zip";
      a.click();
      setTimeout(() => URL.revokeObjectURL(url), 5000);
      setMsg({ ok:true, text:"exported; nothing was sent" });
    }));
  const deleteAll = () => {
    if (!window.confirm("Delete everything you have shared from this bot, on the server too? This also turns auto-share off.")) return;
    run(() => call("/api/training/delete", {}).then(j => {
      setSt(j);
      onChanged(j);
      setMsg({ ok:true, text:"your shared data was deleted" });
    }));
  };
  const capture = (on) => run(() => call("/api/training/capture", { on }).then(j => {
    setSt(j);
    onChanged(j);
  }));

  return (
    <div className="modal-back" onMouseDown={e => { if (e.target === e.currentTarget) onClose(); }}>
      <div className="pnl modal" role="dialog" aria-modal="true" aria-label={auto ? "Auto-share" : "Share data"} tabIndex={-1}>
        <PanelHeader title={auto ? "Auto-share training data" : "Share training data"} accent="var(--violet)" right={
          <button className="btn mini ghost" onClick={onClose} aria-label="close">✕</button>} />
        <div className="mbody" style={{fontSize:11}}>
          {err && <div style={{color:"var(--red)"}}>{err}</div>}
          {!st && !err && <div className="shimmer-text">loading...</div>}
          {st && <>
            <div className="snote">Shared sessions help us train and evaluate Minecraft agent models. They hold every LLM call
              of the session (prompts, tool calls, replies), the bot's events and, if you include them, the vision frames.
              Secrets, your home folder, the server address, emails and IPs are removed first. The data may be published as an
              open dataset later. You can delete everything you shared at any time (bottom of this dialog).</div>

            <div className="tr-h">Recording</div>
            <label className="tr-row"><input type="checkbox" checked={st.capture} disabled={busy} onChange={e => capture(e.target.checked)} />
              <span>Record sessions for sharing (saved on this computer only, under <code>mindcraft/traces/</code>)</span></label>
            {st.blockedReason && <div style={{color:"var(--red)"}}>Training capture is off for this session: {st.blockedReason}.</div>}

            {!auto && <>
              <div className="tr-h">Sessions</div>
              {sessions.length === 0 && <div className="dim">No recorded sessions yet.</div>}
              {sessions.map(x => (
                <label key={x.id} className="tr-row" style={x.shareable ? null : {opacity:.5}}>
                  <input type="checkbox" disabled={!x.shareable} checked={picked.has(x.id)} onChange={() => toggle(x.id)} />
                  <span>{new Date(x.startedAt).toLocaleString()} · {x.calls} calls{x.decisions ? " | " + x.decisions + " decisions" : ""} · {fmtBytes(x.bytes)}
                    {x.id === st.current ? " · this session (still recording)" : ""}
                    {(st.uploads || []).some(u => u.sessionId === x.id) ? " · shared" : ""}
                    {x.truncated ? " · cut at the size limit" : ""}
                    {!x.shareable ? " · can't be shared: " + (x.notShareableReason || "") : ""}
                    <span className="dimmer"> · {(x.endpoints || []).map(e => e.role + " " + e.model).join(", ")}</span></span>
                </label>
              ))}
            </>}

            <div className="tr-h">Other players</div>
            <div>Do you have permission from the other players in {auto ? "your future sessions" : "these sessions"} to share their chat messages?</div>
            <label className="tr-row"><input type="radio" name="others" checked={others === true} onChange={() => setOthers(true)} />
              <span>Yes: keep their names and messages as they are.</span></label>
            <label className="tr-row"><input type="radio" name="others" checked={others === false} onChange={() => setOthers(false)} />
              <span>No: replace every player name (theirs and the bot's) with a made-up username, in the text and in the vision
                frames. Real-screen screenshots can't be redrawn, so those frames are left out.</span></label>

            {inc && <>
              <div className="tr-h">Include</div>
              <label className="tr-row"><input type="checkbox" checked={inc.includeImages} onChange={e => setInc({ ...inc, includeImages: e.target.checked })} /><span>Vision frames</span></label>
              <label className="tr-row"><input type="checkbox" checked={inc.includeToolOutput} onChange={e => setInc({ ...inc, includeToolOutput: e.target.checked })} /><span>Output of the web and workspace tools</span></label>
              <label className="tr-row"><input type="checkbox" checked={inc.includeVoice} onChange={e => setInc({ ...inc, includeVoice: e.target.checked })} /><span>Voice transcripts of other players</span></label>
            </>}

            <div className="tr-h">Your providers</div>
            {(st.endpoints || []).map(e => (
              <div key={e.role} className={"tr-ep" + (e.restricted ? " restricted" : "")}>
                <span style={{width:90, flexShrink:0}} className="dim">{e.role}</span>
                <span style={{flex:1}}>{e.provider} · {e.model} · {e.host}</span>
                {e.restricted && <a href={e.termsUrl} target="_blank" rel="noreferrer" style={{color:"var(--red)"}}>{e.vendor} restricts training ↗</a>}
              </div>
            ))}
            <div className="tr-warn" style={{marginTop:8}}><b>Read this.</b> {st.warning}</div>

            <div className="tr-h">Confirm</div>
            <label className="tr-row"><input type="checkbox" checked={adult} onChange={e => setAdult(e.target.checked)} /><span><b>I am 18 or older.</b></span></label>
            <label className="tr-row"><input type="checkbox" checked={terms} onChange={e => setTerms(e.target.checked)} />
              <span><b>I am sure that the settings used in {auto ? "my future sessions" : "these sessions"} do not violate the training data rules of any provider I used.</b></span></label>
            {auto && <>
              <div className="tr-warn" style={{marginTop:8}}><b>You are about to share ALL of your future sessions, not just this one.</b> Every
                session from now on will be uploaded automatically when it ends, until you turn this off. You will not be asked again for
                each one. Auto-share turns itself off if you change any model, provider or endpoint.</div>
              <label className="tr-row"><input type="checkbox" checked={all} onChange={e => setAll(e.target.checked)} />
                <span><b>I understand that all future sessions will be shared.</b></span></label>
            </>}

            {preview && <>
              <div className="tr-h">Preview · {preview.callCount} calls · names {preview.names}</div>
              <pre style={{maxHeight:260, overflow:"auto", fontSize:9.5, background:"#00000033", padding:8, borderRadius:4, whiteSpace:"pre-wrap", wordBreak:"break-word"}}>
                {JSON.stringify(preview.calls, null, 1)}</pre>
            </>}

            <div className="tr-h">Your shared data</div>
            <div className="dim">{(st.uploads || []).length} upload{(st.uploads || []).length === 1 ? "" : "s"}{st.contributor ? " · contributor id " + st.contributor : ""}
              {!st.uploadConfigured ? " · no upload server is set (training.uploadUrl), so sessions can only be exported" : ""}</div>
            {(st.uploads || []).length > 0 && <button className="btn mini red" style={{marginTop:5}} disabled={busy} onClick={deleteAll}>delete all my shared data</button>}
          </>}
        </div>
        <div className="mfoot">
          {msg ? <span style={{fontSize:10.5, color: msg.ok ? "var(--rp)" : "var(--red)", flex:1, minWidth:0, wordBreak:"break-word"}}>{msg.ok ? "✓ " : "✗ "}{msg.text}</span>
            : <span className="snote" style={{flex:1}}>{ready ? "ready" : "answer the question and tick the boxes to continue"}</span>}
          {!auto && <>
            <button className="btn ghost" disabled={busy || picked.size !== 1 || others === null} onClick={showPreview} title="see the first calls as they would be sent">preview</button>
            <button className="btn ghost" disabled={busy || picked.size !== 1 || others === null} onClick={exportZip} title="save the scrubbed bundle as a file; nothing is sent">export</button>
            <button className="btn amber" disabled={busy || !ready || !(st && st.uploadConfigured)} onClick={share}>{busy ? "working..." : "share " + picked.size}</button>
          </>}
          {auto && (st && st.autoShare
            ? <button className="btn red" disabled={busy} onClick={disableAuto}>turn auto-share off</button>
            : <button className="btn red" disabled={busy || !ready || !(st && st.uploadConfigured)} onClick={enableAuto}>turn on auto-share</button>)}
        </div>
      </div>
    </div>
  );
}

function SettingsModal({ open, onClose, onSaved }) {
  const [data, setData] = useState(null);
  const [draft, setDraft] = useState(null);
  const [overrides, setOverrides] = useState(() => new Set());
  const [tab, setTab] = useState("models");
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState(null);
  const [tests, setTests] = useState({});
  const [loadErr, setLoadErr] = useState("");
  const boxRef = useRef(null);

  const reset = (d) => {
    setData(d);
    setDraft(settingsDraft(d));
    setOverrides(new Set());
  };

  useEffect(() => {
    if (!open) return;
    setMsg(null);
    setTests({});
    setLoadErr("");
    apiFetch("/api/settings")
      .then(async r => {
        const j = await r.json();
        if (!r.ok) throw new Error(j.error || ("HTTP " + r.status));
        return j;
      })
      .then(reset)
      .catch(e => setLoadErr(String(e.message || e)));
    setTimeout(() => boxRef.current && boxRef.current.focus(), 0);
  }, [open]);

  const initial = useMemo(() => data && settingsDraft(data), [data]);
  const dirtyOf = (a, b) => JSON.stringify(a) !== JSON.stringify(b);
  const dirty = !!(draft && initial && (dirtyOf(draft, initial) || overrides.size > 0));

  const save = async () => {
    if (!draft || busy) return;
    const body = buildBody();
    if (!Object.keys(body).length) {
      setMsg({ ok: true, text: "nothing to save" });
      return;
    }
    setBusy(true);
    setMsg(null);
    try {
      const r = await apiFetch("/api/settings", {
        method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body),
      });
      const j = await r.json();
      if (!r.ok) {
        setMsg({ ok: false, text: j.error || ("HTTP " + r.status) });
        return;
      }
      reset(j);
      setMsg({ ok: true, text: j.changed && j.changed.length ? "saved · live now for " + j.changed.join(", ") : "saved · nothing changed" });
      onSaved && onSaved();
    } catch (e) {
      setMsg({ ok: false, text: String(e.message || e) });
    } finally {
      setBusy(false);
    }
  };

  useEffect(() => {
    if (!open) return;
    const onKey = (e) => {
      if (e.key === "Escape") {
        e.preventDefault();
        onClose();
      } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "s") {
        e.preventDefault();
        save();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  });

  if (!open) return null;

  const refs = (data && data.refs) || {};
  const locked = (path) => refs[path] !== undefined && !overrides.has(path);
  const override = (path) => setOverrides(o => new Set(o).add(path));
  const unOverride = (path, restore) => {
    setOverrides(o => {
      const n = new Set(o);
      n.delete(path);
      return n;
    });
    restore();
  };
  const rolePrefix = (role, x) => (role !== "brain" && x.inherit) ? "llm" : data.roles[role].path;

  function llmOut(x, prefix) {
    const out = {};
    for (const f of LLM_FIELDS) {
      if (locked(prefix + "." + f)) continue;
      out[f] = f === "maxTokens" ? numOut(x[f], true) : f === "temperature" ? numOut(x[f], false) : x[f];
    }
    return keyOut(x, out);
  }

  function roleOut(role) {
    const x = draft.roles[role];
    if (role !== "brain" && x.inherit) return { inherit: true };
    const out = llmOut(x, rolePrefix(role, x));
    return role === "brain" ? out : { inherit: false, ...out };
  }

  function speechOut(x, prefix, tts) {
    const out = {};
    for (const f of SPEECH_FIELDS) {
      if ((f === "voice" && !tts) || locked(prefix + "." + f)) continue;
      out[f] = f === "timeoutSeconds" ? numOut(x[f], true) : x[f];
    }
    return keyOut(x, out);
  }

  function voiceOut() {
    const v = draft.voice, out = {};
    for (const f of VOICE_FLAGS) if (!locked("voice." + f)) out[f] = v[f];
    for (const [f, int] of Object.entries(VOICE_NUMBERS)) if (!locked("voice." + f)) out[f] = numOut(v[f], int);
    out.allow = namesOut(v.allow);
    out.ignore = namesOut(v.ignore);
    out.stt = speechOut(v.stt, "voice.stt", false);
    out.tts = speechOut(v.tts, "voice.tts", true);
    out.segmenter = {};
    for (const [f] of SEGMENTER_FIELDS) if (!locked("voice.segmenter." + f)) out.segmenter[f] = numOut(v.segmenter[f], !/Rms$/.test(f));
    return out;
  }

  function buildBody() {
    const body = {};
    const roles = {};
    for (const r of Object.keys(ROLE_META)) {
      const own = r === "brain" || !draft.roles[r].inherit;
      const changed = dirtyOf(draft.roles[r], initial.roles[r]) ||
        (own && [...overrides].some(p => p.startsWith(rolePrefix(r, draft.roles[r]) + ".")));
      if (changed) roles[r] = roleOut(r);
    }
    if (Object.keys(roles).length) body.roles = roles;
    const ms = draft.modelSelection, ims = initial.modelSelection;
    if (dirtyOf(ms, ims) || [...overrides].some(p => p.startsWith("modelSelection."))) {
      const out = { enabled: ms.enabled };
      if (!locked("modelSelection.defaultTaskModel")) out.defaultTaskModel = ms.defaultTaskModel;
      out.models = ms.models.map((m, i) => ({ id: m.id, enabled: m.enabled, llm: llmOut(m, "modelSelection.models[" + i + "].llm") }));
      body.modelSelection = out;
    }
    const d = draft.decisions;
    if (dirtyOf(d, initial.decisions) || [...overrides].some(p => p.startsWith("decisions."))) {
      const out = {};
      for (const f of DECISION_FIELDS) {
        if (locked("decisions." + f)) continue;
        out[f] = f === "timeoutMs" ? numOut(d[f], true) : (f === "minConfidence" || f === "minProbability") ? numOut(d[f], false) : d[f];
      }
      body.decisions = keyOut(d, out);
    }
    if (draft.voice && (dirtyOf(draft.voice, initial.voice) || [...overrides].some(p => p.startsWith("voice.")))) body.voice = voiceOut();
    return body;
  }

  const runTest = async (key, payload) => {
    setTests(t => ({ ...t, [key]: { pending: true } }));
    try {
      const r = await apiFetch("/api/settings/test", {
        method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(payload),
      });
      const j = await r.json();
      setTests(t => ({ ...t, [key]: r.ok ? j : { ok: false, error: j.error || ("HTTP " + r.status) } }));
    } catch (e) {
      setTests(t => ({ ...t, [key]: { ok: false, error: String(e.message || e) } }));
    }
  };

  const edit = (fn) => {
    setMsg(m => (m && m.ok ? null : m));
    setDraft(fn);
  };
  const setRole = (role, patch) => edit(dr => ({ ...dr, roles: { ...dr.roles, [role]: { ...dr.roles[role], ...patch } } }));
  const setModel = (i, patch) => edit(dr => ({ ...dr, modelSelection: { ...dr.modelSelection,
    models: dr.modelSelection.models.map((m, j) => j === i ? { ...m, ...patch } : m) } }));
  const setMs = (patch) => edit(dr => ({ ...dr, modelSelection: { ...dr.modelSelection, ...patch } }));
  const setDec = (patch) => edit(dr => ({ ...dr, decisions: { ...dr.decisions, ...patch } }));
  const setVoice = (patch) => edit(dr => ({ ...dr, voice: { ...dr.voice, ...patch } }));

  return (
    <div className="modal-back" onMouseDown={e => { if (e.target === e.currentTarget) onClose(); }}>
      <div className="pnl modal" role="dialog" aria-modal="true" aria-label="Settings" tabIndex={-1} ref={boxRef}>
        <PanelHeader title="Settings" accent="var(--violet)" right={
          <div style={{display:"flex", alignItems:"center", gap:8}}>
            <span className="dimmer" style={{fontSize:9}}>esc closes</span>
            <button className="btn mini ghost" onClick={onClose} aria-label="close settings">✕</button>
          </div>
        } />
        <div style={{display:"flex", padding:"8px 12px 0", gap:8, alignItems:"center", flexWrap:"wrap"}}>
          <div className="seg" role="tablist">
            {SETTINGS_TABS.map(([id, label]) => (
              <button key={id} role="tab" aria-selected={tab === id} className={tab === id ? "on" : ""} onClick={() => setTab(id)}>{label}</button>
            ))}
          </div>
          <span className="snote">changes apply live from the next request · saved to config/mindcraft.json</span>
        </div>

        <div className="mbody">
          {loadErr && <div style={{color:"var(--red)", fontSize:11}}>could not load settings: {loadErr}</div>}
          {!loadErr && !draft && <div className="shimmer-text" style={{fontSize:11}}>loading settings...</div>}
          {draft && tab === "models" && Object.keys(ROLE_META).map(role => (
            <RoleCard key={role} role={role} x={draft.roles[role]} init={initial.roles[role]} brain={draft.roles.brain}
              data={data} prefix={rolePrefix(role, draft.roles[role])} refs={refs} locked={locked}
              override={override} unOverride={unOverride} set={p => setRole(role, p)}
              test={tests["role:" + role]} onTest={() => runTest("role:" + role, { role, settings: roleOut(role) })}
              effective={data.effective && data.effective[role]} />
          ))}
          {draft && tab === "routing" && (
            <RoutingTab data={data} draft={draft} initial={initial} refs={refs} locked={locked}
              override={override} unOverride={unOverride} setMs={setMs} setModel={setModel} setDec={setDec}
              tests={tests} onTest={(i) => runTest("model:" + draft.modelSelection.models[i].id,
                { model: draft.modelSelection.models[i].id, settings: llmOut(draft.modelSelection.models[i], "modelSelection.models[" + i + "].llm") })} />
          )}
          {draft && tab === "voice" && (draft.voice
            ? <VoiceTab data={data} draft={draft} initial={initial} refs={refs} locked={locked}
                override={override} unOverride={unOverride} setVoice={setVoice} setDec={setDec} tests={tests}
                onTest={(which) => runTest("voice:" + which, { voice: which,
                  settings: speechOut(draft.voice[which], "voice." + which, which === "tts"),
                  tts: which === "stt" ? speechOut(draft.voice.tts, "voice.tts", true) : undefined })} />
            : <div className="snote">This bot's mod is too old for voice settings; update it.</div>)}
          {draft && tab === "endpoints" && <EndpointsTab data={data} />}
        </div>

        <div className="mfoot">
          {msg
            ? <span style={{fontSize:10.5, color: msg.ok ? "var(--rp)" : "var(--red)", flex:1, minWidth:0, wordBreak:"break-word"}}>{msg.ok ? "✓ " : "✗ "}{msg.text}</span>
            : <span className="snote" style={{flex:1}}>{dirty ? "unsaved changes" : "no changes"} · ctrl+s saves</span>}
          <button className="btn ghost" onClick={() => data && reset(data)} disabled={!dirty || busy}>revert</button>
          <button className="btn amber" onClick={save} disabled={!dirty || busy}>{busy ? "saving..." : "save & apply"}</button>
        </div>
      </div>
    </div>
  );
}

function RefTag({ path, refs, locked, override, unOverride, restore }) {
  const tag = refs[path];
  if (tag === undefined) return null;
  return (
    <>
      <span className="envtag" title={"read from " + tag + " in config/mindcraft.json"}>{tag}</span>
      {override && (locked(path)
        ? <button className="btn mini ghost" style={{padding:"0 5px"}} onClick={() => override(path)} title="replace the reference with a typed value">override</button>
        : <button className="btn mini ghost" style={{padding:"0 5px"}} onClick={() => unOverride(path, restore)} title="keep the reference">keep {tag}</button>)}
    </>
  );
}

function SField({ label, path, refs, locked, override, unOverride, restore, className, children }) {
  return (
    <div className={"sf" + (className ? " " + className : "")}>
      <div className="sf-l">{label}
        {path && <RefTag path={path} refs={refs} locked={locked} override={override} unOverride={unOverride} restore={restore} />}
      </div>
      {children}
    </div>
  );
}

function KeyField({ x, set, path, refs, locked, override, unOverride, restore, envNote, disabled }) {
  const [show, setShow] = useState(false);
  const isLocked = locked(path);
  return (
    <SField label="api key" path={path} refs={refs} locked={locked} override={override} unOverride={unOverride} restore={restore} className="wide">
      {x.key !== null && !isLocked ? (
        <div style={{display:"flex", gap:5}}>
          <input className="field" type={show ? "text" : "password"} value={x.key} autoComplete="off" spellCheck={false}
            onChange={e => set({ key: e.target.value })} placeholder="new key, or env:NAME" style={{flex:1}} />
          <button className="btn mini ghost" onClick={() => setShow(s => !s)} title={show ? "hide" : "show what you type"}>{show ? "hide" : "show"}</button>
          <button className="btn mini ghost" onClick={() => set({ key: null })}>cancel</button>
        </div>
      ) : (
        <div style={{display:"flex", gap:6, alignItems:"center", minHeight:24, flexWrap:"wrap"}}>
          <span style={{fontSize:11, color: x.clearKey ? "var(--red)" : x.hasKey ? "var(--fg-1)" : "var(--fg-3)"}}>
            {x.clearKey ? "will be cleared" : x.hasKey ? (isLocked ? "set from the environment" : "•••••••• set") : (envNote || "not set")}
          </span>
          {!isLocked && !disabled && <button className="btn mini" onClick={() => set({ key: "", clearKey: false })}>{x.hasKey ? "replace" : "set"}</button>}
          {!isLocked && !disabled && x.hasKey && !x.clearKey && <button className="btn mini red" onClick={() => set({ clearKey: true })}>clear</button>}
          {x.clearKey && <button className="btn mini ghost" onClick={() => set({ clearKey: false })}>undo</button>}
        </div>
      )}
    </SField>
  );
}

function ProviderSelect({ value, providers, onChange, disabled }) {
  const known = providers.some(p => p.id === value);
  const groups = [["local", providers.filter(p => p.local && p.kind === "openai")],
    ["cloud", providers.filter(p => !p.local && p.kind === "openai")],
    ["native", providers.filter(p => p.kind === "claude" || p.kind === "gemini")],
    ["agents & replay", providers.filter(p => p.kind === "acp" || p.kind === "replay")],
    ["your server", providers.filter(p => p.kind === "mindcraft")]];
  return (
    <select className="field" value={value} disabled={disabled} onChange={e => onChange(e.target.value)}>
      {!known && <option value={value}>{value} (custom)</option>}
      {groups.map(([g, ps]) => ps.length > 0 && (
        <optgroup key={g} label={g}>{ps.map(p => <option key={p.id} value={p.id}>{p.label}</option>)}</optgroup>
      ))}
    </select>
  );
}

function TestResult({ r }) {
  if (!r) return null;
  if (r.pending) return <span className="sres shimmer-text">testing...</span>;
  if (!r.ok) return <span className="sres" style={{color:"var(--red)"}} title={r.error}>✗ {r.error}{r.latencyMs != null ? " (" + r.latencyMs + " ms)" : ""}</span>;
  return (
    <div style={{display:"flex", flexDirection:"column", gap:4, minWidth:0}}>
      <span className="sres" style={{color:"var(--rp)"}} title={r.reply}>✓ {r.latencyMs} ms{r.reply ? " · '" + r.reply + "'" : ""}{r.costUsd != null ? " · $" + r.costUsd.toFixed(5) : ""}</span>
      {r.expected && <span className="sres dim" title={r.expected}>said: '{r.expected}'</span>}
      {r.audio && <audio src={r.audio} controls autoPlay style={{height:28, maxWidth:"100%"}} />}
    </div>
  );
}

function AndyAuthBox({ baseUrl, disabled }) {
  const [st, setSt] = useState(null);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const target = (baseUrl || "").trim();

  const load = useCallback(async (refresh = false) => {
    try {
      const q = new URLSearchParams();
      if (target) q.set("baseUrl", target);
      if (refresh) q.set("refresh", "1");
      const r = await apiFetch("/api/andy/auth" + (q.toString() ? "?" + q.toString() : ""));
      if (r.ok) {
        const j = await r.json();
        setSt(j);
        if (j.login && j.login.error) setErr(j.login.error);
      }
    } catch (e) {}
  }, [target]);

  useEffect(() => { load(false); }, [load]);

  const pending = st && st.login && st.login.state === "pending";
  useEffect(() => {
    if (!pending) return;
    const id = setInterval(() => load(false), 2000);
    return () => clearInterval(id);
  }, [pending, load]);

  const start = async () => {
    setBusy(true); setErr("");
    try {
      const r = await apiFetch("/api/andy/auth/start", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(target ? { baseUrl: target } : {})
      });
      const j = await r.json();
      if (!r.ok) throw new Error(j.error || "Sign-in failed");
      setSt(j);
    } catch (e) { setErr(e.message || String(e)); }
    finally { setBusy(false); }
  };

  const cancel = async () => {
    setBusy(true);
    try {
      const r = await apiFetch("/api/andy/auth/cancel", { method: "POST" });
      if (r.ok) setSt(await r.json());
    } finally { setBusy(false); }
  };

  const logout = async () => {
    setBusy(true); setErr("");
    try {
      const r = await apiFetch("/api/andy/auth/logout", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(target ? { baseUrl: target } : {})
      });
      if (r.ok) setSt(await r.json());
    } finally { setBusy(false); }
  };

  const login = st && st.login;
  const openUrl = login && (login.verificationUriComplete || login.verificationUri);

  return (
    <div className="sf full" style={{padding:"8px 10px", border:"1px solid var(--border)", borderRadius:4, background:"rgba(255,255,255,.02)"}}>
      <div className="sf-l">mindcraft ce oauth</div>
      <div style={{display:"flex", flexWrap:"wrap", alignItems:"center", gap:8, fontSize:11}}>
        {st && st.signedIn ? (
          <>
            <span style={{color:"var(--rp)"}}>
              ✓ signed in{st.username ? " as " + st.username : (st.email ? " as " + st.email : "")}{st.tier ? " (" + st.tier + ")" : ""}
            </span>
            <button className="btn mini" type="button" disabled={disabled || busy} onClick={() => load(true)}>refresh</button>
            <button className="btn mini" type="button" disabled={disabled || busy} onClick={logout}>sign out</button>
          </>
        ) : pending ? (
          <>
            <span>open <a href={openUrl} target="_blank" rel="noopener noreferrer" style={{color:"var(--brain)", textDecoration:"underline"}}>{login.verificationUri || openUrl}</a></span>
            {login.userCode && <code style={{padding:"2px 6px", background:"rgba(255,255,255,.08)", borderRadius:3, fontWeight:700, letterSpacing:".12em"}}>{login.userCode}</code>}
            <span className="dimmer">waiting for approval...</span>
            <button className="btn mini" type="button" disabled={busy} onClick={cancel}>cancel</button>
          </>
        ) : (
          <>
            <button className="btn mini" type="button" disabled={disabled || busy} onClick={start}>
              {busy ? "starting..." : "sign in with Mindcraft CE"}
            </button>
            <span className="dimmer">optional — anonymous requests work with lower limits, or set an API key below</span>
          </>
        )}
      </div>
      {err && <div style={{color:"var(--red)", fontSize:10, marginTop:4}}>{err}</div>}
    </div>
  );
}

function LlmFields({ x, init, prefix, data, refs, locked, override, unOverride, set, disabled }) {
  const providers = data.providers || [];
  const preset = providers.find(p => p.id === x.provider);
  const lk = (f) => disabled || locked(prefix + "." + f);
  const f = (name) => ({ path: prefix + "." + name, refs, locked, override: disabled ? null : override, unOverride,
    restore: () => set({ [name]: init ? init[name] : x[name] }) });
  return (
    <div className="sgrid">
      <SField label="provider" {...f("provider")}>
        <ProviderSelect value={x.provider} providers={providers} disabled={lk("provider")}
          onChange={v => set({ provider: v, baseUrl: lk("baseUrl") ? x.baseUrl : "" })} />
      </SField>
      <SField label="base url" {...f("baseUrl")} className="wide">
        <input className="field" value={x.baseUrl} readOnly={lk("baseUrl")} spellCheck={false}
          placeholder={preset && preset.baseUrl ? preset.baseUrl + " (default)" : (preset ? "not used" : "http://host:port/v1")}
          onChange={e => set({ baseUrl: e.target.value })} />
      </SField>
      <SField label="model" {...f("model")} className="wide">
        <input className="field" value={x.model} readOnly={lk("model")} spellCheck={false}
          placeholder={preset && preset.kind === "acp" ? "one the agent offers (like sonnet); blank = its default" : "model id"}
          onChange={e => set({ model: e.target.value })} />
      </SField>
      <SField label="reasoning" {...f("reasoningEffort")}>
        <select className="field" value={x.reasoningEffort} disabled={lk("reasoningEffort")} onChange={e => set({ reasoningEffort: e.target.value })}>
          {EFFORTS.map(e => <option key={e} value={e}>{e || "provider default"}</option>)}
        </select>
      </SField>
      <SField label="max tokens" {...f("maxTokens")}>
        <input className="field" type="number" min="256" max="200000" step="256" value={x.maxTokens} readOnly={lk("maxTokens")}
          onChange={e => set({ maxTokens: e.target.value })} />
      </SField>
      <SField label="temperature" {...f("temperature")}>
        <input className="field" type="number" min="0" max="2" step="0.05" value={x.temperature} readOnly={lk("temperature")}
          onChange={e => set({ temperature: e.target.value })} />
      </SField>
      {preset && (preset.kind === "mindcraft" || preset.id === "andy") && (
        <SField label="data log" {...f("dataLogAllowed")}>
          <span style={{display:"flex", alignItems:"center", gap:6, fontSize:10.5, color:"var(--fg-1)"}}>
            <Toggle on={x.dataLogAllowed} onChange={() => !lk("dataLogAllowed") && set({ dataLogAllowed: !x.dataLogAllowed })} />
            {preset.id === "andy"
              ? (x.dataLogAllowed ? "allow Andy request logging (0.25x sharing bonus when signed in)" : "do not allow request logging (anonymous requests are still kept)")
              : (x.dataLogAllowed ? "the endpoint may store requests" : "the endpoint must not store requests")}
          </span>
        </SField>
      )}
      {preset && preset.id === "andy" && (
        <AndyAuthBox baseUrl={x.baseUrl || preset.baseUrl} disabled={disabled} />
      )}
      <KeyField x={x} set={set} disabled={disabled} {...f("apiKey")}
        restore={() => set({ key: null, clearKey: false })}
        envNote={preset && preset.id === "andy" ? "optional (OAuth or $ANDY_API_KEY)" : (preset && !preset.requiresApiKey ? "not needed" : "not set")} />
    </div>
  );
}

function RoleCard({ role, x, init, brain, data, prefix, refs, locked, override, unOverride, set, test, onTest, effective }) {
  const m = ROLE_META[role];
  const inherits = role !== "brain" && x.inherit;
  const shown = inherits ? { ...brain, inherit: true } : x;
  return (
    <div className="scard" style={{borderColor: m.hex + "33", background:"linear-gradient(135deg, " + m.dim + ", transparent 55%)"}}>
      <div className="scard-h">
        <span style={{width:7, height:7, borderRadius:"50%", background:m.color, boxShadow:"0 0 7px " + m.color}}></span>
        <span className="disp" style={{fontSize:10, fontWeight:700, letterSpacing:".18em", color:m.color}}>{m.label}</span>
        <span className="dimmer" style={{fontSize:8, letterSpacing:".1em"}}>{m.hint}</span>
        {effective && <span className="dimmer" style={{fontSize:9, overflow:"hidden", textOverflow:"ellipsis", whiteSpace:"nowrap", minWidth:0, flex:"0 1 auto"}} title="in use now">now: {effective}</span>}
        <div style={{flex:1}}></div>
        {role !== "brain" && (
          <span style={{display:"flex", alignItems:"center", gap:6, fontSize:10, color:"var(--fg-2)"}} title="use the Brain's endpoint (no own taskLlm/rpLlm block)">
            same as brain <Toggle on={x.inherit} onChange={() => set(x.inherit ? { ...brain, inherit: false, key: null, clearKey: false } : { inherit: true })} />
          </span>
        )}
        <button className="btn mini" onClick={onTest} disabled={test && test.pending} title="send one tiny request with these (unsaved) settings; counts against the budget">test</button>
      </div>
      {test && <div style={{marginBottom:6}}><TestResult r={test} /></div>}
      <LlmFields x={shown} init={inherits ? null : init} prefix={prefix} data={data} refs={refs} locked={locked}
        override={override} unOverride={unOverride} set={set} disabled={inherits} />
      {inherits && <div className="snote" style={{marginTop:6}}>uses the Brain's endpoint; turn off 'same as brain' to give the {m.label.toLowerCase()} its own.</div>}
    </div>
  );
}

function RoutingTab({ data, draft, initial, refs, locked, override, unOverride, setMs, setModel, setDec, tests, onTest }) {
  const ms = draft.modelSelection;
  const d = draft.decisions;
  const dp = (data.decisionProviders || []).find(p => p.id === d.provider);
  const df = (name) => ({ path: "decisions." + name, refs, locked, override, unOverride, restore: () => setDec({ [name]: initial.decisions[name] }) });
  return (
    <>
      <div className="scard">
        <div className="scard-h">
          <span className="disp" style={{fontSize:10, fontWeight:700, letterSpacing:".18em", color:"var(--violet)"}}>DECISIONS</span>
          <span className="dimmer" style={{fontSize:9}}>{data.effective && data.effective.decisions ? "active" : "inactive"}</span>
          <div style={{flex:1}}></div>
          <span style={{display:"flex", alignItems:"center", gap:6, fontSize:10, color:"var(--fg-2)"}}>enabled
            <Toggle on={d.enabled} onChange={() => !locked("decisions.enabled") && setDec({ enabled: !d.enabled })} /></span>
        </div>
        <div className="sgrid">
          <SField label="provider" {...df("provider")}>
            <select className="field" value={d.provider} disabled={locked("decisions.provider")} onChange={e => setDec({ provider: e.target.value })}>
              {!dp && <option value={d.provider}>{d.provider} (unknown)</option>}
              {(data.decisionProviders || []).map(p => <option key={p.id} value={p.id}>{p.id}</option>)}
            </select>
          </SField>
          <SField label="model" {...df("model")} className="wide">
            <input className="field" value={d.model} readOnly={locked("decisions.model")} spellCheck={false}
              placeholder={(dp ? dp.defaultModel : "") + " (default)"} onChange={e => setDec({ model: e.target.value })} />
          </SField>
          <SField label="url" {...df("url")} className="full">
            <input className="field" value={d.url} readOnly={locked("decisions.url")} spellCheck={false}
              placeholder={dp && dp.url ? dp.url + " (default)" : "your server's root URL (required)"} onChange={e => setDec({ url: e.target.value })} />
          </SField>
          <SField label="timeout ms" {...df("timeoutMs")}>
            <input className="field" type="number" min="500" max="60000" step="250" value={d.timeoutMs} readOnly={locked("decisions.timeoutMs")}
              onChange={e => setDec({ timeoutMs: e.target.value })} />
          </SField>
          <SField label="min confidence" {...df("minConfidence")}>
            <input className="field" type="number" min="0" max="1" step="0.05" value={d.minConfidence} readOnly={locked("decisions.minConfidence")}
              onChange={e => setDec({ minConfidence: e.target.value })} />
          </SField>
          <SField label="min probability" {...df("minProbability")}>
            <input className="field" type="number" min="0.5" max="1" step="0.01" value={d.minProbability} readOnly={locked("decisions.minProbability")}
              onChange={e => setDec({ minProbability: e.target.value })} />
          </SField>
          <KeyField x={d} set={setDec} {...df("apiKey")} restore={() => setDec({ key: null, clearKey: false })}
            envNote={d.apiKeyFromEnv ? "uses $" + d.apiKeyEnv : "not set" + (dp ? " (or $" + dp.apiKeyEnv + ")" : "")} />
          <div className="sf full">
            <div className="sf-l">uses</div>
            <div style={{display:"flex", flexWrap:"wrap", gap:"6px 14px"}}>
              {Object.entries(DECISION_TOGGLES).map(([k, label]) => (
                <span key={k} style={{display:"flex", alignItems:"center", gap:6, fontSize:10.5, color:"var(--fg-1)"}}>
                  <Toggle on={d[k]} onChange={() => !locked("decisions." + k) && setDec({ [k]: !d[k] })} /> {label}
                </span>
              ))}
              {(d.provider === "mindcraft" || d.provider === "andy") && (
                <span style={{display:"flex", alignItems:"center", gap:6, fontSize:10.5, color:"var(--fg-1)"}}>
                  <Toggle on={d.dataLogAllowed} onChange={() => !locked("decisions.dataLogAllowed") && setDec({ dataLogAllowed: !d.dataLogAllowed })} /> data log allowed
                </span>
              )}
            </div>
          </div>
        </div>
      </div>

      <div className="scard">
        <div className="scard-h">
          <span className="disp" style={{fontSize:10, fontWeight:700, letterSpacing:".18em", color:"var(--task)"}}>TASK MODEL SELECTION</span>
          <span className="dimmer" style={{fontSize:9}}>{ms.models.length} roster model{ms.models.length === 1 ? "" : "s"}</span>
          <div style={{flex:1}}></div>
          <span style={{display:"flex", alignItems:"center", gap:6, fontSize:10, color:"var(--fg-2)"}}>enabled
            <Toggle on={ms.enabled} onChange={() => !locked("modelSelection.enabled") && setMs({ enabled: !ms.enabled })} /></span>
        </div>
        <div className="sgrid" style={{marginBottom:8}}>
          <SField label="default task model" path="modelSelection.defaultTaskModel" refs={refs} locked={locked} override={override}
            unOverride={unOverride} restore={() => setMs({ defaultTaskModel: initial.modelSelection.defaultTaskModel })} className="wide">
            <select className="field" value={ms.defaultTaskModel} disabled={locked("modelSelection.defaultTaskModel")}
              onChange={e => setMs({ defaultTaskModel: e.target.value })}>
              <option value="">first enabled model</option>
              {ms.models.map(m => <option key={m.id} value={m.id}>{m.id}</option>)}
            </select>
          </SField>
        </div>
        {ms.models.length === 0 && <div className="snote">No roster models. Add them under modelSelection.models in config/mindcraft.json; without them the Task uses its own endpoint.</div>}
        {ms.models.map((m, i) => (
          <div key={m.id} style={{borderTop:"1px solid var(--line)", paddingTop:8, marginTop:8, opacity: m.enabled ? 1 : .6}}>
            <div className="scard-h">
              <span style={{fontSize:11, fontWeight:700, color:"var(--fg-0)"}}>{m.id}</span>
              {m.notes && <span className="dimmer" style={{fontSize:9.5, overflow:"hidden", textOverflow:"ellipsis", whiteSpace:"nowrap", minWidth:0}} title={m.notes}>{m.notes}</span>}
              <div style={{flex:1}}></div>
              <Toggle on={m.enabled} onChange={() => setModel(i, { enabled: !m.enabled })} />
              <button className="btn mini" onClick={() => onTest(i)} disabled={tests["model:" + m.id] && tests["model:" + m.id].pending}>test</button>
            </div>
            {tests["model:" + m.id] && <div style={{marginBottom:6}}><TestResult r={tests["model:" + m.id]} /></div>}
            <LlmFields x={m} init={initial.modelSelection.models[i]} prefix={"modelSelection.models[" + i + "].llm"} data={data} refs={refs}
              locked={locked} override={override} unOverride={unOverride} set={p => setModel(i, p)} />
          </div>
        ))}
        {ms.models.length > 0 && <div className="snote" style={{marginTop:8}}>Roster entries are added or removed in config/mindcraft.json.</div>}
      </div>
    </>
  );
}

function SpeechCard({ which, x, init, refs, locked, override, unOverride, set, test, onTest }) {
  const tts = which === "tts";
  const prefix = "voice." + which;
  const color = tts ? "var(--rp)" : "var(--sys)";
  const f = (name) => ({ path: prefix + "." + name, refs, locked, override, unOverride, restore: () => set({ [name]: init[name] }) });
  return (
    <div className="scard" style={{borderColor: tts ? "#3ddc9733" : "#5ea2ff33", background:"linear-gradient(135deg, " + (tts ? "var(--rp-dim)" : "var(--sys-dim)") + ", transparent 55%)"}}>
      <div className="scard-h">
        <span style={{width:7, height:7, borderRadius:"50%", background:color, boxShadow:"0 0 7px " + color}}></span>
        <span className="disp" style={{fontSize:10, fontWeight:700, letterSpacing:".18em", color}}>{tts ? "TEXT TO SPEECH" : "SPEECH TO TEXT"}</span>
        <span className="dimmer" style={{fontSize:8, letterSpacing:".1em"}}>{tts ? "the bot's voice" : "hearing players"}</span>
        <div style={{flex:1}}></div>
        <button className="btn mini" onClick={onTest} disabled={test && test.pending}
          title={tts ? "speak a test line with these (unsaved) settings and play it here" : "transcribe a test line spoken by the text-to-speech endpoint"}>test</button>
      </div>
      {test && <div style={{marginBottom:6}}><TestResult r={test} /></div>}
      <div className="sgrid">
        <SField label="provider" {...f("provider")}>
          <select className="field" value={x.provider} disabled={locked(prefix + ".provider")} onChange={e => set({ provider: e.target.value })}>
            <option value="openai-compatible">OpenAI-compatible</option>
            {x.provider !== "openai-compatible" && <option value={x.provider}>{x.provider} (unsupported)</option>}
          </select>
        </SField>
        <SField label="base url" {...f("baseUrl")} className="wide">
          <input className="field" value={x.baseUrl} readOnly={locked(prefix + ".baseUrl")} spellCheck={false}
            placeholder="https://api.openai.com/v1" onChange={e => set({ baseUrl: e.target.value })} />
        </SField>
        <SField label="model" {...f("model")} className={tts ? "" : "wide"}>
          <input className="field" value={x.model} readOnly={locked(prefix + ".model")} spellCheck={false}
            placeholder={tts ? "tts-1, supertonic-3..." : "whisper-1, turbo..."} onChange={e => set({ model: e.target.value })} />
        </SField>
        {tts && <SField label="voice" {...f("voice")}>
          <input className="field" value={x.voice} readOnly={locked(prefix + ".voice")} spellCheck={false}
            placeholder="alloy (default)" onChange={e => set({ voice: e.target.value })} />
        </SField>}
        <SField label="language" {...f("language")}>
          <input className="field" value={x.language} readOnly={locked(prefix + ".language")} spellCheck={false}
            placeholder={tts ? "model default" : "detect"} onChange={e => set({ language: e.target.value })} />
        </SField>
        <SField label="timeout s" {...f("timeoutSeconds")}>
          <input className="field" type="number" min="5" max="600" step="5" value={x.timeoutSeconds} readOnly={locked(prefix + ".timeoutSeconds")}
            onChange={e => set({ timeoutSeconds: e.target.value })} />
        </SField>
        <KeyField x={x} set={set} {...f("apiKey")} restore={() => set({ key: null, clearKey: false })} />
      </div>
      {!x.model && <div className="snote" style={{marginTop:6}}>No model set: {tts ? "the bot cannot talk." : "players are not transcribed."}</div>}
    </div>
  );
}

function VoiceTab({ data, draft, initial, refs, locked, override, unOverride, setVoice, setDec, tests, onTest }) {
  const v = draft.voice, iv = initial.voice;
  const transports = data.voiceTransports || [];
  const vf = (name) => ({ path: "voice." + name, refs, locked, override, unOverride, restore: () => setVoice({ [name]: iv[name] }) });
  const lk = (name) => locked("voice." + name);
  const flag = (name, label, hint) => (
    <span key={name} style={{display:"flex", alignItems:"center", gap:6, fontSize:10.5, color:"var(--fg-1)"}} title={hint}>
      <Toggle on={v[name]} onChange={() => !lk(name) && setVoice({ [name]: !v[name] })} /> {label}
    </span>
  );
  const setSpeech = (which) => (patch) => setVoice({ [which]: { ...v[which], ...patch } });
  const setSeg = (patch) => setVoice({ segmenter: { ...v.segmenter, ...patch } });
  return (
    <>
      <div className="scard">
        <div className="scard-h">
          <span className="disp" style={{fontSize:10, fontWeight:700, letterSpacing:".18em", color:"var(--violet)"}}>VOICE CHAT</span>
          <span className="dimmer" style={{fontSize:9}}>
            {transports.length ? transports.map(t => t.id + (t.connected ? " · connected" : " · not connected")).join(", ") : "no voice-chat adapter loaded"}
          </span>
          <div style={{flex:1}}></div>
          <span style={{display:"flex", alignItems:"center", gap:6, fontSize:10, color:"var(--fg-2)"}}>enabled
            <Toggle on={v.enabled} onChange={() => !lk("enabled") && setVoice({ enabled: !v.enabled })} /></span>
        </div>
        <div className="sgrid">
          <SField label="answer by" {...vf("reply")} className="wide">
            <select className="field" value={v.reply} disabled={lk("reply")} onChange={e => setVoice({ reply: e.target.value })}>
              {VOICE_REPLY.map(([id, label]) => <option key={id} value={id}>{label}</option>)}
            </select>
          </SField>
          <SField label="talk within (blocks)" {...vf("replyDistance")}>
            <input className="field" type="number" min="1" max="512" step="1" value={v.replyDistance} readOnly={lk("replyDistance") || v.reply !== "nearby"}
              onChange={e => setVoice({ replyDistance: e.target.value })} />
          </SField>
          <SField label="listen to" {...vf("listen")}>
            <select className="field" value={v.listen} disabled={lk("listen")} onChange={e => setVoice({ listen: e.target.value })}>
              {VOICE_LISTEN.map(([id, label]) => <option key={id} value={id}>{label}</option>)}
            </select>
          </SField>
          <SField label="hear within (blocks)" {...vf("maxDistance")}>
            <input className="field" type="number" min="1" max="512" step="1" value={v.maxDistance} readOnly={lk("maxDistance")}
              onChange={e => setVoice({ maxDistance: e.target.value })} />
          </SField>
          <SField label="transport" {...vf("transport")}>
            <select className="field" value={v.transport} disabled={lk("transport")} onChange={e => setVoice({ transport: e.target.value })}>
              <option value="auto">auto (first connected)</option>
              {transports.filter(t => t.id !== "auto").map(t => <option key={t.id} value={t.id}>{t.id}</option>)}
              {v.transport !== "auto" && !transports.some(t => t.id === v.transport) && <option value={v.transport}>{v.transport} (not loaded)</option>}
            </select>
          </SField>
          <SField label="allow list" {...vf("allow")} className="wide">
            <input className="field" value={v.allow} readOnly={lk("allow") || v.listen !== "allow"} spellCheck={false}
              placeholder="names, comma separated" onChange={e => setVoice({ allow: e.target.value })} />
          </SField>
          <SField label="batch window ms" {...vf("batchWindowMs")}>
            <input className="field" type="number" min="0" max="10000" step="100" value={v.batchWindowMs} readOnly={lk("batchWindowMs")}
              onChange={e => setVoice({ batchWindowMs: e.target.value })} />
          </SField>
          <SField label="never transcribe" {...vf("ignore")} className="full">
            <input className="field" value={v.ignore} readOnly={lk("ignore")} spellCheck={false}
              placeholder="names, comma separated" onChange={e => setVoice({ ignore: e.target.value })} />
          </SField>
          <div className="sf full">
            <div className="sf-l">behavior</div>
            <div style={{display:"flex", flexWrap:"wrap", gap:"6px 14px"}}>
              {flag("bargeIn", "stop talking when someone speaks", "someone nearby starting to talk skips the rest of a normal line")}
              {flag("listenToOther", "transcribe non-player audio", "music, server sounds and other audio that is not a player")}
              <span style={{display:"flex", alignItems:"center", gap:6, fontSize:10.5, color:"var(--fg-1)"}}
                title="the decision model drops transcripts that are noise, not a message (needs decisions on)">
                <Toggle on={draft.decisions.voiceCheck} onChange={() => !locked("decisions.voiceCheck") && setDec({ voiceCheck: !draft.decisions.voiceCheck })} />
                clarity check {draft.decisions.enabled ? "" : <span className="dimmer">(decisions are off)</span>}
              </span>
            </div>
          </div>
        </div>
      </div>

      <SpeechCard which="stt" x={v.stt} init={iv.stt} refs={refs} locked={locked} override={override} unOverride={unOverride}
        set={setSpeech("stt")} test={tests["voice:stt"]} onTest={() => onTest("stt")} />
      <SpeechCard which="tts" x={v.tts} init={iv.tts} refs={refs} locked={locked} override={override} unOverride={unOverride}
        set={setSpeech("tts")} test={tests["voice:tts"]} onTest={() => onTest("tts")} />

      <div className="scard">
        <div className="scard-h">
          <span className="disp" style={{fontSize:10, fontWeight:700, letterSpacing:".18em", color:"var(--fg-2)"}}>UTTERANCES</span>
          <span className="dimmer" style={{fontSize:9}}>how speech is cut into lines</span>
        </div>
        <div className="sgrid" style={{gridTemplateColumns:"repeat(3,minmax(0,1fr))"}}>
          {SEGMENTER_FIELDS.map(([name, label, hint]) => (
            <SField key={name} label={label} path={"voice.segmenter." + name} refs={refs} locked={locked} override={override}
              unOverride={unOverride} restore={() => setSeg({ [name]: iv.segmenter[name] })}>
              <input className="field" type="number" min="0" step={/Rms$/.test(name) ? 10 : 50} value={v.segmenter[name]} title={hint}
                readOnly={locked("voice.segmenter." + name)} onChange={e => setSeg({ [name]: e.target.value })} />
            </SField>
          ))}
        </div>
      </div>
      <div className="snote">Changes apply live; turning voice on or off starts or stops it. The voice-chat mod and its adapter are installed with the bot.</div>
    </>
  );
}

function EndpointsTab({ data }) {
  const rows = [
    ...Object.keys(ROLE_META).map(r => ({ who: ROLE_META[r].label, color: ROLE_META[r].color, x: data.roles[r], note: data.roles[r].inherit ? "same as brain" : "" })),
    ...data.modelSelection.models.map(m => ({ who: "roster · " + m.id, color: "var(--task)", x: m.llm, note: m.enabled ? "" : "disabled" })),
  ];
  const d = data.decisions;
  const refs = Object.entries(data.refs || {});
  return (
    <>
      <div className="scard" style={{overflowX:"auto"}}>
        <table style={{width:"100%", borderCollapse:"collapse", fontSize:10.5, minWidth:520}}>
          <thead>
            <tr className="disp" style={{color:"var(--fg-2)", fontSize:9, letterSpacing:".14em", textAlign:"left"}}>
              <th style={{padding:"2px 6px 5px 0"}}>ROLE</th><th style={{padding:"2px 6px 5px"}}>PROVIDER</th>
              <th style={{padding:"2px 6px 5px"}}>ENDPOINT</th><th style={{padding:"2px 6px 5px"}}>MODEL</th><th style={{padding:"2px 0 5px 6px"}}>KEY</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r, i) => (
              <tr key={i} style={{borderTop:"1px solid var(--line)"}}>
                <td style={{padding:"4px 6px 4px 0", color:r.color, whiteSpace:"nowrap"}}>{r.who}{r.note && <span className="dimmer"> · {r.note}</span>}</td>
                <td style={{padding:"4px 6px"}}>{r.x.provider}</td>
                <td style={{padding:"4px 6px", color:"var(--fg-1)", wordBreak:"break-all"}}>{r.x.resolvedBaseUrl || <span className="dimmer">{r.x.kind === "acp" ? "agent CLI" : "-"}</span>}</td>
                <td style={{padding:"4px 6px", wordBreak:"break-all"}}>{r.x.model || "-"}</td>
                <td style={{padding:"4px 0 4px 6px", color: r.x.apiKey ? "var(--rp)" : "var(--fg-3)"}}>{r.x.apiKey ? "set" : "none"}</td>
              </tr>
            ))}
            <tr style={{borderTop:"1px solid var(--line)"}}>
              <td style={{padding:"4px 6px 4px 0", color:"var(--violet)"}}>DECISIONS{!d.enabled && <span className="dimmer"> · off</span>}</td>
              <td style={{padding:"4px 6px"}}>{d.provider}</td>
              <td style={{padding:"4px 6px", color:"var(--fg-1)", wordBreak:"break-all"}}>{d.url || d.defaultUrl}</td>
              <td style={{padding:"4px 6px"}}>{d.model || d.defaultModel}</td>
              <td style={{padding:"4px 0 4px 6px", color: (d.apiKey || d.apiKeyFromEnv) ? "var(--rp)" : "var(--fg-3)"}}>{d.apiKey ? "set" : d.apiKeyFromEnv ? "$" + d.apiKeyEnv : "none"}</td>
            </tr>
            {data.voice && [["STT", "var(--sys)", data.voice.stt], ["TTS", "var(--rp)", data.voice.tts]].map(([who, color, x]) => (
              <tr key={who} style={{borderTop:"1px solid var(--line)"}}>
                <td style={{padding:"4px 6px 4px 0", color}}>VOICE {who}{!data.voice.enabled && <span className="dimmer"> · off</span>}</td>
                <td style={{padding:"4px 6px"}}>{x.provider}</td>
                <td style={{padding:"4px 6px", color:"var(--fg-1)", wordBreak:"break-all"}}>{x.baseUrl}</td>
                <td style={{padding:"4px 6px"}}>{x.model || "-"}{x.voice ? " | " + x.voice : ""}</td>
                <td style={{padding:"4px 0 4px 6px", color: x.apiKey ? "var(--rp)" : "var(--fg-3)"}}>{x.apiKey ? "set" : "none"}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {refs.length > 0 && (
        <div className="scard">
          <div className="sf-l" style={{marginBottom:6}}>from references</div>
          {refs.map(([p, t]) => (
            <div key={p} style={{display:"flex", gap:8, fontSize:10.5, padding:"1px 0", flexWrap:"wrap"}}>
              <span style={{color:"var(--fg-1)"}}>{p}</span><span className="envtag">{t}</span>
            </div>
          ))}
        </div>
      )}
      {data.warnings && data.warnings.length > 0 && (
        <div className="scard" style={{borderColor:"#ffd16644"}}>
          <div className="sf-l" style={{marginBottom:6, color:"var(--gold)"}}>config warnings</div>
          {data.warnings.map((w, i) => <div key={i} style={{fontSize:10.5, color:"var(--fg-1)", padding:"1px 0"}}>{w}</div>)}
        </div>
      )}
      <div className="snote">The dashboard API (address, port, auth key) is not editable here; change it in config/mindcraft.json and restart.</div>
    </>
  );
}
