import React, { useEffect, useRef, useState } from 'react'
import { ArrowDown, ArrowUp, Check, ChevronRight, LoaderCircle, Pickaxe, SquareTerminal, UserRound } from 'lucide-react'
import { request } from './api.js'

const clock = new Intl.DateTimeFormat([], { hour:'2-digit', minute:'2-digit' })

// Turn a bounded replay into a conversation. Never resurrect intervention controls
// from this log. Only the server's current pending request can create one.
function activity(events, detailed) {
  const rows = []
  const pending = new Map()
  let stream
  for (const { id, type, timestamp, data } of events) {
    const row = { id, type, timestamp }
    const add = (name, text, kind) => text && rows.push({ ...row, name, text, kind })
    switch (type) {
      case 'llm_token':
        if (!stream) stream = { ...row, kind:'stream', text:'' }
        stream.text += data.text
        break
      case 'llm_request': case 'llm_response': case 'turn_end':
        stream = null
        if (detailed && type === 'llm_response') add('Model', (data.prompt_tokens || 0) + ' input · ' + (data.completion_tokens || 0) + ' output tokens', 'detail')
        break
      case 'message_received': add(data.sender, data.content, 'user'); break
      case 'dashboard_directive': add('You', data.objective, 'user'); break
      case 'response_text': stream = null; add(null, data.content); break
      case 'chat_sent': add('Game chat', data.message); break
      case 'voice_transcript': add(data.speaker, data.text, 'user'); break
      case 'voice_speak': add('Voice', data.text); break
      case 'budget_warning': add('Model budget', 'Approaching ' + data.limit); break
      case 'budget_paused': add('Model budget', 'Paused at the ' + data.limit + ' limit.', 'error'); break
      case 'budget_resumed': add('Model budget', 'Requests resumed.'); break
      case 'brain_error': case 'error':
        stream = null
        add('Error', data.message || 'Unknown error', 'error')
        break
      case 'brain_thinking': case 'thinking':
        if (detailed) add(type === 'thinking' ? 'Task reasoning' : 'Brain reasoning', data.content, 'detail')
        break
      case 'self_prompt': add('Goal', data.goal, 'detail'); break
      case 'mode_triggered': add('Mode', data.mode_name, 'detail'); break
      case 'rp_transform': add('Roleplay', data.transformed); break
      case 'rp_suppressed': if (detailed) add('Suppressed', data.intended, 'detail'); break
      case 'acp_tool': if (data.phase !== 'start') add(data.title, data.result || data.phase, 'detail'); break
      case 'brain_tool_call': case 'tool_call':
      case 'brain_tool_result': case 'tool_result': {
        const brain = type.startsWith('brain')
        const key = (brain ? 'brain:' : 'task:') + (data.tool_call_id || data.tool_name)
        const call = pending.get(key)
        if (type.endsWith('call')) {
          const tool = { ...row, kind:'tool', name:data.tool_name, args:data.arguments, brain }
          rows.push(tool)
          pending.set(key, tool)
        } else if (call) {
          call.status = data.status
          call.code = data.code
          call.result = data.result || data.status || 'Completed'
          pending.delete(key)
        } else add(data.tool_name, data.result, 'detail')
        break
      }
    }
  }
  if (stream) rows.push(stream)
  return rows
}

function Tool({ row }) {
  const failed = row.status ? row.status !== 'ok' : /^(error|failed|cancelled)/i.test(row.result)
  return <details className="tool">
    <summary>
      <SquareTerminal size={16} />
      <strong>{row.name}</strong>
      <span>{row.result || row.args}</span>
      {failed ? <small className="negative">{row.status || 'failed'}</small> : row.result ? <Check className="positive" size={15}/> : null}
      <ChevronRight className="chevron" size={14}/>
    </summary>
    <pre>{row.brain ? 'Brain' : 'Task'} · {clock.format(row.timestamp)}{'\n'}{row.args}{'\n'}{row.code && row.code + ' · '}{row.result}</pre>
  </details>
}

