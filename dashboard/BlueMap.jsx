import React, { useEffect, useRef, useState } from 'react'
import { ExternalLink, LocateFixed } from 'lucide-react'

const origin = 'http://127.0.0.1:8100'

export function localMap(status) {
  if (status.multiplayer || !['localhost', '127.0.0.1'].includes(location.hostname) ||
      location.protocol !== 'http:' || location.origin === origin) return null
  return /^[\w.-]+$/.test(status.blueMap?.id || '') && status.blueMap.player ? status.blueMap : null
}

function camera(id, { x, y, z }) {
  return origin + '/#' + [id, Math.floor(x), Math.floor(y), Math.floor(z), 78, 0.45, 0.65, 0, 0, 'perspective'].join(':')
}

export function BlueMap({ status, local, url, onUnavailable }) {
  const { position, name, dimension } = status
  const frame = useRef(null)
  // Rewriting the hash on every poll would snap the camera back during a pan.
  const [src] = useState(() => local ? camera(local.id, position) : url)
  const [ready, setReady] = useState(false)
  const [following, setFollowing] = useState(false)
  const { id, player } = local || {}

  function send(type) {
    frame.current?.contentWindow?.postMessage({ type, id, player }, origin)
  }

  useEffect(() => {
    if (!local) return
    function receive(event) {
      if (event.origin !== origin || event.source !== frame.current?.contentWindow ||
          event.data?.type !== 'mindcraft:ready' || event.data.id !== id) return
      setReady(true)
      setFollowing(event.data.following === true)
    }
    window.addEventListener('message', receive)
    const timer = setInterval(() => send('mindcraft:status'), 750)
    return () => { clearInterval(timer); window.removeEventListener('message', receive) }
  }, [id, player])

  useEffect(() => {
    if (!local || ready) return
    const timeout = setTimeout(onUnavailable, 15000)
    return () => clearTimeout(timeout)
  }, [id, ready, onUnavailable])

  return <section className="journey" aria-label="BlueMap">
    <div className="journey-frame">
      <iframe ref={frame} className="bluemap-frame" title="BlueMap 3D" src={src}
        sandbox="allow-scripts allow-same-origin" referrerPolicy="no-referrer"/>
      {local && !ready && <span className="journey-message" role="status">Loading 3D terrain…</span>}
    </div>
    <div className="journey-location">
      {local ? <button className="bluemap-follow" aria-pressed={following} disabled={!ready}
        onClick={() => send(following ? 'mindcraft:stop' : 'mindcraft:follow')}>
        <LocateFixed size={16}/>{following ? 'Following' : 'Follow player'}
      </button> : <a className="bluemap-link" href={url} target="_blank" rel="noopener noreferrer">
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
