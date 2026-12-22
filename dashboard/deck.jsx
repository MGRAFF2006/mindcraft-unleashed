import React, { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { Activity as Pulse, FileClock, Map, MessageCircle, Target, PanelLeft, PanelRight, Pause, Play, Settings, SlidersHorizontal, Square, UserRound, X } from 'lucide-react'
import { request, usePoll, useStream } from './api.js'
import { Activity, Intervention } from './Activity.jsx'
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

function Progress({ status, goal }) {
  const title = goal?.description || status.goal
  const milestones = goal?.subGoals || []
  const objective = status.objective || milestones.find(step => step.status === 'ACTIVE')?.description
  const completed = milestones.filter(step => step.status === 'COMPLETED').length
  if (!title && !objective) return null
  return <section className="progress column" aria-label="Current work">
    <div><Target size={16}/><strong title={title || objective}>{title || objective}</strong>
      {milestones.length > 0 && <span>{completed} / {milestones.length} done</span>}
    </div>
    {title && objective && title !== objective && <p title={objective}><b>Now</b> {objective}</p>}
    {goal?.lastProgress && <p title={goal.lastProgress}><b>Latest</b> {goal.lastProgress}</p>}
  </section>
}

function App() {
  const compact = useCompact()
  const [nav, setNav] = useState(!compact)
  const [view, setView] = useState(compact ? null : 'Player')
  const [diagnostics, setDiagnostics] = useState(false)
  const [loadedBuild, setLoadedBuild] = useState(null)
  const [settings, setSettings] = useState(false)
  const [share, setShare] = useState(null)
  const [pack, setPack] = useState(false)
  const [detail, setDetail] = useState(false)
  const [error, setError] = useState('')
  const [pending, setPending] = useState(false)
  const [stopping, setStopping] = useState(false)
  const [goals, refreshGoals, goalError] = usePoll('goals')
  const [status, refresh, statusError] = usePoll('status')
  const [config, loadConfig] = usePoll('config', 30000)
  const [training, loadTraining] = usePoll('training', 30000)
  const { events, online, historyError, visionSeq } = useStream(refresh)
  const scope = status?.connected ? status.operatorScope : null
  const plans = usePlans(status?.name, scope)
  const goal = goals?.find(g => g.status === 'ACTIVE')
  const player = status?.name || 'the player'
  const disabled = !status?.connected || !!statusError || !online
  const pause = status?.paused
  const waiting = status?.intervention
  const closeNav = () => { if (compact) setNav(false) }
  const main = () => { plans.select(null); setDiagnostics(false); closeNav() }
  const unavailable = disabled || !plans.ready ? 'Wait for the player to connect before running a goal.' :
    waiting ? 'Review the pending action first.' : status.brain_enabled === false ? 'Enable the coordinator to run a goal.' : ''
  const inspect = name => { setView(view === name ? null : name); closeNav() }
  useEffect(() => {
    setNav(!compact)
    setView(compact ? null : 'Player')
  }, [compact])
  useEffect(() => {
    // Restore only navigation after a build update. Conversation drafts stay in their world store.
    const saved = history.state?.deckUpdate
    if (!saved) return
    history.replaceState({ ...history.state, deckUpdate: null }, '')
    setView(saved.view)
    setDiagnostics(saved.diagnostics)
  }, [])
  useEffect(() => {
    if (!status?.commit || disabled) return
    if (!loadedBuild) {
      setLoadedBuild(status.commit)
      return
    }
    if (loadedBuild === status.commit || pending || stopping || waiting || plans.pending || plans.temporary) return
    // A review, settings dialog or intervention can contain unsaved edits.
    if (document.querySelector('dialog[open],.modal-back')) return
    history.replaceState({ ...history.state, deckUpdate: { view, diagnostics } }, '')
    location.reload()
  }, [status, disabled, loadedBuild, pending, stopping, waiting, plans.pending, plans.temporary, view, diagnostics])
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
      if (path === 'stop') refreshGoals()
    } catch (e) { setError(e.message) }
    finally { markBusy(false) }
  }

  async function runGoal(message, review) {
    if (unavailable) throw new Error(unavailable)
    const result = await request('operator', { message }, undefined, { 'X-Operator-Scope': scope })
    if (result.status !== 'accepted') throw new Error('Check the current goal before trying again.')
    refresh()
    refreshGoals()
    if (!plans.accepted(message, review)) {
      setError('Goal accepted. Another tab edited this conversation, so the new goal is only shown in player status.')
    }
    main()
  }

  const intervention = waiting && <Intervention key={waiting.id} current={waiting} refresh={refresh} disabled={disabled}/>
  return <div className="deck">
    {compact && (nav || view) && <button className="shade" aria-label="Dismiss panel" onClick={() => { setNav(false); setView(null) }}/>}
    {nav && <nav aria-label="Navigation">
      <div className="nav-head"><Brand/>{compact && <button onClick={closeNav} aria-label="Close navigation"><X size={17}/></button>}</div>
      <button className="nav-row" aria-current={!plans.archived && !diagnostics ? 'page' : undefined} onClick={main}>
        <MessageCircle size={16}/>Conversation{waiting && <span className="notice" aria-hidden="true"/>}
      </button>
      {[[UserRound,'Player'], [Map,'World']].map(([Icon,name]) =>
        <button className="nav-row" key={name} aria-pressed={view === name} onClick={() => inspect(name)}><Icon size={16}/>{name}</button>)}
      <PlansNav plans={plans} onSelect={() => { setDiagnostics(false); closeNav() }}/>
      <div className="tools">
        <button className="nav-row" aria-current={diagnostics ? 'page' : undefined}
          onClick={() => { main(); setDiagnostics(true) }}><Pulse size={16}/>Activity</button>
        {[[SlidersHorizontal,'Behavior'], [FileClock,'Session']].map(([Icon,name]) =>
          <button className="nav-row" key={name} aria-pressed={view === name} onClick={() => inspect(name)}><Icon size={16}/>{name}</button>)}
        <button className="nav-row" onClick={() => { closeNav(); setSettings(true) }}><Settings size={16}/>Settings</button>
        {loadedBuild && <div className="build" title={loadedBuild}>Build {loadedBuild.slice(0, 7)}</div>}
      </div>
    </nav>}
    <main>
      <header>
        <button className="icon" aria-label="Toggle navigation" title="Toggle navigation" onClick={() => setNav(!nav)}><PanelLeft size={17}/></button>
        <h1>{plans.archived?.title || (diagnostics ? 'Activity' : 'Conversation')}</h1>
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
      {(error || statusError || (online && status && !status.connected)) &&
        <div className="banner" role="alert">{error || statusError || 'Player is out of world.'}</div>}
      {diagnostics ? <>
        {historyError && <div className="banner" role="alert">Activity history unavailable</div>}
        <div className="feed-head column">
          <strong>Tools and events</strong>
          <button aria-pressed={detail} onClick={() => setDetail(!detail)}>{detail ? 'Hide details' : 'Show details'}</button>
        </div>
        <Activity events={events} player={player} busy={status?.is_processing && !waiting && !disabled} detailed={detail} recording={training?.recording}/>
        {intervention}
      </> : <>
        {!plans.archived && status?.connected && <Progress status={status} goal={goal}/>}
        <PlanView key={JSON.stringify([status?.name, scope, plans.archived?.id])} plans={plans} onRun={runGoal}
          unavailable={unavailable} currentGoal={goal?.description || status?.goal} intervention={intervention}/>
      </>}
    </main>
    {view && <Inspector view={view} close={() => setView(null)} status={status} config={config} refresh={loadConfig}
      goals={goals} goalError={goalError} disabled={disabled} events={events} visionSeq={visionSeq} training={training} setShare={setShare} openPack={() => setPack(true)}/>}
    <SettingsModal open={settings} onClose={() => setSettings(false)} onSaved={loadConfig}/>
    {share && <ShareModal mode={share} onClose={() => setShare(null)} onChanged={loadTraining}/>}
    {pack && <PackDevModal onClose={() => setPack(false)} onChanged={() => {}}/>}
  </div>
}

createRoot(document.getElementById('root')).render(<App/>)
