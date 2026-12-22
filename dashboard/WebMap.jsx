import React, { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { Box, ArrowUp, Crosshair, LocateFixed, Map, Minus, Plus, MapPinned } from 'lucide-react'
import { apiFetch } from './api.js'
import { BlueMap, localMap } from './BlueMap.jsx'
import { ServerMap, readServerMap, serverMapKey } from './ServerMap.jsx'
import './webmap.css'

const REGION = 512
const MIN_ZOOM = 0.5
const MAX_ZOOM = 16
const region = value => Math.floor(value / REGION)

// Only mounted, visible regions retain an image. Refresh in place so following a
// moving player never blanks the map between reads of the local JourneyMap cache.
function Tile({ tile, dimension, scope, refresh, report }) {
  const { x, z, id, left, top, size } = tile
  const [image, setImage] = useState(null)

  useEffect(() => {
    const controller = new AbortController()
    async function load() {
      let url
      try {
        const query = new URLSearchParams({ x, z, dimension })
        const response = await apiFetch('/api/world/tile?' + query, {
          headers: { 'X-Operator-Scope': scope },
          signal: AbortSignal.any([controller.signal, AbortSignal.timeout(6000)]),
          redirect: 'error',
        })
        if (!response.ok || response.headers.get('Content-Type')?.split(';')[0] !== 'image/png') {
          throw new Error('Region unavailable')
        }
        url = URL.createObjectURL(await response.blob())
        const decoded = new Image()
        decoded.src = url
        await decoded.decode()
        if (controller.signal.aborted) return
        if (decoded.width !== REGION || decoded.height !== REGION) throw new Error('Invalid map tile')
        setImage(url)
        report(id, decoded)
        url = null
      } catch {
        if (!controller.signal.aborted) {
          setImage(null)
          report(id, false)
        }
      } finally {
        if (url) URL.revokeObjectURL(url)
      }
    }
    // Avoid starting requests for regions briefly crossed during a drag.
    const timer = setTimeout(load, 120)
    return () => { clearTimeout(timer); controller.abort() }
  }, [scope, dimension, x, z, id, refresh, report])

  useEffect(() => () => { if (image) URL.revokeObjectURL(image) }, [image])
  useEffect(() => () => report(id, null), [id, report])
  return image && <img src={image} alt="" draggable={false} style={{ left, top, width: size, height: size }}/>
}

function visibleRegions(center, zoom, width, height) {
  if (!width || !height) return []
  const size = REGION * zoom
  const left = Math.round(width / 2 - center.x * zoom)
  const top = Math.round(height / 2 - center.z * zoom)
  const visible = []
  for (let x = Math.floor(-left / size); x * size + left < width; x++) {
    for (let z = Math.floor(-top / size); z * size + top < height; z++) {
      visible.push({ x, z, id: x + ',' + z, left: left + x * size, top: top + z * size, size })
    }
  }
  return visible
}

// A JourneyMap region can be partially explored. Check the actual player
// pixel before covering the 3D view, even when the PNG loaded successfully.
function coversPlayer(image, x, z) {
  if (!image) return false
  const canvas = document.createElement('canvas')
  canvas.width = canvas.height = 1
  const context = canvas.getContext('2d')
  if (!context) return false
  context.drawImage(image, x - region(x) * REGION, z - region(z) * REGION, 1, 1, 0, 0, 1, 1)
  return context.getImageData(0, 0, 1, 1).data[3] > 0
}

function JourneyMap({ status, onUnavailable, preview, onCovered, onExplore, hidden }) {
  const { position, dimension, operatorScope } = status
  const [focus, setFocus] = useState(null)
  const [zoom, setZoom] = useState(4)
  const [size, setSize] = useState({})
  const [loaded, setLoaded] = useState({})
  const [refresh, setRefresh] = useState(0)
  const viewport = useRef(null)
  const drag = useRef(null)
  const center = focus || position
  const tiles = visibleRegions(center, zoom, size.width, size.height)
  const ready = tiles.some(tile => loaded[tile.id])
  const empty = tiles.length > 0 && tiles.every(tile => loaded[tile.id] === false)
  const x = Math.floor(position.x)
  const z = Math.floor(position.z)
  const image = loaded[region(x) + ',' + region(z)]
  const atPlayer = useMemo(() => preview && coversPlayer(image, x, z), [preview, image, x, z])
  useLayoutEffect(() => {
    if (preview) onCovered(atPlayer)
    return () => { if (preview) onCovered(false) }
  }, [preview, atPlayer, onCovered])

  const report = useCallback((id, success) => setLoaded(previous => {
    const next = { ...previous }
    if (success == null) delete next[id]
    else next[id] = success
    return next
  }), [])

  useEffect(() => {
    const observer = new ResizeObserver(([entry]) => setSize(entry.contentRect))
    observer.observe(viewport.current)
    const timer = setInterval(() => { if (!document.hidden) setRefresh(n => n + 1) }, 15000)
    return () => { observer.disconnect(); clearInterval(timer) }
  }, [])

  useEffect(() => {
    if (empty && !focus && !preview) onUnavailable()
  }, [empty, focus, preview, onUnavailable])

  function adjustZoom(factor) {
    if (preview) onExplore()
    setZoom(value => Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, value * factor)))
  }

  useEffect(() => {
    const el = viewport.current
    function wheel(event) {
      if (event.ctrlKey || !event.deltaY) return
      event.preventDefault()
      adjustZoom(event.deltaY < 0 ? 2 : 0.5)
    }
    el.addEventListener('wheel', wheel, { passive: false })
    return () => el.removeEventListener('wheel', wheel)
  }, [preview, onExplore])

  function pan(dx, dz) {
    if (preview) onExplore()
    setFocus({ x: center.x + dx / zoom, z: center.z + dz / zoom })
  }

  function keydown(event) {
    switch (event.key) {
      case 'ArrowLeft': pan(-80, 0); break
      case 'ArrowRight': pan(80, 0); break
      case 'ArrowUp': pan(0, -80); break
      case 'ArrowDown': pan(0, 80); break
      case '+': case '=': adjustZoom(2); break
      case '-': adjustZoom(0.5); break
      case 'Home': setFocus(null); break
      default: return
    }
    event.preventDefault()
  }

  const scale = 64 / zoom
  return <section className="journey" aria-label="JourneyMap" aria-hidden={hidden}>
    <div className="journey-frame">
      <div className="journey-viewport" ref={viewport} tabIndex={0} role="region"
        aria-label="World map. Drag or use arrow keys to pan, plus and minus to zoom, Home to follow."
        onKeyDown={keydown}
        onPointerDown={event => {
          if (event.button !== 0 || !event.isPrimary) return
          if (preview) onExplore()
          event.currentTarget.setPointerCapture(event.pointerId)
          drag.current = { id: event.pointerId, x: event.clientX, y: event.clientY, center }
        }}
        onLostPointerCapture={() => { drag.current = null }}
        onPointerMove={event => {
          const start = drag.current
          if (start?.id !== event.pointerId) return
          setFocus({ x: start.center.x + (start.x - event.clientX) / zoom,
            z: start.center.z + (start.y - event.clientY) / zoom })
        }}>
        {tiles.map(tile => <Tile key={tile.id} tile={tile} scope={operatorScope} dimension={dimension}
          refresh={tile.x === region(position.x) && tile.z === region(position.z) ? refresh : 0}
          report={report}/>)}
        {!ready && <span className="journey-message">{empty ? 'No explored tiles here' : 'Loading map…'}</span>}
        {focus && <Crosshair size={16} className="journey-center"/>}
        <div className="journey-player" role="img" aria-label={'Player ' + status.name}
          style={{ marginLeft: (position.x - center.x) * zoom, marginTop: (position.z - center.z) * zoom }}/>
      </div>
      <span className="journey-north"><ArrowUp size={15}/>N</span>
      <span className="journey-scale">{scale} blocks</span>
      <div className="journey-zoom">
        <button aria-label="Zoom in" disabled={zoom === MAX_ZOOM} onClick={() => adjustZoom(2)}><Plus size={18}/></button>
        <button aria-label="Zoom out" disabled={zoom === MIN_ZOOM} onClick={() => adjustZoom(0.5)}><Minus size={18}/></button>
      </div>
      <button className="journey-follow" aria-pressed={!focus} aria-label="Follow player"
        onClick={() => {
          if (preview) onExplore()
          setFocus(focus ? null : { x: position.x, z: position.z })
        }}>
        <LocateFixed size={16}/>{focus ? 'Follow player' : 'Following'}
      </button>
    </div>
    <div className="journey-location">
      <strong>{focus ? 'Map center' : status.name}</strong>
      <span>X {Math.floor(center.x)}</span>
      {!focus && <span>Y {Math.floor(position.y)}</span>}
      <span>Z {Math.floor(center.z)}</span>
      <span>{dimension.replace(/^minecraft:/, '').replaceAll('_', ' ')}</span>
    </div>
  </section>
}

