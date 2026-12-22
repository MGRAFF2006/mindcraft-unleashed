import React, { useRef, useState } from 'react'
import { Settings } from 'lucide-react'
import './servermap.css'

export function serverMapKey({ operatorScope, dimension }) {
  return 'mindcraft.bluemap.v1:' + JSON.stringify([operatorScope, dimension])
}

function normalizeMap(value) {
  if (!value || !/^https:\/\//i.test(value) || /[?\\\s]/.test(value)) return null
  let url
  try { url = new URL(value) } catch { return null }
  if (url.origin === location.origin || url.username || url.password) return null

  // Exclude IP literals and common local names without probing the host.
  const host = url.hostname
  if (!/^(?:[a-z0-9-]+\.)+[a-z][a-z0-9-]+$/.test(host) ||
      /\.(localhost|local|lan|internal|home\.arpa)$/.test(host)) return null

  // BlueMap appends the camera position and orientation after the map ID.
  const id = url.hash.slice(1).split(':', 1)[0]
  if (!/^[\w-][\w.-]*$/.test(id) || id.includes('..')) return null
  url.hash = id
  return url.href
}

export function readServerMap(key) {
  try { return normalizeMap(localStorage.getItem(key)) } catch { return null }
}

export function ServerMap({ storageKey, url, onChange }) {
  const dialog = useRef(null)
  const input = useRef(null)
  const [error, setError] = useState('')
  const title = url ? 'Edit BlueMap link' : 'Link BlueMap'

  function open() {
    setError('')
    input.current.value = url || ''
    dialog.current.showModal()
    input.current.select()
  }

  function save(next) {
    try {
      if (next) localStorage.setItem(storageKey, next)
      else localStorage.removeItem(storageKey)
    } catch {
      setError('Allow browser storage to change this link.')
      return
    }
    dialog.current.close()
    onChange(next)
  }

  function submit(event) {
    event.preventDefault()
    const next = normalizeMap(input.current.value)
    if (!next) {
      setError('Use a public HTTPS domain with a #map-id and no credentials or query parameters.')
      input.current.focus()
      return
    }
    save(next)
  }

  return <>
    <button type="button" className="server-map-trigger" title={title} aria-label={title} aria-haspopup="dialog"
      onClick={open}><Settings size={16}/></button>
    <dialog key={storageKey} ref={dialog} className="server-map-dialog" aria-labelledby="server-map-title">
      <form noValidate onSubmit={submit}>
        <h2 id="server-map-title">{title}</h2>
        <p>Paste a BlueMap link you trust. This browser saves it for this server and dimension, without coordinates.</p>
        <label>BlueMap URL
          <input ref={input} type="url" placeholder="https://map.example.org/#world" autoComplete="off"
            spellCheck={false} aria-invalid={!!error} aria-describedby={error ? 'server-map-error' : undefined}
            onInput={() => setError('')}/>
        </label>
        {error && <div id="server-map-error" role="alert">{error}</div>}
        <p>The deck embeds the site without sending your position. Some sites block embedding.</p>
        <div className="server-map-actions">
          {url && <button type="button" className="negative" onClick={() => save(null)}>Remove link</button>}
          <button type="button" onClick={() => dialog.current.close()}>Cancel</button>
          <button type="submit">Save link</button>
        </div>
      </form>
    </dialog>
  </>
}
