// Use the server's published BlueMap 5 webapp only if it allows cross-origin
// reads. Never load its scripts in the dashboard's own origin.
export async function serverViewer(url, signal) {
  const page = new URL(url)
  const response = await fetch(page, {
    credentials: 'omit', referrerPolicy: 'no-referrer', redirect: 'error', signal,
  })
  if (!response.ok || !response.headers.get('content-type')?.includes('text/html')) return null
  const html = await response.text()
  // Recognize the stock Vite entry points without copying arbitrary HTML.
  const js = html.match(/<script\b[^>]*\bsrc=["']\.\/(assets\/index-[\w-]+\.js)["']/i)?.[1]
  const css = html.match(/<link\b[^>]*\bhref=["']\.\/(assets\/index-[\w-]+\.css)["']/i)?.[1]
  if (!js || !css || !html.includes('id="map-container"')) return null
  const base = new URL('.', page).href.replaceAll('&', '&amp;')
  // An opaque sandbox has no persistent storage. The viewer must also leave
  // the frame URL alone because its base points at the server's asset path.
  const viewer = `<!doctype html><html><head>
    <meta name="referrer" content="no-referrer">
    <meta http-equiv="Content-Security-Policy" content="default-src ${page.origin}; script-src 'unsafe-inline' ${page.origin}; style-src 'unsafe-inline' ${page.origin}; img-src data: blob: ${page.origin}; worker-src blob:; frame-src 'none'; form-action 'none'">
    <base href="${base}">
    <link rel="stylesheet" href="${css}">
    <script>
      Object.defineProperty(window, 'localStorage', {value: {getItem() { return null }, setItem() {}}})
      history.replaceState = () => {}
      const deckOrigin = ${JSON.stringify(location.origin)}
      ${__BLUEMAP_BRIDGE__}
    </script>
    <script type="module" src="${js}"></script>
    </head><body style="margin:0"><div id="map-container"></div><div id="app"></div></body></html>`
  return 'data:text/html;charset=utf-8,' + encodeURIComponent(viewer) + page.hash
}
