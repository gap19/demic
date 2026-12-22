(function () {
  const state = {
    mode: 'paginated',
    currentPage: 0,
    totalPages: 1,
    chapterWords: 0,
    chapterReady: false,
    prefTimer: null,
    loadGeneration: 0,
    touchStartX: 0,
    touchStartY: 0,
    touchStartTime: 0,
    pinchStartDist: 0,
    pinchAccumDelta: 0,
    longPressTimer: null,
    searchHits: [],
    searchIndex: -1
  };

  const viewport = document.getElementById('viewport');
  const track = document.getElementById('content-track');
  const root = document.getElementById('content-root');

  function bridge() {
    return window.DemicBridge || null;
  }

  function computePagination(shouldReport) {
    if (state.mode !== 'paginated') {
      state.totalPages = 1;
      state.currentPage = 0;
      track.style.transform = 'none';
      if (shouldReport !== false) reportState();
      return;
    }
    const vw = window.innerWidth || 360;
    const sw = root.scrollWidth;
    state.totalPages = Math.max(1, Math.ceil((sw - 2) / vw));
    if (state.currentPage >= state.totalPages) {
      state.currentPage = state.totalPages - 1;
    }
    if (state.currentPage < 0) state.currentPage = 0;
    applyTransform(false);
    if (shouldReport !== false) reportState();
  }

  function applyTransform(animated) {
    if (state.mode !== 'paginated') return;
    const vw = window.innerWidth || 360;
    track.style.transition = animated ? 'transform 0.19s cubic-bezier(0.22, 0.61, 0.36, 1)' : 'none';
    track.style.transform = 'translate3d(' + (-state.currentPage * vw) + 'px, 0, 0)';
  }

  function findVisibleAnchor() {
    const blocks = root.querySelectorAll('[data-anchor]');
    if (!blocks.length) return { anchorId: '', pdfPage: 0 };
    const vw = window.innerWidth || 360;
    const vh = window.innerHeight || 640;

    if (state.mode === 'paginated') {
      for (let i = 0; i < blocks.length; i++) {
        const rect = blocks[i].getBoundingClientRect();
        if (rect.right > 8 && rect.left < vw - 8 && rect.bottom > 8) {
          return {
            anchorId: blocks[i].getAttribute('data-anchor') || '',
            pdfPage: parseInt(blocks[i].getAttribute('data-pdf-page') || '0', 10)
          };
        }
      }
    } else {
      for (let i = 0; i < blocks.length; i++) {
        const rect = blocks[i].getBoundingClientRect();
        if (rect.bottom > 36 && rect.top < vh) {
          return {
            anchorId: blocks[i].getAttribute('data-anchor') || '',
            pdfPage: parseInt(blocks[i].getAttribute('data-pdf-page') || '0', 10)
          };
        }
      }
    }
    const first = blocks[0];
    return {
      anchorId: first.getAttribute('data-anchor') || '',
      pdfPage: parseInt(first.getAttribute('data-pdf-page') || '0', 10)
    };
  }

  function reportState() {
    if (!state.chapterReady) return;
    const b = bridge();
    if (!b || !b.onViewportState) return;

    let ratio = 0;
    if (state.mode === 'paginated') {
      ratio = state.totalPages <= 1 ? 1.0 : state.currentPage / (state.totalPages - 1);
    } else {
      const maxScroll = Math.max(1, document.documentElement.scrollHeight - window.innerHeight);
      ratio = Math.min(1, Math.max(0, window.scrollY / maxScroll));
    }

    const vis = findVisibleAnchor();
    const remainingWords = Math.max(0, Math.round(state.chapterWords * (1 - ratio)));
    const remainingMin = Math.max(1, Math.ceil(remainingWords / 210));
    b.onViewportState(
      state.currentPage,
      state.totalPages,
      ratio,
      vis.anchorId,
      vis.pdfPage,
      remainingMin
    );
  }

  function goToPage(pageIdx, animated) {
    if (state.mode !== 'paginated') return false;
    if (pageIdx < 0) {
      if (bridge() && bridge().onBoundaryReached) bridge().onBoundaryReached(-1);
      return false;
    }
    if (pageIdx >= state.totalPages) {
      if (bridge() && bridge().onBoundaryReached) bridge().onBoundaryReached(1);
      return false;
    }
    state.currentPage = pageIdx;
    applyTransform(animated);
    reportState();
    return true;
  }

  function jumpToAnchor(anchorId) {
    const el = document.getElementById(anchorId);
    if (!el) return;
    if (state.mode === 'paginated') {
      const vw = window.innerWidth || 360;
      const trackLeft = track.getBoundingClientRect().left;
      const elLeft = el.getBoundingClientRect().left - trackLeft;
      const targetPage = Math.max(0, Math.min(state.totalPages - 1, Math.floor(elLeft / vw)));
      goToPage(targetPage, false);
    } else {
      el.scrollIntoView({ behavior: 'auto', block: 'start' });
      setTimeout(reportState, 60);
    }
  }

  function jumpToProgress(ratio) {
    const clamped = Math.max(0, Math.min(1, ratio));
    if (state.mode === 'paginated') {
      const target = Math.round(clamped * Math.max(0, state.totalPages - 1));
      goToPage(target, false);
    } else {
      const maxScroll = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
      window.scrollTo(0, Math.round(clamped * maxScroll));
      setTimeout(reportState, 60);
    }
  }

  function applyHighlights(highlights) {
    if (!Array.isArray(highlights)) return;
    // Clear existing highlight spans safely
    root.querySelectorAll('span[data-hl-id]').forEach(function (sp) {
      const parent = sp.parentNode;
      if (parent) {
        parent.replaceChild(document.createTextNode(sp.textContent || ''), sp);
        parent.normalize();
      }
    });

    for (let i = 0; i < highlights.length; i++) {
      const h = highlights[i];
      const para = document.getElementById(h.paragraphId);
      if (!para || !h.selectedText) continue;
      highlightTextInNode(para, h.selectedText, 'demic-hl-' + (h.colorKey || 'ochre').toLowerCase(), h.id);
    }
  }

  function highlightTextInNode(container, targetText, className, hlId) {
    const walker = document.createTreeWalker(container, NodeFilter.SHOW_TEXT, null);
    let node;
    while ((node = walker.nextNode())) {
      const idx = node.nodeValue.indexOf(targetText);
      if (idx >= 0) {
        const range = document.createRange();
        range.setStart(node, idx);
        range.setEnd(node, idx + targetText.length);
        const span = document.createElement('span');
        span.className = className;
        if (hlId !== undefined && hlId !== null) span.setAttribute('data-hl-id', String(hlId));
        try {
          range.surroundContents(span);
        } catch (e) {
          // Cross-node selection fallback: apply class on parent block silently
        }
        return true;
      }
    }
    return false;
  }

  function clearSearch() {
    root.querySelectorAll('mark.demic-search-hit').forEach(function (mk) {
      const p = mk.parentNode;
      if (p) {
        p.replaceChild(document.createTextNode(mk.textContent || ''), mk);
        p.normalize();
      }
    });
    state.searchHits = [];
    state.searchIndex = -1;
  }

  function runSearch(query) {
    clearSearch();
    const q = (query || '').trim();
    if (q.length < 2) {
      if (bridge() && bridge().onSearchResults) bridge().onSearchResults(0, 0);
      return;
    }
    const lowerQ = q.toLowerCase();
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
    const nodes = [];
    let n;
    while ((n = walker.nextNode())) {
      if (n.nodeValue && n.nodeValue.toLowerCase().indexOf(lowerQ) >= 0) {
        nodes.push(n);
      }
    }
    nodes.forEach(function (textNode) {
      const val = textNode.nodeValue;
      const lowerVal = val.toLowerCase();
      let lastIdx = 0;
      let idx = lowerVal.indexOf(lowerQ, lastIdx);
      if (idx < 0) return;
      const frag = document.createDocumentFragment();
      while (idx >= 0) {
        if (idx > lastIdx) frag.appendChild(document.createTextNode(val.slice(lastIdx, idx)));
        const mk = document.createElement('mark');
        mk.className = 'demic-search-hit';
        mk.textContent = val.slice(idx, idx + q.length);
        frag.appendChild(mk);
        state.searchHits.push(mk);
        lastIdx = idx + q.length;
        idx = lowerVal.indexOf(lowerQ, lastIdx);
      }
      if (lastIdx < val.length) frag.appendChild(document.createTextNode(val.slice(lastIdx)));
      textNode.parentNode.replaceChild(frag, textNode);
    });

    if (state.searchHits.length > 0) {
      state.searchIndex = 0;
      focusSearchHit(0);
    } else if (bridge() && bridge().onSearchResults) {
      bridge().onSearchResults(0, 0);
    }
  }

  function focusSearchHit(idx) {
    if (!state.searchHits.length) return;
    state.searchHits.forEach(function (el) { el.classList.remove('demic-search-active'); });
    state.searchIndex = ((idx % state.searchHits.length) + state.searchHits.length) % state.searchHits.length;
    const hit = state.searchHits[state.searchIndex];
    hit.classList.add('demic-search-active');

    if (state.mode === 'paginated') {
      const vw = window.innerWidth || 360;
      const trackLeft = track.getBoundingClientRect().left;
      const hitLeft = hit.getBoundingClientRect().left - trackLeft;
      const targetPage = Math.max(0, Math.min(state.totalPages - 1, Math.floor(hitLeft / vw)));
      goToPage(targetPage, false);
    } else {
      hit.scrollIntoView({ behavior: 'smooth', block: 'center' });
    }
    if (bridge() && bridge().onSearchResults) {
      bridge().onSearchResults(state.searchIndex + 1, state.searchHits.length);
    }
  }

  // Click delegation for citations, figures, equations, and table snapshots
  root.addEventListener('click', function (ev) {
    const cite = ev.target.closest('a.cite-link');
    if (cite) {
      ev.preventDefault();
      ev.stopPropagation();
      if (bridge() && bridge().onCitationTap) {
        bridge().onCitationTap(cite.getAttribute('data-ref-ids') || '');
      }
      return;
    }

    const assetRef = ev.target.closest('a.asset-ref');
    if (assetRef) {
      ev.preventDefault();
      ev.stopPropagation();
      if (bridge() && bridge().onAssetRefTap) {
        bridge().onAssetRefTap(assetRef.getAttribute('data-asset-id') || '');
      }
      return;
    }

    const zoomTarget = ev.target.closest('[data-zoom-src]');
    if (zoomTarget) {
      ev.preventDefault();
      ev.stopPropagation();
      if (bridge() && bridge().onAssetZoom) {
        bridge().onAssetZoom(
          zoomTarget.getAttribute('data-zoom-src') || '',
          zoomTarget.getAttribute('data-zoom-caption') || ''
        );
      }
      return;
    }
  });

  // Touch gestures: page turns, tap zones, pinch-to-scale font, and long-press paragraph menu
  viewport.addEventListener('touchstart', function (ev) {
    if (state.longPressTimer) {
      clearTimeout(state.longPressTimer);
      state.longPressTimer = null;
    }
    if (ev.touches.length === 2) {
      const dx = ev.touches[0].clientX - ev.touches[1].clientX;
      const dy = ev.touches[0].clientY - ev.touches[1].clientY;
      state.pinchStartDist = Math.hypot(dx, dy);
      state.pinchAccumDelta = 0;
      return;
    }
    if (ev.touches.length === 1) {
      const t = ev.touches[0];
      state.touchStartX = t.clientX;
      state.touchStartY = t.clientY;
      state.touchStartTime = Date.now();

      const block = ev.target.closest('[data-anchor]');
      if (block && !ev.target.closest('a, button, img')) {
        state.longPressTimer = setTimeout(function () {
          const sel = window.getSelection();
          const chosen = sel && sel.toString().trim().length >= 3
            ? sel.toString().trim()
            : (block.textContent || '').trim().slice(0, 260);
          if (chosen && bridge() && bridge().onPassageAction) {
            bridge().onPassageAction(
              block.getAttribute('data-anchor') || '',
              parseInt(block.getAttribute('data-pdf-page') || '0', 10),
              chosen
            );
          }
        }, 560);
      }
    }
  }, { passive: true });

  viewport.addEventListener('touchmove', function (ev) {
    if (ev.touches.length === 2 && state.pinchStartDist > 0) {
      if (state.longPressTimer) { clearTimeout(state.longPressTimer); state.longPressTimer = null; }
      const dx = ev.touches[0].clientX - ev.touches[1].clientX;
      const dy = ev.touches[0].clientY - ev.touches[1].clientY;
      const dist = Math.hypot(dx, dy);
      const diff = dist - state.pinchStartDist;
      if (Math.abs(diff - state.pinchAccumDelta) >= 28) {
        const step = diff > state.pinchAccumDelta ? 1 : -1;
        state.pinchAccumDelta = diff;
        if (bridge() && bridge().onPinchFontSize) bridge().onPinchFontSize(step);
      }
      return;
    }
    if (ev.touches.length === 1 && state.longPressTimer) {
      const dx = Math.abs(ev.touches[0].clientX - state.touchStartX);
      const dy = Math.abs(ev.touches[0].clientY - state.touchStartY);
      if (dx > 12 || dy > 12) {
        clearTimeout(state.longPressTimer);
        state.longPressTimer = null;
      }
    }
  }, { passive: true });

  viewport.addEventListener('touchend', function (ev) {
    if (state.longPressTimer) {
      clearTimeout(state.longPressTimer);
      state.longPressTimer = null;
    }
    if (state.pinchStartDist > 0 && ev.touches.length < 2) {
      state.pinchStartDist = 0;
      return;
    }
    if (ev.changedTouches.length !== 1) return;

    // Ignore tap if text is actively selected
    const sel = window.getSelection();
    if (sel && sel.toString().trim().length >= 3) {
      const anchorEl = sel.anchorNode && sel.anchorNode.parentElement
        ? sel.anchorNode.parentElement.closest('[data-anchor]')
        : null;
      if (anchorEl && bridge() && bridge().onPassageAction) {
        bridge().onPassageAction(
          anchorEl.getAttribute('data-anchor') || '',
          parseInt(anchorEl.getAttribute('data-pdf-page') || '0', 10),
          sel.toString().trim()
        );
      }
      return;
    }

    if (ev.target.closest('a, button, img, .table-scroll-wrap')) return;

    const t = ev.changedTouches[0];
    const dx = t.clientX - state.touchStartX;
    const dy = t.clientY - state.touchStartY;
    const dt = Date.now() - state.touchStartTime;

    if (state.mode === 'paginated' && Math.abs(dx) > 42 && Math.abs(dx) > Math.abs(dy) * 1.4 && dt < 650) {
      if (dx < 0) goToPage(state.currentPage + 1, true);
      else goToPage(state.currentPage - 1, true);
      return;
    }

    if (Math.abs(dx) < 12 && Math.abs(dy) < 12 && dt < 360) {
      const vw = window.innerWidth || 360;
      const ratioX = t.clientX / vw;
      if (state.mode === 'paginated' && ratioX < 0.22) {
        goToPage(state.currentPage - 1, true);
      } else if (state.mode === 'paginated' && ratioX > 0.72) {
        goToPage(state.currentPage + 1, true);
      } else if (bridge() && bridge().onToggleChrome) {
        bridge().onToggleChrome();
      }
    }
  }, { passive: true });

  let scrollTimer = null;
  window.addEventListener('scroll', function () {
    if (state.mode !== 'scroll') return;
    if (scrollTimer) clearTimeout(scrollTimer);
    scrollTimer = setTimeout(reportState, 120);
  }, { passive: true });

  window.addEventListener('resize', function () {
    setTimeout(computePagination, 80);
  });

  function applyPrefsImmediate(prefs) {
    if (!prefs) return;
    document.body.setAttribute('data-theme', prefs.theme || 'cream');
    document.body.setAttribute('data-font', prefs.font || 'literata');
    document.body.setAttribute('data-mode', prefs.mode || 'paginated');
    document.body.setAttribute('data-harmonize', prefs.harmonizeFigures ? 'true' : 'false');
    state.mode = prefs.mode || 'paginated';

    const docStyle = document.documentElement.style;
    docStyle.setProperty('--font-size', (prefs.fontSizeSp || 18) + 'px');
    docStyle.setProperty('--line-height', String(prefs.lineHeight || 1.58));
    docStyle.setProperty('--margin-x', (prefs.marginDp || 18) + 'px');
    docStyle.setProperty('--text-align', prefs.justify ? 'justify' : 'left');
    docStyle.setProperty('--hyphens', prefs.justify ? 'auto' : 'none');
  }

  // Public API invoked from Kotlin
  window.DemicReader = {
    loadChapter: function (htmlFragment, chapterWords, initialProgress, initialAnchor, highlightsJson, prefsObj) {
      if (state.prefTimer) {
        clearTimeout(state.prefTimer);
        state.prefTimer = null;
      }
      state.loadGeneration += 1;
      const myGen = state.loadGeneration;
      state.chapterReady = false;
      state.currentPage = 0;

      if (prefsObj) {
        applyPrefsImmediate(prefsObj);
      }

      clearSearch();
      state.chapterWords = chapterWords || 0;
      root.innerHTML = htmlFragment || '';

      // Recompute after images load or fonts settle
      const imgs = root.querySelectorAll('img');
      imgs.forEach(function (img) {
        if (!img.complete) {
          img.addEventListener('load', function () {
            if (state.loadGeneration !== myGen || !state.chapterReady) return;
            const vis = findVisibleAnchor();
            computePagination(false);
            if (vis.anchorId) jumpToAnchor(vis.anchorId);
            else reportState();
          });
        }
      });

      if (highlightsJson) {
        try {
          applyHighlights(JSON.parse(highlightsJson));
        } catch (e) {}
      }

      const finalize = function () {
        if (state.loadGeneration !== myGen) return;
        computePagination(false);
        if (initialAnchor) {
          jumpToAnchor(initialAnchor);
        } else if (initialProgress > 0) {
          jumpToProgress(initialProgress);
        } else {
          goToPage(0, false);
        }
        state.chapterReady = true;
        reportState();
      };

      if (document.fonts && document.fonts.ready) {
        document.fonts.ready.then(function () { setTimeout(finalize, 40); });
      } else {
        setTimeout(finalize, 60);
      }
    },

    applyPreferences: function (prefs) {
      if (!prefs) return;
      const wasReady = state.chapterReady;
      const prevVis = wasReady ? findVisibleAnchor() : { anchorId: '', pdfPage: 0 };
      applyPrefsImmediate(prefs);
      if (!wasReady) return;

      if (state.prefTimer) {
        clearTimeout(state.prefTimer);
      }
      state.prefTimer = setTimeout(function () {
        state.prefTimer = null;
        if (!state.chapterReady) return;
        computePagination(false);
        if (prevVis.anchorId) {
          jumpToAnchor(prevVis.anchorId);
        }
        reportState();
      }, 45);
    },

    nextPage: function () { return goToPage(state.currentPage + 1, true); },
    prevPage: function () { return goToPage(state.currentPage - 1, true); },
    jumpToAnchor: jumpToAnchor,
    jumpToProgress: jumpToProgress,
    applyHighlights: function (jsonStr) {
      try { applyHighlights(JSON.parse(jsonStr)); } catch (e) {}
    },
    search: runSearch,
    nextSearchHit: function () { focusSearchHit(state.searchIndex + 1); },
    prevSearchHit: function () { focusSearchHit(state.searchIndex - 1); },
    clearSearch: clearSearch
  };
})();
