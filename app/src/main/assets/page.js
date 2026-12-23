(function () {
  // Injected into every pane: sound, keep-playing, fill-pane, zoom, and "is the user typing?".
  if (window.__qv) return;
  // muted stays null (hands off) until the app says otherwise: in the page itself via the app,
  // inside embedded players (other sites' frames) via a message from the page above them.
  var q = window.__qv = { muted: null, videoOnly: false, zoom: 1, userPaused: false, hold: false, filled: null,
    clickedAt: 0, clicks: 0, handsOff: false, toldMuted: null, toldAt: 0, lastMuted: null };

  // Embedded player frames: take sound / pause instructions from the page that contains them
  window.addEventListener('message', function (e) {
    var d = e.data;
    if (!d || e.source !== window.parent) return;
    if (typeof d.__qvMuted === 'boolean' && d.__qvMuted !== q.muted) { q.muted = d.__qvMuted; q.apply(); }
    if (typeof d.__qvHandsOff === 'boolean') q.handsOff = d.__qvHandsOff;
    if (d.__qvToggle) q.toggle();
  });
  function tellFrames(msg) {
    document.querySelectorAll('iframe').forEach(function (f) {
      try { f.contentWindow.postMessage(msg, '*'); } catch (e) {}
    });
  }
  // Some players keep forcing mute in their own controls: press their unmute button instead
  function clickUnmute() {
    if (Date.now() - q.clickedAt < 6000 || q.clicks >= 2) return; // try at most twice, then leave the player alone
    var b = document.querySelector('[aria-label*="nmute" i],[title*="nmute" i],[aria-label*="Turn on sound" i],' +
      '.vjs-mute-control,.jw-icon-volume,.plyr__control[data-plyr="mute"],.ytp-mute-button,[class*="unmute" i]');
    if (b) { q.clickedAt = Date.now(); q.clicks++; try { b.click(); } catch (e) {} }
  }

  function area(e) { var r = e.getBoundingClientRect(); return r.width * r.height; }
  function bigVideo() {
    var b = null, a = 0;
    document.querySelectorAll('video').forEach(function (v) { var s = area(v); if (s > a) { a = s; b = v; } });
    return b;
  }
  // What "fill pane" enlarges: the main video, or else the biggest embedded player frame
  function fillTarget() {
    var v = bigVideo();
    if (v && area(v) > 40000) return v;
    var b = null, a = 0;
    document.querySelectorAll('iframe').forEach(function (f) { var s = area(f); if (s > 24000 && s > a) { a = s; b = f; } });
    return b || v;
  }
  function yt() {
    var p = document.getElementById('movie_player');
    return (p && typeof p.mute === 'function' && typeof p.getPlayerState === 'function') ? p : null;
  }
  var FILL = { position: 'fixed', top: '0', left: '0', width: '100vw', height: '100vh', 'max-width': 'none',
    'max-height': 'none', margin: '0', transform: 'none', 'z-index': '2147483647', background: '#000', 'object-fit': 'contain' };
  function fill(e) {
    if (e.__qvOrig === undefined) e.__qvOrig = e.getAttribute('style');
    for (var k in FILL) e.style.setProperty(k, FILL[k], 'important');
    document.documentElement.style.overflow = 'hidden';
  }
  function unfill(e) {
    if (e.__qvOrig === null || e.__qvOrig === undefined) e.removeAttribute('style'); else e.setAttribute('style', e.__qvOrig);
    e.__qvOrig = undefined;
    document.documentElement.style.overflow = '';
  }

  q.big = bigVideo;
  q.apply = function () {
    var p = yt();
    if (p) {
      try {
        if (q.muted === true) { if (!p.isMuted()) p.mute(); }
        else if (q.muted === false) { if (p.isMuted()) p.unMute(); if (p.getVolume && p.getVolume() < 100) p.setVolume(100); }
        var st = p.getPlayerState();
        if ((st === 2 || st === 5) && !q.userPaused && !q.hold && !q.handsOff) {
          if (!q.ytPausedAt) q.ytPausedAt = Date.now();
          else if (Date.now() - q.ytPausedAt > 4000) { q.ytPausedAt = 0; p.playVideo(); }
        } else q.ytPausedAt = 0;
      } catch (e) {}
    }
    // Only touch the main video. Sites often keep extra hidden videos (ads, previews, preloading);
    // starting or adjusting those makes the main one stutter on TV boxes with few video decoders.
    var main = bigVideo();
    var changed = q.muted !== q.lastMuted;
    q.lastMuted = q.muted;
    if (q.muted === true) {
      document.querySelectorAll('video,audio').forEach(function (v) { if (!v.muted) v.muted = true; });
    } else if (q.muted === false && main) {
      if (changed || !q.handsOff) {
        if (main.muted && main.__qvUnmuted && !changed) {
          // the player muted itself again after we unmuted it
          main.__qvRemuted = (main.__qvRemuted || 0) + 1;
          if (main.__qvRemuted === 2) clickUnmute();
        }
        if (main.muted && (main.__qvRemuted || 0) < 4) { main.muted = false; main.__qvUnmuted = true; }
        if (!main.__qvVol && main.volume < 1) { main.volume = 1; main.__qvVol = true; }
      }
    }
    // Keep playing: only if the main video has sat paused for a while (not just buffering or the
    // player's own brief pause), and never when you paused it or chose "let the site control playback".
    if (!p && main && !q.handsOff && !q.userPaused && !q.hold && !main.ended && main.readyState >= 2) {
      if (main.paused) {
        if (!main.__qvPausedAt) main.__qvPausedAt = Date.now();
        else if (Date.now() - main.__qvPausedAt > 4000) {
          main.__qvPausedAt = 0;
          var r = main.play(); if (r && r.catch) r.catch(function () {});
        }
      } else main.__qvPausedAt = 0;
    }
    // Pass the sound setting into embedded players only when it changes (and every 10 s for new frames)
    if (q.muted !== null && (q.muted !== q.toldMuted || Date.now() - q.toldAt > 10000)) {
      q.toldMuted = q.muted; q.toldAt = Date.now();
      tellFrames({ __qvMuted: q.muted, __qvHandsOff: q.handsOff });
    }
    // Finished? Tell the app so it can play the next video in this pane's queue (once per video)
    var ended = false;
    if (p) { try { ended = p.getPlayerState() === 0; } catch (e) {} }
    else { var bv = bigVideo(); ended = !!(bv && bv.ended && isFinite(bv.duration) && bv.duration > 0); }
    if (ended && !q.endSent) { q.endSent = true; try { if (window.QVT && QVT.ended) QVT.ended(); } catch (e) {} }
    else if (!ended) q.endSent = false;

    var t = q.videoOnly ? fillTarget() : null;
    if (q.filled && (q.filled !== t || !document.documentElement.contains(q.filled))) { unfill(q.filled); q.filled = null; }
    if (t && (q.filled !== t || t.style.position !== 'fixed')) { fill(t); q.filled = t; }
    var z = q.zoom === 1 ? '' : String(q.zoom);
    if (document.documentElement.style.zoom !== z) document.documentElement.style.zoom = z;
  };
  q.toggle = function () {
    var p = yt(), v = bigVideo(), paused;
    if (p) { paused = p.getPlayerState() !== 1; } else { paused = v ? v.paused : false; }
    q.userPaused = !paused; q.hold = false;
    if (p) { if (paused) p.playVideo(); else p.pauseVideo(); }
    else if (v) { if (paused) v.play(); else v.pause(); }
    else tellFrames({ __qvToggle: 1 }); // the player is inside an embedded frame
  };

  // Tell the app when a text box has focus, so keyboard arrows/Enter go to it (suggestion lists)
  function isText(e) {
    if (!e) return false;
    if (e.isContentEditable) return true;
    if (e.tagName === 'TEXTAREA') return true;
    if (e.tagName !== 'INPUT') return false;
    return ['text', 'search', 'email', 'password', 'url', 'tel', 'number'].indexOf((e.type || 'text').toLowerCase()) >= 0;
  }
  function report() { try { if (window.QVT) QVT.typing(isText(document.activeElement)); } catch (e) {} }
  document.addEventListener('focusin', report, true);
  document.addEventListener('focusout', function () { setTimeout(report, 60); }, true);

  setInterval(function () { q.apply(); }, 2000);
})();