function MapNotice({ title, children }) {
  return <div className="map-empty" role="status">
    <MapPinned size={26} strokeWidth={1.5}/>
    <strong>{title}</strong>
    <p>{children}</p>
  </div>
}

function WorldViews({ status }) {
  const key = serverMapKey(status)
  const local = localMap(status)
  const [url, setUrl] = useState(() => status.multiplayer ? readServerMap(key) : null)
  const [choice, setChoice] = useState(null)
  const [blueFailed, setBlueFailed] = useState(false)
  const [tilesFailed, setTilesFailed] = useState(false)
  const [pending, setPending] = useState(false)
  const [covered, setCovered] = useState(false)
  const explore = useCallback(() => setChoice('map'), [])
  const noBlue = useCallback(() => setBlueFailed(true), [])
  const noTiles = useCallback(() => setTilesFailed(true), [])
  const blue = local || url
  const journey = status.journeyMap
  const canBlue = blue && !blueFailed
  const canJourney = journey && !tilesFailed
  const showBlue = canBlue && (choice !== 'map' || !canJourney)
  const preview = !!(showBlue && local && pending && !choice && canJourney)
  const temporary = preview && covered
  const showJourney = canJourney && (!showBlue || temporary)

  function choose(view) {
    setChoice(view)
    setBlueFailed(false)
    setTilesFailed(false)
  }

  return <>
    <div className="world-tabs" role="group" aria-label="World view">
      <button disabled={!blue} aria-pressed={!!showBlue && !temporary} onClick={() => choose('blue')}><Box size={16}/>BlueMap</button>
      <button disabled={!journey} aria-pressed={!!showJourney} onClick={() => choose('map')}><Map size={16}/>JourneyMap</button>
      {status.multiplayer && <ServerMap storageKey={key} url={url} onChange={next => { setUrl(next); choose(null) }}/>}
    </div>
    {showJourney && blueFailed && <div role="status" className="journey-notice">BlueMap did not render terrain. Select BlueMap to retry.</div>}
    {showBlue && tilesFailed && choice === 'map' && <div role="status" className="journey-notice">No map tiles available here yet. Select JourneyMap to retry.</div>}
    {showBlue && pending && <div role="status" className="journey-notice">
      {temporary ? 'Showing JourneyMap while BlueMap renders this area.' : 'BlueMap is rendering terrain near the player.'}
    </div>}
    {showBlue && <BlueMap key={local?.id || url} status={status} local={local} url={url}
      onUnavailable={noBlue} onPending={setPending} hidden={temporary}/>}
    {(showJourney || preview) && <JourneyMap status={status} onUnavailable={noTiles}
      preview={preview} onCovered={setCovered} onExplore={explore} hidden={!showJourney}/>}
    {!showBlue && !showJourney && (blue || journey ? <MapNotice title="Waiting for terrain">
        {journey ? 'No map tiles available here yet.' : 'BlueMap did not render terrain.'} Select a map above to retry.
      </MapNotice> :
      <MapNotice title="No map available">
        {status.multiplayer ? 'Link a BlueMap site with the settings button above, or use JourneyMap where the server allows it.' :
          'Enable BlueMap or JourneyMap for this world to see the terrain.'}
      </MapNotice>)}
  </>
}

export function WebMap({ status }) {
  const { operatorScope, dimension, position, multiplayer } = status
  if (!operatorScope || !dimension || !position) {
    return <MapNotice title="Waiting for Minecraft">Join a world to see the map.</MapNotice>
  }
  return <WorldViews key={JSON.stringify([operatorScope, dimension, multiplayer])} status={status}/>
}
