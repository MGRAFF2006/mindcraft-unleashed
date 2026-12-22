import React, { useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
import {
  Archive, ArrowUp, ChevronDown, FileText, LoaderCircle, MessageCircle, Play, Trash2,
} from "lucide-react";
import { apiFetch, request } from "./api.js";
import "./planning.css";

// Archive keys use the original profile name. The operator thread uses [profile, world].
// Neither the credential nor the selected model is part of the key.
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
    latest(id) {
      // Storage events may still be queued when a network response arrives.
      if (!snapshot.temporary) {
        try { return read(prefix + id); } catch { /* Use the in-memory copy. */ }
      }
      return snapshot.threads.find(plan => plan.id === id);
    },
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
    messages.unshift({ role: "user", content: user.content }, { role: "assistant", content: reply.content });
  }
  return messages;
}

const newId = () => crypto.getRandomValues(new Uint32Array(4)).join("-");
const empty = { id: "operator", title: "Conversation", draft: "", messages: [], revision: "empty" };
const GOAL_LIMIT = 4000;

export function usePlans(profile, scope) {
  const archive = useMemo(() => planStore(profile), [profile]);
  const { threads } = useSyncExternalStore(archive.subscribe, archive.getSnapshot);
  const store = useMemo(() => planStore(scope && profile ? [profile, scope] : null), [profile, scope]);
  const saved = useSyncExternalStore(store.subscribe, store.getSnapshot);
  const [selected, select] = useState(null);
  const [error, setError] = useState("");
  const [pending, setPending] = useState(null);
  const inFlight = useRef(null);
  const archived = threads.find(p => p.id === selected);
  const conversation = saved.threads[0] || empty;

  useEffect(() => {
    select(null);
    setPending(null);
    setError("");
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
    apiFetch("/api/plan/cancel", {
      method: "POST", headers: current.headers, keepalive: true
    }).catch(() => {});
  }

  function record(source, question, reply, clearDraft) {
    const current = store.latest(source.id) || empty;
    // Draft edits can coexist with a pending turn. A new conversation or
    // completed turn invalidates the response, even at the same message count.
    if (current.revision !== source.revision) return false;
    store.save({
      ...current,
      revision: newId(),
      messages: [...current.messages, question, reply],
      draft: clearDraft && current.draft === source.draft ? "" : current.draft,
    });
    return true;
  }

  async function ask() {
    if (!profile || !scope || inFlight.current || !conversation.draft.trim()) return;
    const context = contextFor(conversation);
    const question = context.at(-1);
    const controller = new AbortController();
    const headers = {
      "X-Plan-Request": newId(),
      "X-Operator-Scope": scope,
    };
    inFlight.current = { controller, headers };
    setPending(question);
    setError("");
    try {
      const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(130_000)]);
      const result = await request("plan", { messages: context }, signal, headers);
      if (typeof result.reply !== "string" || !result.reply.trim()) throw new Error("The planner returned an empty reply.");
      if (!controller.signal.aborted) record(conversation, question, { role: "assistant", content: result.reply }, true);
    } catch (error) {
      if (!controller.signal.aborted) setError(error.message);
    } finally {
      if (!controller.signal.aborted) {
        inFlight.current = null;
        setPending(null);
      }
    }
  }

  return {
    threads, archived, conversation, temporary: saved.temporary, select, ask, cancel, pending, error,
    ready: !!scope && !!profile,
    edit(draft) {
      setError("");
      const current = store.latest(conversation.id) || empty;
      store.save({ ...current, draft, revision: current === empty ? newId() : current.revision });
    },
    remove() {
      if (archived) archive.remove(archived.id);
      else store.remove(conversation.id);
      select(null);
      setError("");
    },
    accepted(message, review) {
      setError("");
      return record(review.source, { role: "user", content: message },
        { role: "assistant", content: "Goal accepted for planning.", accepted: true }, review.fromDraft);
    },
  };
}

export function PlansNav({ plans, onSelect }) {
  if (!plans.threads.length) return null;
  return (
    <details className="plans-nav">
      <summary className="nav-row"><Archive size={16}/>Earlier plans<ChevronDown size={14}/></summary>
      <div className="plans-list">
        {plans.threads.map(plan => (
          <button key={plan.id} className="plans-row" title={plan.title}
            aria-current={plans.archived?.id === plan.id ? "page" : undefined}
            onClick={() => { plans.select(plan.id); onSelect(); }}>
            <FileText size={15}/><span>{plan.title}</span>
          </button>
        ))}
      </div>
    </details>
  );
}

