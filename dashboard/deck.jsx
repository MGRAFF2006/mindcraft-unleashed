import React, { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { Activity as Pulse, FileClock, Map, ArrowLeft, ChevronDown, Menu, Pause, Play, Settings, SlidersHorizontal, Square, UserRound, X } from 'lucide-react'
import { request, usePoll, useStream } from './api.js'
import { Activity, Intervention } from './Activity.jsx'
import { Inspector } from './Inspector.jsx'
import { SettingsModal, ShareModal, PackDevModal } from './Panels.jsx'
import { usePlans, PlansNav, PlanView } from './Planning.jsx'
import './deck.css'

function Brand() {
  return <div className="brand">
    <svg width="23" height="25" viewBox="0 0 26 28" aria-hidden="true">
      <path fill="#bce6ad" d="M1 7 13 1 25 7 13 13Z"/>
      <path fill="#82b594" d="M1 9 13 15V27L1 21Z"/>
      <path fill="#548773" d="M15 15 25 10V21L15 26Z"/>
      <path fill="#46665a" d="M4 13 8 15V19L4 17ZM9 20 12 21.5V25L9 23.5Z"/>
    </svg>
    <span>Mindcraft</span>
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

// Keep free-form notes intact. Only shorten known task receipts.
function progressNote(entry) {
  const gains = entry.match(/^obtain: obtain [a-z0-9_]+ x[0-9]+: SUCCESS\. Inventory gains: (.+)$/)
  if (gains) return 'Obtained ' + gains[1].replaceAll('_', ' ')
  const mined = entry.match(/^mine: Mined from [a-z0-9_/]+: (.+)$/)
  if (mined) return 'Mined ' + mined[1].replaceAll('_', ' ')
  return entry.replace(/^goToYLevel: Reached /, 'Reached ')
}

function Progress({ status, goal, compact }) {
  const [expanded, setExpanded] = useState(false)
  const failed = !goal && !status.goal && !status.objective && status.failedDelivery
  const title = goal?.description || status.goal || failed
  const inventory = goal?.inventoryProgress
  const milestones = goal?.subGoals || []
  const objective = status.objective || milestones.find(step => step.status === 'ACTIVE')?.description
  const completed = milestones.filter(step => step.status === 'COMPLETED').length
  const progress = goal?.recentProgress || (goal?.lastProgress ? [goal.lastProgress] : [])
  if (!title && !objective) return null
  const open = !compact || expanded
  const heading = title || objective
  const split = heading.length > 100 ? heading.search(/(?<=[^0-9][.!?])\s|\n/) : -1
  return <section className={'progress column' + (compact ? ' condensed' : '')} aria-label="Current work">
    <div className="progress-heading">
      <span>{failed ? 'Goal failed · Items lost on death' : title ? 'Current goal' : 'Current task'}</span>
      {!inventory && milestones.length > 0 && <span>{completed} / {milestones.length} done</span>}
      {compact && <button aria-expanded={expanded} onClick={() => setExpanded(!expanded)}>
        {expanded ? 'Less' : 'Details'}<ChevronDown size={14}/>
      </button>}
    </div>
    <h1 className={open ? '' : 'truncate'}>{open && split > 0 ? heading.slice(0, split) : heading}</h1>
    {inventory && <p className="inventory-progress">{inventory}</p>}
    {!open && !inventory && progress.length > 0 && <p className="truncate">Last activity · {progressNote(progress.at(-1))}</p>}
    {open && <>
      {split > 0 && <p>{heading.slice(split).trim()}</p>}
      {title && objective && title !== objective && <p className="objective">{objective}</p>}
      {progress.length > 0 && <div className="journal">
        <h2>Activity history</h2>
        <ol>{progress.slice().reverse().map((entry, i) => <li key={i} title={entry}>{progressNote(entry)}</li>)}</ol>
      </div>}
    </>}
  </section>
}

function Navigation({ children, close }) {
  const dialog = useRef(null)
  useLayoutEffect(() => {
    const element = dialog.current
    element.showModal()
    return () => element.close()
  }, [])
  return <dialog className="navigation" ref={dialog} onCancel={close} aria-label="Navigation"
    onClick={e => { if (e.target === dialog.current) close() }}>
    <nav>
      <div className="nav-head">Menu<button onClick={close} aria-label="Close navigation"><X size={17}/></button></div>
      {children}
    </nav>
  </dialog>
}

function App() {
  const compact = useCompact()
  const [nav, setNav] = useState(false)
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
  const [status, refresh, statusError] = usePoll('status')
  const [config, loadConfig] = usePoll('config', 30000)
  const [training, loadTraining] = usePoll('training', 30000)
  const { events, online, historyError } = useStream(refresh)
  const scope = status?.connected ? status.operatorScope : null
  const plans = usePlans(status?.name, scope)
  const goal = status?.openGoals?.find(g => g.status === 'ACTIVE')
  const player = status?.name || 'the player'
  const disabled = !status?.connected || !!statusError || !online
  const pause = status?.paused
  const waiting = status?.intervention
  const covered = compact && !!view
  const closeNav = () => setNav(false)
  const showPage = activity => {
    setDiagnostics(activity)
    if (compact) setView(null)
    closeNav()
  }
  const main = () => { plans.select(null); showPage(false) }
  const unavailable = disabled || !plans.ready ? 'Wait for the player to connect before running a goal.' :
    waiting ? 'Review the pending action first.' : status.brain_enabled === false ? 'Enable the coordinator to run a goal.' : ''
  const inspect = name => { setView(view === name ? null : name); closeNav() }
  useEffect(() => {
    setNav(false)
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
      setView(null)
    }
    window.addEventListener('keydown', key)
    return () => window.removeEventListener('keydown', key)
  }, [])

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

  async function runGoal(message, review) {
    if (unavailable) throw new Error(unavailable)
    const result = await request('operator', { message }, undefined, { 'X-Operator-Scope': scope })
    if (result.status !== 'accepted') throw new Error('Check the current goal before trying again.')
    refresh()
    if (!plans.accepted(message, review)) {
      setError('Goal accepted. Another tab edited this conversation, so the new goal is only shown in player status.')
    }
    main()
  }

  const intervention = waiting && <Intervention key={waiting.id} current={waiting} refresh={refresh} disabled={disabled}/>
  const back = diagnostics || plans.archived
  const shortcuts = <>
    {[[UserRound,'Player'], [Map,'World']].map(([Icon,name]) =>
      <button className="nav-row" key={name} aria-pressed={view === name} onClick={() => inspect(name)}><Icon size={16}/>{name}</button>)}
    <button className="nav-row" aria-current={diagnostics ? 'page' : undefined}
      onClick={() => { plans.select(null); showPage(true) }}><Pulse size={16}/>Activity</button>
  </>
  return <div className="deck">
    <header>
      <Brand/>
      <span className={'state ' + (!disabled && !pause ? 'live' : '')}>
        {!online || statusError ? 'Reconnecting' : !status?.connected ? 'Out of world' : pause ? (status.action && status.action !== 'idle' ? 'Pausing' : 'Paused') : 'Live'}
      </span>
      <div className="controls">
        {waiting ? <button disabled={!covered} onClick={() => setView(null)}>Review</button> :
          <button disabled={pending || disabled} onClick={() => control(pause ? 'brain/unpause?id=' : 'brain/pause')}
            title={pause ? 'Continue actions' : 'Pause before the next tool call'}>
            {pause ? <Play size={14}/> : <Pause size={14}/>}{pause ? 'Resume' : 'Pause'}
          </button>}
        <button className="stop" disabled={stopping} onClick={() => control('stop')}><Square size={13}/>Stop</button>
      </div>
      {!compact && shortcuts}
      <button className="icon" aria-label="Toggle navigation" title="Menu" aria-haspopup="dialog" onClick={() => setNav(true)}><Menu size={18}/></button>
    </header>
    {nav && <Navigation close={closeNav}>
      {compact && shortcuts}
      <PlansNav plans={plans} onSelect={() => showPage(false)}/>
      {[[SlidersHorizontal,'Behavior'], [FileClock,'Session']].map(([Icon,name]) =>
        <button className="nav-row" key={name} aria-pressed={view === name} onClick={() => inspect(name)}><Icon size={16}/>{name}</button>)}
      <button className="nav-row" onClick={() => { closeNav(); setSettings(true) }}><Settings size={16}/>Settings</button>
      {loadedBuild && <div className="build" title={loadedBuild}>Build {loadedBuild.slice(0, 7)}</div>}
    </Navigation>}
    {(error || statusError || (online && status && !status.connected)) &&
      <div className="banner" role="alert">{error || statusError || 'Player is out of world.'}</div>}
    <div className="workspace">
      {covered && <button className="shade" aria-label="Dismiss panel" onClick={() => setView(null)}/>}
      <main aria-hidden={covered} inert={covered ? '' : undefined}>
        {back && <div className="back column">
          <button onClick={main}><ArrowLeft size={15}/> Conversation</button>
          <h1>{plans.archived?.title || 'Activity'}</h1>
        </div>}
        {diagnostics ? <>
          {historyError && <div className="banner" role="alert">Activity history unavailable</div>}
          <div className="feed-head column">
            <strong>Tools and events</strong>
            <button aria-pressed={detail} onClick={() => setDetail(!detail)}>{detail ? 'Hide details' : 'Show details'}</button>
          </div>
          <Activity events={events} player={player} busy={status?.is_processing && !waiting && !disabled} detailed={detail} recording={training?.recording}/>
          {intervention}
        </> : <>
          <PlanView key={JSON.stringify([status?.name, scope, plans.archived?.id])} plans={plans} onRun={runGoal}
            progress={status?.connected && (goal || status.goal || status.objective || status.failedDelivery) &&
              <Progress key={goal?.id || status.goal} status={status} goal={goal}
                compact={!!plans.conversation.messages.length || !!plans.pending || !!waiting}/>}
            unavailable={unavailable} currentGoal={goal?.description || status?.goal} intervention={intervention}/>
        </>}
      </main>
      {view && <Inspector view={view} close={() => setView(null)} status={status} config={config} refresh={loadConfig}
        goalError={statusError} disabled={disabled} events={events} training={training} setShare={setShare} openPack={() => setPack(true)}/>}
    </div>
    <SettingsModal open={settings} onClose={() => setSettings(false)} onSaved={loadConfig}/>
    {share && <ShareModal mode={share} onClose={() => setShare(null)} onChanged={loadTraining}/>}
    {pack && <PackDevModal onClose={() => setPack(false)} onChanged={() => {}}/>}
  </div>
}

createRoot(document.getElementById('root')).render(<App/>)