function Row({ row, player, recording }) {
  const [rated, setRated] = useState('')
  const [error, setError] = useState('')
  async function rate(rating) {
    try {
      await request('training/label', { target:'event:' + row.id, rating, note:'' })
      setRated(rating)
      setError('')
    } catch (e) { setError(e.message) }
  }
  const user = row.kind === 'user'
  return <div className={'entry ' + (row.kind || '')}>
    {row.kind === 'tool' ? <Tool row={row}/> : row.kind === 'detail' ?
      <details><summary>{row.name} · {clock.format(row.timestamp)}</summary><pre>{row.text}</pre></details> : <>
      <div className="byline">
        {user ? <UserRound size={15}/> : <Pickaxe size={15}/>}
        <strong>{row.name || player}</strong><time>{clock.format(row.timestamp)}</time>
      </div>
      <div className="message">{row.text}</div>
    </>}
    {recording && ['response_text','tool_call','brain_tool_call','chat_sent','rp_transform'].includes(row.type) &&
      <div className="ratings">{['up','down'].map(value => <button key={value} aria-pressed={rated === value}
        onClick={() => rate(value)}>Rate {value}</button>)}{error}</div>}
  </div>
}

export function Activity({ events, player, busy, detailed, recording }) {
  const rows = React.useMemo(() => activity(events, detailed), [events, detailed])
  const scroller = useRef(null)
  const [follow, setFollow] = useState(true)
  useEffect(() => {
    if (follow) scroller.current.scrollTop = scroller.current.scrollHeight
  }, [follow, rows, busy])
  return <div className="feed-wrap">
    <div className="feed" ref={scroller} onScroll={e => {
      const el = e.currentTarget
      setFollow(el.scrollHeight - el.scrollTop - el.clientHeight < 60)
    }}>
      <div className="column">
        {!rows.length && !busy && <div className="welcome">
          <Pickaxe size={30} strokeWidth={1.6}/>
          <h2>What should {player} do?</h2>
          <p>Give the player a task here, or start a plan to work through the details first.</p>
        </div>}
        {rows.map(row => <Row key={row.id} row={row} player={player} recording={recording}/>)}
        {busy && <div className="working"><LoaderCircle size={15}/> Working…</div>}
      </div>
    </div>
    {!follow && <button className="jump" onClick={() => setFollow(true)}><ArrowDown size={15}/> Latest</button>}
  </div>
}

export function Composer({ draft, setDraft, send, busy, error, model, disabled }) {
  return <div className="composer-wrap column">
    {error && <p role="alert">{error}</p>}
    <div className="composer">
      <textarea aria-label="Task" rows={2} placeholder="Give the player a task…" value={draft} readOnly={busy}
        onChange={e => setDraft(e.target.value)} onKeyDown={e => {
          if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
            e.preventDefault()
            if (!busy && !disabled && draft.trim()) send()
          }
        }}/>
      <div className="composer-actions">
        <Pickaxe size={15}/><span>Task</span><span className="model">{model}</span>
        <button className="send" disabled={busy || disabled || !draft.trim()} onClick={send}>Send task <ArrowUp size={16}/></button>
      </div>
    </div>
  </div>
}

export function Intervention({ current, refresh, disabled }) {
  const [args, setArgs] = useState(current.args)
  const [note, setNote] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function resolve(action) {
    setBusy(true)
    try {
      const data = {}
      if (action === 'execute') {
        data.args = JSON.parse(args)
        if (!data.args || typeof data.args !== 'object' || Array.isArray(data.args)) throw new Error('Enter a JSON object.')
      }
      if (action === 'inject') data.message = note.trim()
      await request('brain/' + action + '?id=' + encodeURIComponent(current.id), data)
    } catch (e) { setError(e.message) }
    finally { await refresh(); setBusy(false) }
  }
  return <fieldset className="intervention column" disabled={busy || disabled}>
    <strong>Review action · {current.tool}</strong>
    <textarea aria-label="Tool arguments" value={args} onChange={e => setArgs(e.target.value)}/>
    <div className="choices">
      <button onClick={() => resolve(args === current.args ? 'resume' : 'execute')}>{args === current.args ? 'Run once' : 'Run edited'}</button>
      <button onClick={() => resolve('skip')}>Skip</button>
      <button onClick={() => resolve('abort')}>Abort</button>
    </div>
    <details><summary>Give feedback instead</summary>
      <input aria-label="Feedback" value={note} onChange={e => setNote(e.target.value)}/>
      <button disabled={!note.trim()} onClick={() => resolve('inject')}>Submit feedback</button>
    </details>
    {error && <p role="alert">{error}</p>}
  </fieldset>
}
