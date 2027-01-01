// BlueMap's web-map stops polling for players while it is connected to the live-events of the webserver.
// But the BlueMap CLI never sends any events for players, so we have to keep the polling going.
setInterval(() => {
    const players = window.bluemap?.playerMarkerManager;
    if (players && !players.disposed && players._paused) players.resumeAutoUpdates();
}, 1000);
