import { useEffect, useRef, useState, useCallback } from 'react'

export const AUTH_TOKEN = new URLSearchParams(location.search).get('token') || ''

export function apiFetch(path, options = {}) {
  const headers = new Headers(options.headers)
  if (AUTH_TOKEN) headers.set('Authorization', 'Bearer ' + AUTH_TOKEN)
  return fetch(path, { ...options, headers, cache: 'no-store' })
}

export async function request(path, data, signal = AbortSignal.timeout(12000), headers = {}) {
  const options = data === undefined ? {} : {
    method: 'POST', headers: { ...headers, 'Content-Type': 'application/json' }, body: JSON.stringify(data)
  }
  const response = await apiFetch('/api/' + path, { ...options, signal })
  const json = await response.json().catch(() => null)
  if (!response.ok || json == null) {
    throw new Error(response.status === 401 ? 'Check the dashboard access token.' :
      json?.error || 'Request failed (' + response.status + ')')
  }
  return json
}

export function usePoll(path, interval = 3000) {
  const [data, setData] = useState(null)
  const [error, setError] = useState('')
  const version = useRef(0)
  const refresh = useCallback(async () => {
    if (!path) return
    const id = ++version.current
    try {
      const result = await request(path, undefined, AbortSignal.timeout(Math.min(interval, 10000)))
      if (id === version.current) {
        setData(result)
        setError('')
      }
    } catch (e) {
      if (id === version.current) setError(e.message)
    }
  }, [path, interval])
  useEffect(() => {
    if (!path) return
    refresh()
    const timer = setInterval(refresh, interval)
    return () => { version.current++; clearInterval(timer) }
  }, [path, interval, refresh])
  return [data, refresh, error]
}

// Connect before taking the snapshot. Live events received during the fetch
// overlap with history, so merge by server ID before rendering any tokens.
export function useStream(refreshStatus) {
  const [online, setOnline] = useState(false)
  const [events, setEvents] = useState([])
  const [visionSeq, setVisionSeq] = useState(0)
  const [historyError, setHistoryError] = useState(false)
  useEffect(() => {
    let source, retry, snapshot
    function connect() {
      const url = '/events' + (AUTH_TOKEN ? '?token=' + encodeURIComponent(AUTH_TOKEN) : '')
      const stream = new EventSource(url)
      source = stream
      let buffer = []
      const seen = new Set()
      function receive(batch, replace = false) {
        const fresh = []
        for (const event of batch) {
          if (seen.has(event.id)) continue
          seen.add(event.id)
          if (seen.size > 2000) seen.delete(seen.values().next().value)
          if (event.type === "vision_frame") setVisionSeq(event.id)
          if (["brain_token", "status_update", "vision_frame", "paused", "resumed"].includes(event.type)) continue
          fresh.push({ data: {}, ...event })
        }
        if (!replace && !fresh.length) return
        setEvents(old => {
          const next = replace ? [] : old.slice()
          for (const event of fresh) {
            if (event.type === 'llm_token') {
              const last = next.at(-1)
              if (last?.type === 'llm_token') {
                next[next.length - 1] = { ...last, data: { text: last.data.text + event.data.text } }
                continue
              }
            }
            next.push(event)
          }
          return next.slice(-500)
        })
      }
      stream.addEventListener('brain', message => {
        if (source !== stream) return
        const event = JSON.parse(message.data)
        if (event.type === 'paused' || event.type === 'resumed') refreshStatus()
        if (buffer) buffer.push(event)
        else receive([event])
      })
      stream.onopen = async () => {
        if (source !== stream) return
        setOnline(true)
        refreshStatus()
        snapshot = new AbortController()
        let history
        try {
          history = await request('brain/history', undefined, AbortSignal.any([snapshot.signal, AbortSignal.timeout(5000)]))
        } catch { /* Still display live events when history is unavailable. */ }
        if (source !== stream) return
        setHistoryError(!Array.isArray(history))
        receive([...(Array.isArray(history) ? history : []), ...buffer].sort((a,b) => a.id - b.id), true)
        buffer = null
      }
      stream.onerror = () => {
        if (source !== stream) return
        // Explicitly stop the browser's retry before scheduling our own. This
        // also recovers from terminal HTTP errors where it won't auto-retry.
        stream.close()
        source = null
        snapshot?.abort()
        setOnline(false)
        retry = setTimeout(connect, 2000)
      }
    }
    connect()
    return () => {
      clearTimeout(retry)
      source?.close()
      source = null
      snapshot?.abort()
    }
  }, [refreshStatus])
  return { events, online, historyError, visionSeq }
}