function PlanDialog({ plans, action, onClose, onRun, unavailable, currentGoal }) {
  const dialog = useRef(null);
  const [value, setValue] = useState(action.text);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => {
    const element = dialog.current;
    element.showModal();
    return () => element.close();
  }, []);

  const remove = action.remove;
  async function submit(event) {
    event.preventDefault();
    if (busy) return;
    if (remove) plans.remove();
    else {
      setBusy(true);
      try {
        await onRun(value.trim(), action);
      } catch (e) {
        setError(e.message);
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
        <h2 id="plan-dialog-title">{remove ? plans.archived ? "Delete this plan?" : "Clear conversation?" : "Review goal"}</h2>
        {remove ? (
          <p>Remove these messages and the draft from this browser. The player’s goals and memory stay intact.</p>
        ) : (
          <>
            <p>Only this text goes to the coordinator. It plans the work and lets the player choose how to do it.</p>
            {currentGoal && value.trim() !== currentGoal && <p>The current goal will pause with its progress saved.</p>}
            <textarea aria-label="Goal" value={value} onChange={event => setValue(event.target.value)} disabled={busy}/>
            {value.trim().length > GOAL_LIMIT && <p role="alert">Shorten the goal to {GOAL_LIMIT} characters or fewer.</p>}
            {unavailable && <p role="alert">{unavailable}</p>}
          </>
        )}
        {error && <p role="alert">{error}</p>}
        <div className="plan-actions">
          <button type="button" onClick={onClose} disabled={busy}>Cancel</button>
          <button className={remove ? "plan-remove" : "plan-submit"}
            disabled={busy || (!remove && (!!unavailable || !value.trim() || value.trim().length > GOAL_LIMIT))}>
            {remove ? "Delete permanently" : busy ? "Sending…" : "Run goal"}
          </button>
        </div>
      </form>
    </dialog>
  );
}

export function PlanView({ plans, onRun, unavailable, currentGoal, intervention }) {
  const { archived, conversation, pending, error } = plans;
  const active = archived || conversation;
  const [action, setAction] = useState(null);
  const thread = useRef(null);
  const shortened = contextFor(active).length <= active.messages.length;
  const waiting = pending && !archived;
  const emptyThread = !active.messages.length && !waiting;

  useEffect(() => {
    const el = thread.current;
    const reply = el.lastElementChild;
    if (reply?.matches(".plan-reply") && reply.offsetHeight > el.clientHeight - 40) {
      el.scrollTop += reply.getBoundingClientRect().top - el.getBoundingClientRect().top - 16;
    } else {
      el.scrollTop = el.scrollHeight;
    }
  }, [active.id, active.messages.length, waiting]);

  return (
    <section className="plan-view" aria-label="Operator conversation">
      <div className="plan-bar">
        {archived ? <><Archive size={15}/> Archived plan</> :
          <span>{plans.temporary ? "Browser storage unavailable. Changes may be lost." :
            plans.ready ? "Saved in this browser" : "Join a world to open its conversation."}</span>}
        <button aria-label={archived ? "Delete plan" : "Clear conversation"} title={archived ? "Delete plan" : "Clear conversation"}
          disabled={!!pending || (!archived && emptyThread && !active.draft)} onClick={() => setAction({ remove: true })}>
          <Trash2 size={15}/>
        </button>
      </div>
      <div className="plan-history" ref={thread} role="log" aria-label="Conversation messages">
        {emptyThread && !archived && (
          <div className="plan-start">
            <MessageCircle size={28} strokeWidth={1.6}/>
            <h2>What should we work on?</h2>
            <p>Discuss an idea or give the player a goal. You can review and edit the goal before anything starts.</p>
          </div>
        )}
        {active.messages.map((message, index) => message.role === "user" ? (
          <div className="plan-prompt" key={index}>{message.content}</div>
        ) : message.accepted ? (
          <div className="plan-byline" key={index}><Play size={14}/>{message.content}</div>
        ) : (
          <article key={index} className="plan-reply">
            <div className="plan-byline"><MessageCircle size={16}/> {archived ? "Planner" : "Coordinator"}</div>
            <div>{message.content}</div>
            <button disabled={!!pending} onClick={() => setAction({ text: message.content, source: conversation })}>
              Review goal <Play size={14}/>
            </button>
          </article>
        ))}
        {archived && active.draft && <article className="plan-reply">
          <div className="plan-byline">Saved draft</div><div>{active.draft}</div>
          <button disabled={!!pending} onClick={() => setAction({ text: active.draft, source: conversation })}>Review goal <Play size={14}/></button>
        </article>}
        {waiting && <>
          <div className="plan-prompt">{pending.content}</div>
          <div className="plan-byline"><LoaderCircle className="plan-spin" size={16}/> Thinking…</div>
        </>}
      </div>
      {intervention || (!archived && <div className="plan-bottom">
        {error && <p role="alert">{error}</p>}
        <div className="plan-composer">
          <textarea rows={2} placeholder="Ask a question or describe a goal…" aria-label="Message"
            maxLength={32000} disabled={!!waiting || !plans.ready} value={waiting ? "" : active.draft}
            onChange={event => plans.edit(event.target.value)}
            onKeyDown={event => {
              if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing) {
                event.preventDefault();
                plans.ask();
              }
            }}/>
          <div className="plan-actions">
            <span>{shortened ? "Discuss uses recent messages only" : "Discuss won’t start work"}</span>
            {waiting ? <button onClick={plans.cancel}>Cancel request</button> : <>
              <button disabled={!active.draft.trim()} onClick={() => setAction({ text: active.draft, source: conversation, fromDraft: true })}>
                Review goal <Play size={14}/>
              </button>
              <button className="plan-submit" disabled={!active.draft.trim() || !plans.ready} onClick={plans.ask}>
                {error ? "Retry" : "Discuss"} <ArrowUp size={15}/>
              </button>
            </>}
          </div>
        </div>
      </div>)}
      {action && <PlanDialog plans={plans} action={action} onClose={() => setAction(null)} onRun={onRun}
        unavailable={unavailable} currentGoal={currentGoal}/>}
    </section>
  );
}
