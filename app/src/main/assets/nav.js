(function () {
  // QuadView page navigation: arrows jump between links/buttons, OK opens.
  if (window.__qvNav) return;
  var st = document.createElement('style');
  st.textContent = '.__qvf{outline:3px solid #4c9dff !important;outline-offset:2px !important;' +
    'box-shadow:0 0 0 7px rgba(76,157,255,.28) !important;border-radius:6px}';
  (document.head || document.documentElement).appendChild(st);

  var cur = null;
  var SEL = 'a[href],button,input:not([type=hidden]),select,textarea,summary,[role=button],[role=link],' +
    '[role=tab],[role=menuitem],[role=option],[onclick],[tabindex]:not([tabindex="-1"]),[contenteditable=true]';

  function visibleRect(e) {
    var r = e.getBoundingClientRect();
    if (r.width < 6 || r.height < 6) return null;
    var cs = getComputedStyle(e);
    if (cs.visibility === 'hidden' || cs.display === 'none' || parseFloat(cs.opacity) === 0) return null;
    return r;
  }
  function targets() {
    var out = [], seen = new Set();
    document.querySelectorAll(SEL).forEach(function (e) {
      if (e.disabled || seen.has(e)) return;
      for (var p = e.parentElement; p; p = p.parentElement) if (seen.has(p)) return; // skip nested
      var r = visibleRect(e);
      if (!r || r.bottom < -innerHeight * 0.5 || r.top > innerHeight * 1.5) return;
      seen.add(e);
      out.push(e);
    });
    return out;
  }
  function label(e) {
    return ((e.getAttribute('aria-label') || e.innerText || e.value || e.placeholder || e.title || e.alt || '') + '')
      .trim().replace(/\s+/g, ' ').slice(0, 80);
  }
  function set(e) {
    if (cur && cur !== e) cur.classList.remove('__qvf');
    cur = e;
    e.classList.add('__qvf');
    try { e.scrollIntoView({ block: 'nearest', inline: 'nearest', behavior: 'smooth' }); }
    catch (x) { e.scrollIntoView(false); }
    return label(e) || 'item';
  }
  function mid(r) { return { x: (r.left + r.right) / 2, y: (r.top + r.bottom) / 2 }; }
  function first() {
    var best = null, bs = 1e12;
    targets().forEach(function (e) {
      var r = e.getBoundingClientRect();
      if (r.top < 0 || r.top > innerHeight) return;
      var s = r.top * 3 + r.left;
      if (s < bs) { bs = s; best = e; }
    });
    return best;
  }
  function find(dir) {
    var c = cur.getBoundingClientRect(), cc = mid(c), best = null, bs = 1e12;
    targets().forEach(function (e) {
      if (e === cur || cur.contains(e) || e.contains(cur)) return;
      var p = mid(e.getBoundingClientRect()), dx = p.x - cc.x, dy = p.y - cc.y, s;
      if (dir === 'right') { if (dx <= 8) return; s = dx + Math.abs(dy) * 3; }
      else if (dir === 'left') { if (dx >= -8) return; s = -dx + Math.abs(dy) * 3; }
      else if (dir === 'down') { if (dy <= 8) return; s = dy + Math.abs(dx) * 0.7; }
      else { if (dy >= -8) return; s = -dy + Math.abs(dx) * 0.7; }
      if (s < bs) { bs = s; best = e; }
    });
    return best;
  }

  window.__qvNav = {
    move: function (dir) {
      if (!cur || !document.documentElement.contains(cur)) {
        var f = first();
        return f ? set(f) : '';
      }
      if (dir === 'start') return set(cur);
      var b = find(dir);
      if (b) return set(b);
      if (dir === 'down' || dir === 'up') {
        window.scrollBy(0, (dir === 'down' ? 1 : -1) * innerHeight * 0.6);
        var b2 = find(dir);
        if (b2) return set(b2);
        return 'scrolled';
      }
      return '';
    },
    click: function () {
      if (!cur) return '';
      var t = cur.tagName;
      if (t === 'INPUT' || t === 'TEXTAREA' || t === 'SELECT' || cur.isContentEditable) {
        cur.focus();
        return 'input';
      }
      if (cur.focus) cur.focus();
      cur.click();
      return 'clicked';
    },
    stop: function () { if (cur) cur.classList.remove('__qvf'); cur = null; }
  };
})();
