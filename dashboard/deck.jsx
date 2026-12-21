import React, { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { Activity as Pulse, FileClock, Map, PanelLeft, PanelRight, Pause, Play, Settings, SlidersHorizontal, Square, UserRound, X } from 'lucide-react'
import { request, usePoll, useStream } from './api.js'
import { Activity, Composer, Intervention } from './Activity.jsx'
import { Inspector } from './Inspector.jsx'
import { SettingsModal, ShareModal, PackDevModal } from './Panels.jsx'
import { usePlans, PlansNav, PlanView } from './Planning.jsx'
import './deck.css'

function Brand() {
  return <div className="brand">
    <svg width="26" height="28" viewBox="0 0 26 28" aria-hidden="true">
      <path fill="#bce6ad" d="M1 7 13 1 25 7 13 13Z"/>
      <path fill="#82b594" d="M1 9 13 15V27L1 21Z"/>
      <path fill="#548773" d="M15 15 25 10V21L15 26Z"/>
      <path fill="#46665a" d="M4 13 8 15V19L4 17ZM9 20 12 21.5V25L9 23.5Z"/>
    </svg>
    Mindcraft
  </div>
}

function useCompact() {
  const [compact, setCompact] = useState(() => matchMedia('(max-width: 1000px)').matches)
  useEffect(() => {
    const media = matchMedia('(max-width: 1000px)')
    const update = () => setCompact(media.matches)
    media.addEventListener('change', update)
    return () => media.removeEventListener('change', update)
  }, [])
  return compact
}

function App() {
  const compact = useCompact()
  const [nav, setNav] = useState(!compact)
  const [view, setView] = useState(compact ? null : 'Player')
  const [draft, setDraft] = useState('')
  const [settings, setSettings] = useState(false)
  const [share, setShare] = useState(null)
  const [pack, setPack] = useState(false)
  const [detail, setDetail] = useState(false)
  const [error, setError] = useState('')
  const [pending, setPending] = useState(false)
  const [stopping, setStopping] = useState(false)
  const [sending, setSending] = useState(false)
  const [sendError, setSendError] = useState('')
  const [status, refresh, statusError] = usePoll('status')
  const [config, loadConfig] = usePoll('config', 30000)
  const [training, loadTraining] = usePoll('training', 30000)
  const { events, online, historyError, visionSeq } = useStream(refresh)
  const plans = usePlans(status?.name)
  const player = status?.name || 'the player'
  const disabled = !status?.connected || !!statusError || !online
  const pause = status?.paused
  const waiting = status?.intervention
  const closeNav = () => { if (compact) setNav(false) }
  const main = () => { plans.select(null); closeNav() }
  const inspect = name => { setView(view === name ? null : name); closeNav() }
  useEffect(() => {
    setNav(!compact)
    setView(compact ? null : 'Player')
  }, [compact])
  useEffect(() => {
    const key = e => {
      if (e.key !== 'Escape' || document.querySelector('dialog[open],.modal-back')) return
      if (compact && nav) setNav(false)
      else setView(null)
    }
    window.addEventListener('keydown', key)
    return () => window.removeEventListener('keydown', key)
  }, [compact, nav])

  async function control(path) {
    const markBusy = path === 'stop' ? setStopping : setPending
    markBusy(true)
    setError('')
    try {
      await request(path, {})
      await refresh()
    } catch (e) { setError(e.message) }
    finally { markBusy(false) }
  }

  async function submit(objective) {
    if (disabled) throw new Error('Wait for the player to connect before sending a task.')
    if (waiting) throw new Error('Review the pending action in Main first.')
    if (sending) throw new Error('Another task is being sent. Check Main before continuing.')
    setSending(true)
    try {
      await request('brain/directive', { objective })
      refresh()
    } finally { setSending(false) }
  }

  async function sendDraft() {
    setSendError('')
    try {
      await submit(draft.trim())
      setDraft('')
    } catch (e) { setSendError(e.message) }
  }

  return <div className="deck">
    {compact && (nav || view) && <button className="shade" aria-label="Dismiss panel" onClick={() => { setNav(false); setView(null) }}/>}
    {nav && <nav aria-label="Navigation">
      <div className="nav-head"><Brand/>{compact && <button onClick={closeNav} aria-label="Close navigation"><X size={17}/></button>}</div>
      <button className="nav-row" aria-current={!plans.active ? 'page' : undefined} onClick={main}>
        <Pulse size={16}/>Main{waiting && <span className="notice" aria-hidden="true"/>}
      </button>
      <PlansNav plans={plans} onSelect={closeNav}/>
      <div className="tools">
        {[[UserRound,'Player'], [Map,'World'], [SlidersHorizontal,'Behavior'], [FileClock,'Session']].map(([Icon,name]) =>
          <button className="nav-row" key={name} aria-pressed={view === name} onClick={() => inspect(name)}><Icon size={16}/>{name}</button>)}
        <button className="nav-row" onClick={() => { closeNav(); setSettings(true) }}><Settings size={16}/>Settings</button>
      </div>
    </nav>}
    <main>
      <header>
        <button className="icon" aria-label="Toggle navigation" title="Toggle navigation" onClick={() => setNav(!nav)}><PanelLeft size={17}/></button>
        <h1>{plans.active?.title || 'Main'}</h1>
        <span className={'state ' + (!disabled && !pause ? 'live' : '')}>
          {!online || statusError ? 'Reconnecting' : !status?.connected ? 'Out of world' : pause ? 'Paused' : 'Live'}
        </span>
        <div className="controls">
          <button disabled={pending || disabled} onClick={() => control(pause ? 'brain/unpause?id=' + encodeURIComponent(waiting?.id || '') : 'brain/pause')}
            title={pause ? 'Continue all actions, including the pending action' : 'Pause before the next tool call'}>
            {pause ? <Play size={14}/> : <Pause size={14}/>}{pause ? 'Resume' : 'Pause'}
          </button>
          <button className="stop" disabled={stopping} onClick={() => control('stop')}><Square size={13}/>Stop</button>
          <button className="icon" title="Toggle player panel" aria-label="Toggle player panel" onClick={() => setView(view ? null : 'Player')}><PanelRight size={17}/></button>
        </div>
      </header>
      {(error || statusError || historyError || (online && status && !status.connected)) &&
        <div className="banner" role="alert">{error || statusError || (historyError ? 'Activity history unavailable' : 'Player is out of world. You can still plan.')}</div>}
      {plans.active ? <>
        {waiting && <button className="banner" onClick={main}>Review {waiting.tool} in Main</button>}
        <PlanView key={plans.active.id} plans={plans} onHandoff={async text => { await submit(text); main() }}/>
      </> : <>
        <div className="feed-head column">
          <strong>Activity</strong>
          <button aria-pressed={detail} onClick={() => setDetail(!detail)}>{detail ? 'Hide details' : 'Show details'}</button>
        </div>
        <Activity events={events} player={player} busy={status?.is_processing && !waiting && !disabled} detailed={detail} recording={training?.recording}/>
        {waiting ? <Intervention key={waiting.id} current={waiting} refresh={refresh} disabled={disabled}/> :
          <Composer draft={draft} setDraft={setDraft} send={sendDraft} busy={sending} error={sendError} model={status?.taskModel || config?.llm?.model} disabled={disabled}/>}
      </>}
    </main>
    {view && <Inspector view={view} close={() => setView(null)} status={status} config={config} refresh={loadConfig}
      events={events} visionSeq={visionSeq} training={training} setShare={setShare} openPack={() => setPack(true)}/>}
    <SettingsModal open={settings} onClose={() => setSettings(false)} onSaved={loadConfig}/>
    {share && <ShareModal mode={share} onClose={() => setShare(null)} onChanged={loadTraining}/>}
    {pack && <PackDevModal onClose={() => setPack(false)} onChanged={() => {}}/>}
  </div>
}

createRoot(document.getElementById('root')).render(<App/>)
