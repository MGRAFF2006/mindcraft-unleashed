import React, { useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
import {
  ArrowUp, ArrowUpRight, FileText, LoaderCircle, Pencil, Plus, Route, Trash2,
} from "lucide-react";
import { apiFetch, request } from "./api.js";
import "./planning.css";

// One key per plan so two open dashboards never overwrite each other's thread list.
// Only the profile name scopes these keys. Credentials never enter the store.
function planStore(scope) {
  const prefix = "mindcraft.plans.v1:" + JSON.stringify(scope) + ":";
  let snapshot = { threads: [], temporary: false };
  const listeners = new Set();

  function read(key) {
    const stored = localStorage.getItem(key);
    try {
      const plan = JSON.parse(stored);
      if (plan && key === prefix + plan.id && typeof plan.title === "string" &&
          typeof plan.draft === "string" && Array.isArray(plan.messages) &&
          plan.messages.length % 2 === 0 && plan.messages.every((m, i) =>
            m?.role === (i % 2 ? "assistant" : "user") && typeof m.content === "string"
          )) return plan;
    } catch { /* Leave a damaged entry untouched without hiding other plans. */ }
    return null;
  }

  function load() {
    try {
      const threads = Object.keys(localStorage).filter(key => key.startsWith(prefix))
        .map(read).filter(Boolean).sort((a, b) => b.updated - a.updated);
      snapshot = { threads, temporary: false };
    } catch {
      snapshot = { ...snapshot, temporary: true };
    }
  }

  function onStorage(event) {
    if (snapshot.temporary || (event.key && !event.key.startsWith(prefix))) return;
    load();
    listeners.forEach(notify => notify());
  }

  function write(id, plan) {
    const threads = snapshot.threads.filter(p => p.id !== id);
    if (plan) threads.unshift(plan);
    try {
      if (plan) localStorage.setItem(prefix + id, JSON.stringify(plan));
      else localStorage.removeItem(prefix + id);
    } catch {
      snapshot = { ...snapshot, temporary: true };
    }
    snapshot = { ...snapshot, threads };
    listeners.forEach(notify => notify());
  }

  if (scope) load();
  return {
    getSnapshot: () => snapshot,
    subscribe(notify) {
      listeners.add(notify);
      window.addEventListener("storage", onStorage);
      return () => {
        listeners.delete(notify);
        window.removeEventListener("storage", onStorage);
      };
    },
    save(plan) { write(plan.id, { ...plan, updated: Date.now() }); },
    remove(id) { write(id, null); },
  };
}

// Preserve the full local conversation, sending only complete recent turns within
// the server's context limits. The request starts and ends with a user message.
function contextFor(plan) {
  const question = { role: "user", content: plan.draft.trim() };
  const messages = [question];
  let remaining = 32000 - question.content.length;
  for (let i = plan.messages.length - 2; i >= 0 && messages.length < 31; i -= 2) {
    const user = plan.messages[i];
    const reply = plan.messages[i + 1];
    remaining -= user.content.length + reply.content.length;
    if (remaining < 0) break;
    messages.unshift(user, reply);
  }
  return messages;
}

export function usePlans(scope) {
  const store = useMemo(() => planStore(scope), [scope]);
  const { threads, temporary } = useSyncExternalStore(store.subscribe, store.getSnapshot);
  const [selected, select] = useState(null);
  const [failure, setFailure] = useState(null);
  const [pending, setPending] = useState(null);
  const inFlight = useRef(null);
  const active = threads.find(p => p.id === selected) ?? null;

  useEffect(() => {
    select(null);
    setPending(null);
    setFailure(null);
    window.addEventListener("pagehide", cancel);
    return () => {
      window.removeEventListener("pagehide", cancel);
      cancel();
    };
  }, [store]);

  function cancel() {
    const current = inFlight.current;
    if (!current) return;
    inFlight.current = null;
    current.controller.abort();
    setPending(null);
    // Keepalive lets the request survive navigation. The ID only matches this turn.
    apiFetch("/api/plan/cancel", {
      method: "POST", headers: current.headers, keepalive: true
    }).catch(() => {});
  }

  function create() {
    const id = crypto.getRandomValues(new Uint32Array(4)).join("-");
    store.save({ id, title: "Untitled plan", draft: "", messages: [] });
    select(id);
  }

  async function ask() {
    if (pending || !active?.draft.trim()) return;
    const { id, draft, messages } = active;
    const context = contextFor(active);
    const question = context.at(-1);
    const controller = new AbortController();
    const headers = { "X-Plan-Request": crypto.getRandomValues(new Uint32Array(4)).join("-") };
    inFlight.current = { controller, headers };
    setPending({ id, question });
    setFailure(null);
    try {
      // The server allows up to two minutes for a model response.
      const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(130_000)]);
      const result = await request("plan", { messages: context }, signal, headers);
      if (typeof result.reply !== "string" || !result.reply.trim()) throw new Error("The planner returned an empty reply.");
      if (controller.signal.aborted) return;

      // The user can switch plans, rename one or edit a draft in another tab while waiting.
      const current = store.getSnapshot().threads.find(p => p.id === id);
      if (!current) return;
      if (current.messages.length !== messages.length) throw new Error("Another tab updated this plan. Check the latest reply.");
      store.save({
        ...current,
        title: !messages.length && current.title === "Untitled plan"
          ? question.content.replace(/\s+/g, " ").slice(0, 64) : current.title,
        messages: [...messages, question, { role: "assistant", content: result.reply }],
        draft: current.draft === draft ? "" : current.draft,
      });
    } catch (error) {
      if (!controller.signal.aborted) setFailure({ id, message: error.message });
    } finally {
      if (!controller.signal.aborted) {
        inFlight.current = null;
        setPending(null);
      }
    }
  }

  return {
    ready: !!scope, threads, active, temporary, select, create, ask, cancel, pending,
    error: failure?.id === active?.id ? failure?.message : null,
    update(fields) { store.save({ ...active, ...fields }); },
    remove() { store.remove(active.id); select(null); },
  };
}

