import { serverViewer } from './serverViewer.js'
import React, { useEffect, useRef, useState } from 'react'
import { ArrowUp, ExternalLink, LocateFixed, Minus, Moon, Plus, SlidersHorizontal, Sun } from 'lucide-react'

const origin = 'http://127.0.0.1:8100'

export function localMap(status) {
  if (status.multiplayer || !['localhost', '127.0.0.1'].includes(location.hostname) ||
      location.protocol !== 'http:' || location.origin === origin) return null
  return /^[\w.-]+$/.test(status.blueMap?.id || '') && status.blueMap.player ? status.blueMap : null
}

function camera(id, { x, y, z }) {
  return origin + '/#' + [id, Math.floor(x), Math.floor(y), Math.floor(z), 78, 0.45, 0.65, 0, 0, 'perspective'].join(':')
}

function CameraTools({ camera, adjust }) {
  const flat = camera.mode === 'flat'
  const view = flat ? 'Perspective view' : 'Top-down view'
  const lighting = camera.day ? 'Night lighting' : 'Day lighting'
  return <>
    <div className="map-tools" role="group" aria-label="Map controls">
      {camera.flat && camera.perspective &&
        <button aria-label={view} title={view} onClick={() => adjust(flat ? 'perspective' : 'flat')}>{flat ? '3D' : '2D'}</button>}
      <button aria-label={lighting} title={lighting} onClick={() => adjust('light')}>
        {camera.day ? <Moon size={16}/> : <Sun size={16}/>}
      </button>
      <button aria-label="BlueMap menu" title="BlueMap menu" onClick={() => adjust('menu')}><SlidersHorizontal size={16}/></button>
    </div>
    {camera.mode !== 'free' && <div className="journey-zoom">
      <button aria-label="Face north" title="Face north" onClick={() => adjust('north')}>
        <ArrowUp className="map-compass" size={18} style={{ transform: 'rotate(' + -camera.rotation + 'rad)' }}/>
      </button>
      <button aria-label="Zoom in" onClick={() => adjust('in')}><Plus size={18}/></button>
      <button aria-label="Zoom out" onClick={() => adjust('out')}><Minus size={18}/></button>
    </div>}
  </>
}

export function BlueMap({ status, local, url, onUnavailable, onPending, hidden }) {
  const { position, name, dimension } = status
  const frame = useRef(null)
  // Rewriting the hash on every poll would snap the camera back during a pan.
  const [src] = useState(() => local ? camera(local.id, position) : url)
  const [ready, setReady] = useState(false)
  const [cameraState, setCameraState] = useState(null)
  const [following, setFollowing] = useState(false)
  const [pending, setPending] = useState(false)
  // Ignore normal tile loads on the move and brief gaps between render batches.
  useEffect(() => {
    if (!pending) {
      onPending(false)
      return
    }
    const timer = setTimeout(() => onPending(true), 2200)
    return () => clearTimeout(timer)
  }, [pending, onPending])
  useEffect(() => () => onPending(false), [onPending])
  const { id, player } = local || {}
  // undefined while checking the published site, null for a native iframe.
  const [viewer, setViewer] = useState(undefined)
  useEffect(() => {
    if (local) return
    const controller = new AbortController()
    serverViewer(url, AbortSignal.any([controller.signal, AbortSignal.timeout(4000)]))
      .catch(() => null)
      .then(result => { if (!controller.signal.aborted) setViewer(result) })
    return () => controller.abort()
  }, [url, id])

  function send(type, action) {
    // The sandbox has an opaque origin. Only send camera actions there.
    if (local) frame.current?.contentWindow?.postMessage({ type, id, player, toolbar:true, action }, origin)
    else if (viewer) frame.current?.contentWindow?.postMessage({ type:'mindcraft:camera', toolbar:true, action }, '*')
  }

  useEffect(() => {
    if (!local && !viewer) return
    function receive(event) {
      if (event.source !== frame.current?.contentWindow) return
      if (local) {
        if (event.origin !== origin || event.data?.type !== 'mindcraft:ready' || event.data.id !== id) return
        setFollowing(event.data.following === true)
        setPending(event.data.pending === true)
      } else {
        if (event.origin !== 'null' || event.data?.type !== 'mindcraft:camera' ||
            !Number.isFinite(event.data.camera?.rotation)) return
      }
      setReady(true)
      setCameraState(event.data.camera)
    }
    window.addEventListener('message', receive)
    const timer = setInterval(() => send('mindcraft:status'), 750)
    return () => { clearInterval(timer); window.removeEventListener('message', receive) }
  }, [id, player, viewer])

  useEffect(() => {
    if (ready || (!local && !viewer)) return
    const timeout = setTimeout(local ? onUnavailable : () => setViewer(null), 15000)
    return () => clearTimeout(timeout)
  }, [id, viewer, ready, onUnavailable])

  const follow = <button className={cameraState ? 'journey-follow' : 'bluemap-follow'} aria-pressed={following} disabled={!ready}
    onClick={() => send(following ? 'mindcraft:stop' : 'mindcraft:follow')}>
    <LocateFixed size={16}/>{following ? 'Following' : 'Follow player'}
  </button>

  return <section className="journey" aria-label="BlueMap" aria-hidden={hidden}>
    <div className="journey-frame">
      {(local || viewer !== undefined) && <iframe key={viewer || src} ref={frame} className="bluemap-frame" title="BlueMap 3D"
        src={viewer || src} referrerPolicy="no-referrer"
        sandbox={viewer ? 'allow-scripts' : 'allow-scripts allow-same-origin'}/>}
      {cameraState && !cameraState.menu && <>
        {local && follow}
        <CameraTools camera={cameraState} adjust={action => send('mindcraft:status', action)}/>
      </>}
      {viewer !== null && !ready && <span className="journey-message" role="status">Loading 3D terrain…</span>}
    </div>
    <div className="journey-location">
      {local ? !cameraState && follow : <a className="bluemap-link" href={url} target="_blank" rel="noopener noreferrer">
        Open server map <ExternalLink size={14}/>
      </a>}
      <strong>{name}</strong>
      <span>X {Math.floor(position.x)}</span>
      <span>Y {Math.floor(position.y)}</span>
      <span>Z {Math.floor(position.z)}</span>
      <span>{dimension.replace(/^minecraft:/, '').replaceAll('_', ' ')}</span>
    </div>
  </section>
}
