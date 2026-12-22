// BlueMap 5.30 webapp script. Install in bluemap/web and list in webapp.conf.
// Only respond to a local Control Deck parent. A loaded iframe can still be an
// error page or an empty world, so wait for an actual terrain tile before ack.
if (window.parent !== window) {
  window.bluemap?.setTheme?.('dark')
  let follow = true
  window.addEventListener('message', event => {
    if (event.source !== window.parent || !/^http:\/\/(localhost|127\.0\.0\.1):\d+$/.test(event.origin)) return
    const { type, id, player } = event.data || {}
    if (!['mindcraft:status', 'mindcraft:follow', 'mindcraft:stop'].includes(type)) return
    const app = window.bluemap
    const viewer = app?.mapViewer
    const map = viewer?.map
    if (!map || map.data.id !== id) return
    const controls = viewer.controlsManager.controls
    if (type === 'mindcraft:follow') follow = true
    if (type === 'mindcraft:stop') {
      follow = false
      controls?.stopFollowingPlayerMarker?.()
    }
    if (follow && controls?.followPlayerMarker) {
      const marker = app.playerMarkerManager?.getPlayerMarker(player)
      if (marker) {
        controls.followPlayerMarker(marker)
        follow = false
      }
    }
    const ready = Array.from(map.hiresTileManager.tiles.values()).some(tile => tile.loaded)
    if (ready) window.parent.postMessage({
      type: 'mindcraft:ready', id, following: controls?.data?.followingPlayer?.playerUuid === player,
    }, event.origin)
  })
}
