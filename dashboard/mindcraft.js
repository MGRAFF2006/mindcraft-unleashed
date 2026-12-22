// BlueMap 5.30 webapp script. Install in bluemap/web and list in webapp.conf.
// A loaded iframe can still be an error page or an empty world. Confirm terrain
// once, then keep reporting controls even while zooming or browsing other maps.
if (window.parent !== window) {
  window.bluemap?.setTheme?.('dark')
  let follow = true
  let ready = false

  function hasTerrain(map) {
    for (const manager of [map.hiresTileManager, ...(map.lowresTileManager || [])]) {
      if (!manager) continue
      for (const tile of manager.tiles.values()) if (tile.loaded) return true
    }
    return false
  }

  window.addEventListener('message', event => {
    if (event.source !== window.parent || !/^http:\/\/(localhost|127\.0\.0\.1):\d+$/.test(event.origin)) return
    const { type, id, player } = event.data || {}
    if (!['mindcraft:status', 'mindcraft:follow', 'mindcraft:stop'].includes(type)) return
    const app = window.bluemap
    const viewer = app?.mapViewer
    const map = viewer?.map
    if (!map) return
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
    if (!ready && here) ready = hasTerrain(map)
    if (ready) window.parent.postMessage({
      type: 'mindcraft:ready', id, following: !!marker && controls?.data?.followingPlayer === marker.data,
    }, event.origin)
  })
}
