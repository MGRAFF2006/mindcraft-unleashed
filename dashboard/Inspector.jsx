import React, { useEffect, useState } from 'react'
import { Backpack, Check, ChevronDown, Circle, Crosshair, Drumstick, Heart, ListChecks, MapPin, Moon, Sun, X } from 'lucide-react'
import { usePoll, request, AUTH_TOKEN } from './api.js'
import { ItemIcon, BEHAVIOR_GROUPS, BEHAVIOR_LABELS, BEHAVIOR_DESCS, PROACTIVENESS_LEVELS,
  PLAYSTYLE_PREFS, TrainingPanel, PackDevPanel } from './Panels.jsx'
import { WorldPanel, PovPanel } from './World.jsx'

function World({ status, visionSeq }) {
  const [mode, setMode] = useState('far')
  const [orbit, setOrbit] = useState(true)
  const [mapRange, setMapRange] = useState(24)
  const [map] = usePoll(mode === 'close' ? 'world/volume?r=8' : 'world/surface?r=' + mapRange)
  const [trail, setTrail] = useState([])
  const pos = Object.values(status.position || {}).map(Math.round)
  useEffect(() => {
    if (pos.length) setTrail(t => [...t.slice(-99), pos])
  }, [status.position])
  return <>
    <WorldPanel status={{ ...status, pos }} trail={trail} surfaceData={map?.surface ? map : null}
      volumeData={map?.blocks ? map : null} entities={map?.entities || []} mode={mode} setMode={setMode}
      orbit={orbit} setOrbit={setOrbit} mapRange={mapRange} setMapRange={setMapRange}/>
    <PovPanel visionSeq={visionSeq}/>
  </>
}

function Behavior({ config, refresh }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const modes = config?.behavior || {}
  async function set(key, value) {
    setBusy(true)
    try {
      await request('modes', { [key]:value })
      await refresh()
      setError('')
    } catch (e) { setError(e.message) }
    finally { setBusy(false) }
  }
  return <fieldset disabled={busy || !config} className="behavior">
    {error && <p role="alert">{error}</p>}
    {[['proactiveness', PROACTIVENESS_LEVELS], ['playstyle', PLAYSTYLE_PREFS]].map(([key, choices]) =>
      <label key={key}>{key}
        <select value={modes[key]} onChange={event => set(key, event.target.value)}>
          {choices.map(choice => <option key={choice}>{choice}</option>)}
        </select>
      </label>)}
    {BEHAVIOR_GROUPS.map(group => <section key={group.label}>
      <h3>{group.label}</h3>
      {group.keys.map(key => <label key={key} title={BEHAVIOR_DESCS[key]}>
        {BEHAVIOR_LABELS[key]}
        <input type="checkbox" role="switch" checked={!!modes[key]} onChange={e => set(key, e.target.checked)}/>
      </label>)}
    </section>)}
  </fieldset>
}

const clean = value => String(value || '').replace(/^minecraft:/, '').replaceAll('_', ' ')

function Landscape({ night }) {
  return <svg className="scene" viewBox="0 0 128 40" shapeRendering="crispEdges" aria-hidden="true">
    <defs><linearGradient id="sky" x2="0" y2="1">
      <stop stopColor={night ? '#242641' : '#6aabbc'}/>
      <stop offset="1" stopColor={night ? '#815c85' : '#f7d8a1'}/>
    </linearGradient></defs>
    <rect width="128" height="40" fill="url(#sky)"/>
    <path d="M92 6h13v13H92z" fill="#ffefbd" opacity=".23"/>
    <path d="M95 9h7v7h-7z" fill="#fff6cd"/>
    <path d="M6 9h10V7h11v2h7v2H6zM56 13h8v-2h10v2h5v2H56zM106 4h15v2h-15z" fill="white" opacity=".48"/>
    <path fill={night ? '#47415e' : '#6b9187'} d="M0 13h13v3h8v3h6v4h11v3h17v-4h5v-4h8v3h6v3h9v3h18v-3h10v-4h9v-5h8v25H0z"/>
    <path fill={night ? '#31344a' : '#406f64'} d="M0 20h15v6h7v2h18v-3h12v3h6v3h26v-3h13v-3h12v-2h19v17H0z"/>
    <path fill={night ? '#6d6796' : '#76b4bb'} d="M49 32h50v2H89v2H77v4H40z"/>
    <path fill="#fff4cc" opacity=".55" d="M81 33h12v1H81zM61 36h10v1H61z"/>
    <g fill="#203f39">
      <path d="M0 26h15v3h16v3h12v2h7v3h10v3H0zM128 25h-12v3h-11v3h-8v4h-9v3h-9v2h49z"/>
      {[[6,24],[14,15],[24,12],[32,20],[39,12],[110,18],[118,24],[125,12]].map(([x,h]) =>
        <path key={x} transform={'translate(' + x + ' 33) scale(' + h/20 + ')'} d="M-1 0v-5h-5v-3h2v-3h-1v-2h2v-3h2v-4h2v4h2v3h2v2H4v3h2v3H1v5z"/>)}
    </g>
  </svg>
}

