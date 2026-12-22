// BlueMap 5.30 webapp script. Install in bluemap/web and list in webapp.conf.
// A loaded iframe can still be an error page. Confirm terrain or a pending
// player tile, then keep reporting controls during navigation and live renders.
if (window.parent !== window) {
  // The isolated server viewer supplies its dashboard origin. The local webapp
  // accepts only a loopback parent and alone supports player follow.
  const remote = typeof deckOrigin !== 'undefined'
  let follow = true
  let ready = false

  function hasTerrain(map) {
    for (const manager of [map.hiresTileManager, ...(map.lowresTileManager || [])]) {
      if (!manager) continue
      for (const tile of manager.tiles.values()) if (tile.loaded) return true
    }
    return false
  }

  // Loaded low-res tiles can cover a whole region but still be blank at the
  // player. Only test the detailed center tile while actually following.
  function waitingForTerrain(map) {
    const manager = map.hiresTileManager
    if (!manager?.centerTile || !manager.viewDistanceX || !manager.viewDistanceZ) return false
    const { x, y: z } = manager.centerTile
    for (const tile of manager.tiles.values()) {
      if (tile.x === x && tile.z === z) return !tile.loaded
    }
    return false
  }

  // Leave standalone BlueMap and older dashboards with the native toolbar.
  let integrated = false
  function integrate() {
    const style = document.createElement('style')
    style.textContent = `
      #app .control-bar, #app #zoom-buttons { display: none }
      #app .side-menu {
        --theme-bg: #1d201f; --theme-bg-light: #303430; --theme-bg-hover: #292d2a;
        --theme-fg: #f0f1ed; --theme-fg-light: #a2deb3;
        font-family: system-ui, sans-serif;
      }
      #map-container .bm-marker-player .bm-player-name {
        background: #121916e8; border: 1px solid #ffffff24; border-radius: 7px;
        padding: 3px 8px; font: 550 12px/1.5 system-ui, sans-serif;
      }
    `
    document.head.append(style)
    integrated = !!style.sheet
    if (integrated) window.bluemap.setTheme?.('dark')
  }

  function adjustCamera(app, action, player) {
    const viewer = app.mapViewer
    const camera = viewer.controlsManager
    const zoom = camera.controls?.mouseZoom
    const light = viewer.data.uniforms.sunlightStrength
    switch (action) {
      case 'in': if (zoom) zoom.deltaZoom -= 3; break
      case 'out': if (zoom) zoom.deltaZoom += 3; break
      case 'north': camera.rotation = 0; break
      case 'light': light.value = light.value > 0.6 ? 0.25 : 1; viewer.redraw(); break
      case 'menu': app.appState.menu.reOpenPage(); break
      case 'flat':
      case 'perspective':
        // BlueMap detaches the active controls during a projection change.
        follow = follow || camera.controls?.data?.followingPlayer?.playerUuid === player
        if (action === 'flat') app.setFlatView(250)
        else {
          camera.angle = 0.65
          app.setPerspectiveView(250)
        }
        break
    }
  }

  window.addEventListener('message', event => {
    if (event.source !== window.parent) return
    if (remote ? event.origin !== deckOrigin : !/^http:\/\/(localhost|127\.0\.0\.1):\d+$/.test(event.origin)) return
    const { type, id, player, action, toolbar } = event.data || {}
    if (remote ? type !== 'mindcraft:camera' : !['mindcraft:status', 'mindcraft:follow', 'mindcraft:stop'].includes(type)) return
    const app = window.bluemap
    const viewer = app?.mapViewer
    const map = viewer?.map
    if (!map) return
    if (toolbar && !integrated && app.appState?.menu && viewer.data?.uniforms?.sunlightStrength) integrate()
    if (integrated && action) adjustCamera(app, action, player)
    const camera = integrated ? {
      mode: app.appState.controls.state, menu: app.appState.menu.isOpen,
      day: viewer.data.uniforms.sunlightStrength.value > 0.6,
      rotation: viewer.controlsManager.rotation,
      flat: map.data.flatView, perspective: map.data.perspectiveView,
    } : null
    if (remote) {
      if (!ready) ready = hasTerrain(map)
      if (ready && camera) window.parent.postMessage({ type: 'mindcraft:camera', camera }, event.origin)
      return
    }
    const here = map.data.id === id
    if (type === 'mindcraft:follow') {
      follow = true
      if (!here) {
        app.switchMap(id, false).catch(() => { follow = false })
        return
      }
      if (!viewer.controlsManager.controls?.followPlayerMarker) app.setPerspectiveView(0)
    }
    const controls = viewer.controlsManager.controls
    if (type === 'mindcraft:stop') {
      follow = false
      controls?.stopFollowingPlayerMarker?.()
    }
    // BlueMap replaces a marker when a hidden player reappears. Its controls
    // retain the old data object until the player pans or explicitly stops.
    const target = controls?.data?.followingPlayer
    const tracking = follow || target?.playerUuid === player
    const marker = here && tracking && app.playerMarkerManager?.getPlayerMarker(player)
    if (marker && controls?.followPlayerMarker) {
      if (target !== marker.data) controls.followPlayerMarker(marker)
      follow = false
    }
    const following = !!marker && controls?.data?.followingPlayer === marker.data
    const pending = following && !camera?.menu && camera?.mode === 'perspective' && waitingForTerrain(map)
    if (!ready && here) ready = pending || hasTerrain(map)
    if (ready) window.parent.postMessage({
      camera,
      type: 'mindcraft:ready', id, following, pending,
    }, event.origin)
  })
}