export function PlansNav({ plans, onSelect }) {
  return (
    <section className="plans-nav" aria-label="Planning threads">
      <div className="plans-heading">Planning</div>
      <button className="plans-row" disabled={!plans.ready} onClick={() => { plans.create(); onSelect?.(); }}>
        <Plus size={16} /> New plan
      </button>
      <div className="plans-list">
        {plans.threads.map(plan => (
          <button key={plan.id} className="plans-row" title={plan.title}
            aria-current={plans.active?.id === plan.id ? "page" : undefined}
            onClick={() => { plans.select(plan.id); onSelect?.(); }}>
            {plans.pending?.id === plan.id ? <LoaderCircle className="plan-spin" size={15} /> : <FileText size={15} />}
            <span>{plan.title}</span>
          </button>
        ))}
      </div>
      {plans.temporary && <p role="alert">Browser storage unavailable. Changes may be lost on reload.</p>}
    </section>
  );
}

function PlanDialog({ plans, action, onClose, onHandoff }) {
  const dialog = useRef(null);
  const [value, setValue] = useState(action.text);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => {
    const element = dialog.current;
    element.showModal();
    return () => element.close();
  }, []);

  const rename = action.type === "rename";
  const remove = action.type === "remove";
  async function submit(event) {
    event.preventDefault();
    if (busy) return;
    if (remove) plans.remove();
    else if (rename) plans.update({ title: value.trim() });
    else {
      setBusy(true);
      try {
        await onHandoff(value.trim());
      } catch (e) {
        setError(e.message || "Could not send this task. Check Main before trying again.");
        setBusy(false);
        return;
      }
    }
    onClose();
  }

  return (
    <dialog className="plan-modal" ref={dialog} aria-labelledby="plan-dialog-title"
      onCancel={event => busy ? event.preventDefault() : onClose()}>
      <form onSubmit={submit}>
        <h2 id="plan-dialog-title">{remove ? "Delete this plan?" : rename ? "Rename plan" : "Review handoff"}</h2>
        {remove ? (
          <p>“{plans.active.title}” and its messages will be removed from this browser.</p>
        ) : rename ? (
          <input aria-label="Plan name" value={value} onChange={event => setValue(event.target.value)} maxLength={100} />
        ) : (
          <>
            <p>Only this text goes to Main. Sending it can interrupt the player’s current task.</p>
            <textarea aria-label="Main task" value={value} onChange={event => setValue(event.target.value)} disabled={busy} />
          </>
        )}
        {error && <p role="alert">{error}</p>}
        <div className="plan-actions">
          <button type="button" onClick={onClose} disabled={busy}>Cancel</button>
          <button className={remove ? "plan-remove" : "plan-submit"} disabled={busy || (!remove && !value.trim())}>
            {remove ? "Delete permanently" : rename ? "Save name" : busy ? "Sending…" : "Send to Main"}
          </button>
        </div>
      </form>
    </dialog>
  );
}