function Player({ status }) {
  const night = /night|dusk/i.test(status.time)
  const Light = night ? Moon : Sun
  return <section className="player">
    <Landscape night={night}/>
    <div className="player-name"><strong>{status.name}</strong><span>{status.connected ? clean(status.action) : 'Out of world'}</span></div>
    {status.connected && <>
      <div className="vitals">
        <Heart size={15} fill="currentColor"/>{Math.round(status.health)} / {status.max_health}
        <Drumstick size={15}/>{status.food} / 20
      </div>
      <div className="place"><MapPin size={15}/>{clean(status.biome)} · {clean(status.dimension)}</div>
      <div className="place"><Light size={15}/>{status.time} · {status.weather}</div>
      {status.position && <div className="place"><Crosshair size={15}/>{['x','y','z'].map(axis =>
        <span key={axis}>{axis.toUpperCase()} {Math.floor(status.position[axis])}</span>)}</div>}
    </>}
  </section>
}

function Inventory() {
  const [items,, error] = usePoll('inventory.json', 4000)
  return <details open className="section">
    <summary role="button" aria-label="Inventory"><Backpack size={16}/>Inventory <small>{items?.length}</small><ChevronDown size={15}/></summary>
    {error ? <p>Inventory unavailable</p> : items?.length === 0 ? <p>Empty inventory</p> :
      items?.map(item => <div className="item" key={item.slot} title={'Slot ' + item.slot}>
        <ItemIcon id={item.id} size={22}/>
        <span>{item.name || clean(item.id)}</span>
        {item.maxDurability && <small>{item.durability}/{item.maxDurability}</small>}
        <b>×{item.count}</b>
      </div>)}
  </details>
}

function Tasks({ status }) {
  const [goals,,error] = usePoll('goals')
  const tasks = [status.objective, status.goal].filter(Boolean)
  const active = (goals || []).filter(goal => ['ACTIVE','PAUSED'].includes(goal.status))
  return <details className="section" open>
    <summary><ListChecks size={17}/>Tasks<ChevronDown size={15}/></summary>
    {[...new Set(tasks)].map(task => <div className="task" key={task}><Circle size={12}/>{task}</div>)}
    {active.map(goal => <div key={goal.id}>
      <div className="task">{goal.status === 'PAUSED' && 'Paused · '}{goal.description}</div>
      {goal.subGoals?.map(sub => <div key={sub.id} className="task sub">
        {sub.status === 'COMPLETED' ? <Check size={14}/> : <Circle size={12}/>}{sub.description}
      </div>)}
    </div>)}
    {error ? <p>Goals unavailable</p> : !tasks.length && !active.length && <p>No active tasks</p>}
  </details>
}

export function Inspector({ view, close, status, config, refresh, events, training, setShare, openPack }) {
  const [pack] = usePoll(view === 'Session' ? 'packdev' : null, 30000)
  const calls = events.filter(e => e.type === 'llm_response')
  const tokens = calls.reduce((sum,e) => sum + Number(e.data.prompt_tokens || 0) + Number(e.data.completion_tokens || 0), 0)
  return <aside className="inspector" aria-label={view}>
    <div className="inspector-head"><strong>{view}</strong><button aria-label="Close panel" onClick={close}><X size={16}/></button></div>
    <div className="inspect-body">
      {view === 'Player' && <>
        {status && <Player status={status}/>}
        <Tasks status={status || {}}/>
        <Inventory/>
      </>}
      {view === 'World' && <World status={status || {}} visionSeq={events.findLast(e => e.type === 'vision_frame')?.id}/>}
      {view === 'Behavior' && <Behavior config={config} refresh={refresh}/>}
      {view === 'Session' && <>
        <strong>Recent model usage</strong>
        <p>{calls.length} requests · {tokens.toLocaleString()} tokens</p>
        <a href={'/api/session' + (AUTH_TOKEN ? '?token=' + encodeURIComponent(AUTH_TOKEN) : '')} target="_blank" rel="noreferrer">Open session log</a>
        <TrainingPanel training={training} onOpen={setShare}/>
        <PackDevPanel packDev={pack} onOpen={openPack}/>
      </>}
    </div>
  </aside>
}