export function PlanView({ plans, onHandoff }) {
  const { active, pending, error } = plans;
  const waiting = pending?.id === active.id;
  const [action, setAction] = useState(null);
  const composer = useRef(null);
  const thread = useRef(null);
  const shortened = contextFor(active).length <= active.messages.length;

  useEffect(() => {
    const el = thread.current;
    const reply = el.lastElementChild;
    if (reply?.matches(".plan-reply") && reply.offsetHeight > el.clientHeight - 40) {
      el.scrollTop += reply.getBoundingClientRect().top - el.getBoundingClientRect().top - 16;
    } else {
      el.scrollTop = el.scrollHeight;
    }
  }, [active.id, active.messages.length, waiting]);
  useEffect(() => {
    if (!waiting && window.matchMedia("(pointer:fine)").matches) composer.current.focus();
  }, [active.id, waiting]);

  return (
    <section className="plan-view" aria-label="Planning">
      <div className="plan-bar">
        <Route size={16} /> Planning only
        <button aria-label="Rename plan" title="Rename plan" onClick={() => setAction({ type: "rename", text: active.title })}>
          <Pencil size={15} />
        </button>
        <button aria-label="Delete plan" title="Delete plan" disabled={waiting} onClick={() => setAction({ type: "remove" })}>
          <Trash2 size={15} />
        </button>
      </div>
      <div className="plan-history" ref={thread} role="log" aria-label="Planning messages">
        {!active.messages.length && !waiting && (
          <div className="plan-start">
            <Route size={28} strokeWidth={1.6} />
            <h2>What would you like to plan?</h2>
            <p>Ask your configured model to think through a task. It can’t see or control the player. You choose what goes to Main.</p>
          </div>
        )}
        {active.messages.map((message, index) => message.role === "user" ? (
          <div className="plan-prompt" key={index}>{message.content}</div>
        ) : (
          <article key={index} className="plan-reply">
            <div className="plan-byline"><Route size={16} /> Planner</div>
            <div>{message.content}</div>
            <button onClick={() => setAction({ type: "handoff", text: message.content })}>
              Review handoff <ArrowUpRight size={15} />
            </button>
          </article>
        ))}
        {waiting && <>
          <div className="plan-prompt">{pending.question.content}</div>
          <div className="plan-byline"><LoaderCircle className="plan-spin" size={16} /> Planning…</div>
        </>}
      </div>
      <div className="plan-bottom">
        {error && <p role="alert">{error}</p>}
        <div className="plan-composer">
          <textarea ref={composer} rows={2} placeholder="Ask the planner…" aria-label="Planning message"
            maxLength={32000} disabled={waiting} value={waiting ? "" : active.draft}
            onChange={event => plans.update({ draft: event.target.value })}
            onKeyDown={event => {
              if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing) {
                event.preventDefault();
                plans.ask();
              }
            }} />
          <div className="plan-actions">
            <span>{plans.temporary ? "Unsaved changes" : pending && !waiting ? "Planner busy" :
              shortened ? "Using recent turns only" : "Saved in this browser"}</span>
            {waiting ? <button onClick={plans.cancel}>Cancel request</button> :
            <button className="plan-submit" disabled={!!pending || !active.draft.trim()} onClick={plans.ask}>
              {error ? "Retry" : "Ask planner"} <ArrowUp size={15} />
            </button>}
          </div>
        </div>
      </div>
      {action && <PlanDialog plans={plans} action={action} onClose={() => setAction(null)} onHandoff={onHandoff} />}
    </section>
  );
}
