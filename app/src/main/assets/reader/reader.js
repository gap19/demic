(function () {
  'use strict';

  const state = {
    mode: 'paginated',
    currentPage: 0,
    totalPages: 1,
    chapterWords: 0,
    chapterReady: false,
    prefTimer: null,
    loadGeneration: 0,
    lastLocation: null,
    touchStartX: 0,
    touchStartY: 0,
    touchStartTime: 0,
    touchTableWrap: null,
    touchTableStartScrollLeft: 0,
    pinchStartDist: 0,
    pinchAccumDelta: 0,
    isTouching: false,
    instantDictionary: true,
    dictTimer: null,
    lastDictSignature: '',
    searchHits: [],
    searchIndex: -1,
    searchQuery: ''
  };

  const viewport = document.getElementById('viewport');
  const track = document.getElementById('content-track');
  const root = document.getElementById('content-root');

  function bridge() {
    return window.DemicBridge || null;
  }

  function pageWidth() {
    return window.innerWidth || 360;
  }

  function cssNumber(name, fallback) {
    const v = parseFloat(getComputedStyle(document.documentElement).getPropertyValue(name));
    return isNaN(v) ? fallback : v;
  }

  function topLevelBlocks() {
    return Array.prototype.filter.call(root.querySelectorAll('[data-anchor]'), function (el) {
      return !el.parentElement || !el.parentElement.closest('[data-anchor]');
    });
  }

  function blockMeta(block) {
    return {
      anchorId: block.getAttribute('data-anchor') || '',
      pdfPage: parseInt(block.getAttribute('data-pdf-page') || '0', 10)
    };
  }

  // ---------------------------------------------------------------------------
  // Text offsets inside a block (shared by locations, highlights and search)
  // ---------------------------------------------------------------------------

  function offsetWithinBlock(block, node, offset) {
    const r = document.createRange();
    r.selectNodeContents(block);
    try {
      r.setEnd(node, offset);
    } catch (e) {
      return 0;
    }
    return r.toString().length;
  }

  function pointAtOffset(block, charOffset) {
    const walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT, null);
    let pos = 0;
    let n;
    let last = null;
    while ((n = walker.nextNode())) {
      const len = n.nodeValue.length;
      if (pos + len > charOffset) return { node: n, offset: Math.max(0, charOffset - pos) };
      pos += len;
      last = n;
    }
    return last ? { node: last, offset: last.nodeValue.length } : null;
  }

  function wrapOffsets(block, start, end, factory) {
    if (end <= start) return [];
    const walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT, null);
    const targets = [];
    let pos = 0;
    let n;
    while ((n = walker.nextNode())) {
      const len = n.nodeValue.length;
      const s = pos;
      const e = pos + len;
      if (e > start && s < end) {
        targets.push({ node: n, from: Math.max(0, start - s), to: Math.min(len, end - s) });
      }
      pos = e;
      if (pos >= end) break;
    }
    const created = [];
    targets.forEach(function (t) {
      let node = t.node;
      if (t.to < node.nodeValue.length) node.splitText(t.to);
      if (t.from > 0) node = node.splitText(t.from);
      if (!node.nodeValue.length || !node.parentNode) return;
      const wrapper = factory();
      node.parentNode.insertBefore(wrapper, node);
      wrapper.appendChild(node);
      created.push(wrapper);
    });
    return created;
  }

  function unwrapAll(selector) {
    root.querySelectorAll(selector).forEach(function (el) {
      const parent = el.parentNode;
      if (!parent) return;
      while (el.firstChild) parent.insertBefore(el.firstChild, el);
      parent.removeChild(el);
      parent.normalize();
    });
  }

  // ---------------------------------------------------------------------------
  // Pagination and reading location
  // ---------------------------------------------------------------------------

  function computePagination() {
    if (state.mode !== 'paginated') {
      state.totalPages = 1;
      state.currentPage = 0;
      track.style.transform = 'none';
      return;
    }
    const vw = pageWidth();
    state.totalPages = Math.max(1, Math.ceil((root.scrollWidth - 2) / vw));
    if (state.currentPage >= state.totalPages) state.currentPage = state.totalPages - 1;
    if (state.currentPage < 0) state.currentPage = 0;
    applyTransform(false);
  }

  function applyTransform(animated) {
    if (state.mode !== 'paginated') return;
    const vw = pageWidth();
    track.style.transition = animated ? 'transform 0.19s cubic-bezier(0.22, 0.61, 0.36, 1)' : 'none';
    track.style.transform = 'translate3d(' + (-state.currentPage * vw) + 'px, 0, 0)';
  }

  function rectIsVisible(rect) {
    const vw = pageWidth();
    const vh = window.innerHeight || 640;
    return rect.width > 0 && rect.right > 4 && rect.left < vw - 4 && rect.bottom > 4 && rect.top < vh - 4;
  }

  function firstVisibleBlock() {
    const blocks = topLevelBlocks();
    for (let i = 0; i < blocks.length; i++) {
      const rects = blocks[i].getClientRects();
      for (let j = 0; j < rects.length; j++) {
        if (rectIsVisible(rects[j])) return blocks[i];
      }
    }
    return blocks.length ? blocks[0] : null;
  }

  /** Captures the first visible character position as (anchor, offset). */
  function captureLocation() {
    const marginX = cssNumber('--margin-x', 18);
    const padTop = state.mode === 'paginated' ? cssNumber('--pad-top', 12) : 8;
    const xs = [marginX + 3, marginX + 24, pageWidth() / 2];
    for (let yStep = 0; yStep < 14; yStep++) {
      const y = padTop + 4 + yStep * 18;
      for (let k = 0; k < xs.length; k++) {
        const range = document.caretRangeFromPoint ? document.caretRangeFromPoint(xs[k], y) : null;
        if (!range || !root.contains(range.startContainer)) continue;
        const el = range.startContainer.nodeType === Node.TEXT_NODE ? range.startContainer.parentElement : range.startContainer;
        const block = el && el.closest ? el.closest('[data-anchor]') : null;
        if (!block) continue;
        let top = block;
        while (top.parentElement && top.parentElement.closest('[data-anchor]')) top = top.parentElement.closest('[data-anchor]');
        const meta = blockMeta(top);
        return {
          anchorId: meta.anchorId,
          pdfPage: meta.pdfPage,
          charOffset: offsetWithinBlock(top, range.startContainer, range.startOffset)
        };
      }
    }
    const fallback = firstVisibleBlock();
    if (!fallback) return { anchorId: '', pdfPage: 0, charOffset: 0 };
    const meta = blockMeta(fallback);
    return { anchorId: meta.anchorId, pdfPage: meta.pdfPage, charOffset: 0 };
  }

  function rectForLocation(anchorId, charOffset) {
    const block = anchorId ? document.getElementById(anchorId) : null;
    if (!block) return null;
    if (charOffset > 0) {
      const p = pointAtOffset(block, charOffset);
      if (p) {
        const r = document.createRange();
        r.setStart(p.node, p.offset);
        r.setEnd(p.node, Math.min(p.node.nodeValue.length, p.offset + 1));
        const rects = r.getClientRects();
        if (rects.length) return rects[0];
      }
    }
    const blockRects = block.getClientRects();
    return blockRects.length ? blockRects[0] : block.getBoundingClientRect();
  }

  function goToLocation(anchorId, charOffset) {
    const rect = rectForLocation(anchorId, charOffset || 0);
    if (!rect) return false;
    if (state.mode === 'paginated') {
      const rootLeft = root.getBoundingClientRect().left;
      const x = rect.left - rootLeft + 1;
      const target = Math.max(0, Math.min(state.totalPages - 1, Math.floor(x / pageWidth())));
      state.currentPage = target;
      applyTransform(false);
    } else {
      const padTop = 8;
      window.scrollTo(0, Math.max(0, window.scrollY + rect.top - padTop));
    }
    return true;
  }

  function progressRatio() {
    if (state.mode === 'paginated') {
      return state.totalPages <= 1 ? 0 : state.currentPage / (state.totalPages - 1);
    }
    const maxScroll = document.documentElement.scrollHeight - window.innerHeight;
    if (maxScroll <= 1) return 0;
    return Math.min(1, Math.max(0, window.scrollY / maxScroll));
  }

  function reportState() {
    if (!state.chapterReady) return;
    const loc = captureLocation();
    state.lastLocation = loc;
    const b = bridge();
    if (!b || !b.onViewportState) return;
    const ratio = progressRatio();
    const remainingWords = Math.max(0, Math.round(state.chapterWords * (1 - ratio)));
    b.onViewportState(state.currentPage, state.totalPages, ratio, loc.anchorId, loc.pdfPage, loc.charOffset, Math.max(1, Math.ceil(remainingWords / 210)));
  }

  function relayoutPreservingLocation() {
    const loc = state.lastLocation;
    computePagination();
    if (loc && loc.anchorId) goToLocation(loc.anchorId, loc.charOffset);
    reportState();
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
    if (animated) {
      setTimeout(reportState, 220);
    } else {
      reportState();
    }
    return true;
  }

  function jumpToProgress(ratio) {
    const clamped = Math.max(0, Math.min(1, ratio));
    if (state.mode === 'paginated') {
      goToPage(Math.round(clamped * Math.max(0, state.totalPages - 1)), false);
    } else {
      const maxScroll = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
      window.scrollTo(0, Math.round(clamped * maxScroll));
      setTimeout(reportState, 60);
    }
  }

  // ---------------------------------------------------------------------------
  // Highlights
  // ---------------------------------------------------------------------------

  function applyHighlights(highlights) {
    if (!Array.isArray(highlights)) return;
    unwrapAll('span[data-hl-id]');
    highlights.forEach(function (h) {
      const block = document.getElementById(h.paragraphId);
      if (!block) return;
      let start = typeof h.start === 'number' ? h.start : -1;
      let end = typeof h.end === 'number' ? h.end : -1;
      const text = block.textContent || '';
      if (start < 0 || end <= start || end > text.length) {
        if (!h.selectedText) return;
        start = text.indexOf(h.selectedText);
        if (start < 0) return;
        end = start + h.selectedText.length;
      }
      const cls = 'demic-hl-' + String(h.colorKey || 'ochre').toLowerCase();
      wrapOffsets(block, start, end, function () {
        const span = document.createElement('span');
        span.className = cls;
        span.setAttribute('data-hl-id', String(h.id));
        return span;
      });
    });
  }

  // ---------------------------------------------------------------------------
  // Search (block based, consistent with the Kotlin document index)
  // ---------------------------------------------------------------------------

  function clearSearch() {
    unwrapAll('mark.demic-search-hit');
    state.searchHits = [];
    state.searchIndex = -1;
    state.searchQuery = '';
  }

  function runSearch(query, focus) {
    clearSearch();
    const q = (query || '').trim().toLowerCase();
    state.searchQuery = q;
    if (q.length < 2) {
      if (bridge() && bridge().onSearchResults) bridge().onSearchResults(0, 0);
      return;
    }
    const blocks = topLevelBlocks();
    blocks.forEach(function (block) {
      const text = (block.textContent || '').toLowerCase();
      const ranges = [];
      let idx = text.indexOf(q);
      while (idx >= 0) {
        ranges.push([idx, idx + q.length]);
        idx = text.indexOf(q, idx + q.length);
      }
      for (let i = ranges.length - 1; i >= 0; i--) {
        const marks = wrapOffsets(block, ranges[i][0], ranges[i][1], function () {
          const mk = document.createElement('mark');
          mk.className = 'demic-search-hit';
          return mk;
        });
        if (marks.length) state.searchHits.push({ block: block, order: ranges[i][0], marks: marks });
      }
    });
    state.searchHits.sort(function (a, b) {
      if (a.block === b.block) return a.order - b.order;
      return a.block.compareDocumentPosition(b.block) & Node.DOCUMENT_POSITION_FOLLOWING ? -1 : 1;
    });
    if (!state.searchHits.length) {
      if (bridge() && bridge().onSearchResults) bridge().onSearchResults(0, 0);
      return;
    }
    if (focus === 'last') focusSearchHit(state.searchHits.length - 1);
    else if (focus === 'first') focusSearchHit(0);
    else if (bridge() && bridge().onSearchResults) bridge().onSearchResults(0, state.searchHits.length);
  }

  function focusSearchHit(idx) {
    if (!state.searchHits.length) return;
    state.searchHits.forEach(function (h) {
      h.marks.forEach(function (m) { m.classList.remove('demic-search-active'); });
    });
    state.searchIndex = Math.max(0, Math.min(state.searchHits.length - 1, idx));
    const hit = state.searchHits[state.searchIndex];
    hit.marks.forEach(function (m) { m.classList.add('demic-search-active'); });
    const first = hit.marks[0];
    if (state.mode === 'paginated') {
      const rootLeft = root.getBoundingClientRect().left;
      const x = first.getBoundingClientRect().left - rootLeft + 1;
      goToPage(Math.max(0, Math.min(state.totalPages - 1, Math.floor(x / pageWidth()))), false);
    } else {
      first.scrollIntoView({ behavior: 'auto', block: 'center' });
      setTimeout(reportState, 60);
    }
    if (bridge() && bridge().onSearchResults) bridge().onSearchResults(state.searchIndex + 1, state.searchHits.length);
  }

  function stepSearch(direction) {
    const next = state.searchIndex + direction;
    if (!state.searchHits.length || next < 0 || next >= state.searchHits.length) {
      if (bridge() && bridge().onSearchBoundary) bridge().onSearchBoundary(direction);
      return;
    }
    focusSearchHit(next);
  }

  // ---------------------------------------------------------------------------
  // Selection actions (triggered from the native text selection toolbar & auto dictionary)
  // ---------------------------------------------------------------------------

  function readCurrentSelection() {
    const sel = window.getSelection();
    if (!sel || sel.isCollapsed || sel.rangeCount === 0) return null;
    const range = sel.getRangeAt(0);
    const startEl = range.startContainer.nodeType === Node.TEXT_NODE ? range.startContainer.parentElement : range.startContainer;
    let block = startEl && startEl.closest ? startEl.closest('[data-anchor]') : null;
    if (!block || !root.contains(block)) return null;
    while (block.parentElement && block.parentElement.closest('[data-anchor]')) block = block.parentElement.closest('[data-anchor]');
    const meta = blockMeta(block);
    const blockText = block.textContent || '';
    let start = offsetWithinBlock(block, range.startContainer, range.startOffset);
    let end;
    if (block.contains(range.endContainer)) {
      end = offsetWithinBlock(block, range.endContainer, range.endOffset);
    } else {
      end = blockText.length;
    }
    while (start < end && /\s/.test(blockText.charAt(start))) start++;
    while (end > start && /\s/.test(blockText.charAt(end - 1))) end--;
    if (end <= start) return null;
    const text = blockText.substring(start, end);
    if (!text) return null;
    const rect = range.getBoundingClientRect();
    const vh = Math.max(1, window.innerHeight || 640);
    const topRatio = Math.max(0, Math.min(1, rect.top / vh));
    const bottomRatio = Math.max(0, Math.min(1, rect.bottom / vh));
    return {
      anchorId: meta.anchorId,
      pdfPage: meta.pdfPage,
      text: text,
      start: start,
      end: end,
      topRatio: topRatio,
      bottomRatio: bottomRatio
    };
  }

  function isSingleDictionaryTerm(text) {
    if (!text || text.length < 2 || text.length > 34) return false;
    if (/[.,;:?!()\n\r"\u201c\u201d\u00ab\u00bb[\]]/.test(text)) return false;
    const normalized = text.replace(/\s+/g, ' ').trim();
    const parts = normalized.split(' ');
    if (parts.length > 2) return false;
    if (parts.length === 2 && normalized.length > 22) return false;
    return /[a-zA-Z\u00C0-\u024F]/.test(normalized);
  }

  function scheduleAutoDictionaryCheck() {
    if (state.dictTimer) {
      clearTimeout(state.dictTimer);
      state.dictTimer = null;
    }
    if (!state.instantDictionary || !state.chapterReady) return;
    state.dictTimer = setTimeout(function () {
      state.dictTimer = null;
      if (state.isTouching || !state.instantDictionary || !state.chapterReady) return;
      const info = readCurrentSelection();
      const b = bridge();
      if (!info) {
        if (state.lastDictSignature) {
          state.lastDictSignature = '';
          if (b && b.onWordSelectionCleared) b.onWordSelectionCleared();
        }
        return;
      }
      if (!isSingleDictionaryTerm(info.text)) {
        if (state.lastDictSignature) {
          state.lastDictSignature = '';
          if (b && b.onWordSelectionCleared) b.onWordSelectionCleared();
        }
        return;
      }
      const sig = info.anchorId + ':' + info.start + ':' + info.end + ':' + info.text;
      if (sig === state.lastDictSignature) return;
      state.lastDictSignature = sig;
      if (b && b.onWordSelectedForDictionary) {
        b.onWordSelectedForDictionary(info.anchorId, info.pdfPage, info.text, info.start, info.end, info.topRatio, info.bottomRatio);
      }
    }, 240);
  }

  function captureSelection(kind) {
    const info = readCurrentSelection();
    if (!info) return false;
    const b = bridge();
    if (b && b.onSelectionAction) b.onSelectionAction(kind, info.anchorId, info.pdfPage, info.text, info.start, info.end);
    return true;
  }

  // ---------------------------------------------------------------------------
  // Preferences
  // ---------------------------------------------------------------------------

  function applyPrefsImmediate(prefs) {
    if (!prefs) return;
    document.body.setAttribute('data-theme', prefs.theme || 'cream');
    document.body.setAttribute('data-font', prefs.font || 'literata');
    document.body.setAttribute('data-mode', prefs.mode || 'paginated');
    document.body.setAttribute('data-harmonize', prefs.harmonizeFigures ? 'true' : 'false');
    state.mode = prefs.mode || 'paginated';
    state.instantDictionary = prefs.instantDictionary !== false;
    const s = document.documentElement.style;
    s.setProperty('--font-size', (prefs.fontSizeSp || 18) + 'px');
    s.setProperty('--line-height', String(prefs.lineHeight || 1.58));
    s.setProperty('--margin-x', (prefs.marginDp || 18) + 'px');
    s.setProperty('--text-align', prefs.justify ? 'justify' : 'left');
    s.setProperty('--hyphens', prefs.justify ? 'auto' : 'none');
  }

  // ---------------------------------------------------------------------------
  // Events
  // ---------------------------------------------------------------------------

  root.addEventListener('click', function (ev) {
    const cite = ev.target.closest('a.cite-link');
    if (cite) {
      ev.preventDefault();
      if (bridge() && bridge().onCitationTap) bridge().onCitationTap(cite.getAttribute('data-ref-ids') || '');
      return;
    }
    const assetRef = ev.target.closest('a.asset-ref');
    if (assetRef) {
      ev.preventDefault();
      if (bridge() && bridge().onAssetRefTap) bridge().onAssetRefTap(assetRef.getAttribute('data-asset-id') || '');
      return;
    }
    const zoomTarget = ev.target.closest('[data-zoom-src]');
    if (zoomTarget) {
      ev.preventDefault();
      if (bridge() && bridge().onAssetZoom) {
        bridge().onAssetZoom(zoomTarget.getAttribute('data-zoom-src') || '', zoomTarget.getAttribute('data-zoom-caption') || '');
      }
      return;
    }
    const anyLink = ev.target.closest('a');
    if (anyLink) ev.preventDefault();
  });

  function hasActiveSelection() {
    const sel = window.getSelection();
    return !!(sel && !sel.isCollapsed && sel.toString().trim().length > 0);
  }

  viewport.addEventListener('touchstart', function (ev) {
    state.isTouching = true;
    if (ev.touches.length === 2) {
      const dx = ev.touches[0].clientX - ev.touches[1].clientX;
      const dy = ev.touches[0].clientY - ev.touches[1].clientY;
      state.pinchStartDist = Math.hypot(dx, dy);
      state.pinchAccumDelta = 0;
      return;
    }
    if (ev.touches.length === 1) {
      state.touchStartX = ev.touches[0].clientX;
      state.touchStartY = ev.touches[0].clientY;
      state.touchStartTime = Date.now();
      state.touchTableWrap = ev.target && ev.target.closest ? ev.target.closest('.table-scroll-wrap') : null;
      state.touchTableStartScrollLeft = state.touchTableWrap ? state.touchTableWrap.scrollLeft : 0;
    }
  }, { passive: true });

  viewport.addEventListener('touchmove', function (ev) {
    if (ev.touches.length === 2 && state.pinchStartDist > 0) {
      const dx = ev.touches[0].clientX - ev.touches[1].clientX;
      const dy = ev.touches[0].clientY - ev.touches[1].clientY;
      const diff = Math.hypot(dx, dy) - state.pinchStartDist;
      if (Math.abs(diff - state.pinchAccumDelta) >= 28) {
        const step = diff > state.pinchAccumDelta ? 1 : -1;
        state.pinchAccumDelta = diff;
        if (bridge() && bridge().onPinchFontSize) bridge().onPinchFontSize(step);
      }
    }
  }, { passive: true });

  function didTableConsumeHorizontalSwipe(dx) {
    const wrap = state.touchTableWrap;
    if (!wrap) return false;
    const maxScroll = wrap.scrollWidth - wrap.clientWidth;
    if (maxScroll <= 4) return false;
    if (Math.abs(wrap.scrollLeft - state.touchTableStartScrollLeft) > 3) return true;
    if (dx < 0 && wrap.scrollLeft < maxScroll - 3) return true;
    if (dx > 0 && wrap.scrollLeft > 3) return true;
    return false;
  }

  viewport.addEventListener('touchend', function (ev) {
    if (ev.touches.length === 0) {
      state.isTouching = false;
      scheduleAutoDictionaryCheck();
    }
    if (state.pinchStartDist > 0 && ev.touches.length < 2) {
      state.pinchStartDist = 0;
      state.touchTableWrap = null;
      return;
    }
    if (ev.changedTouches.length !== 1) return;
    if (hasActiveSelection()) {
      state.touchTableWrap = null;
      return;
    }

    const t = ev.changedTouches[0];
    const dx = t.clientX - state.touchStartX;
    const dy = t.clientY - state.touchStartY;
    const dt = Date.now() - state.touchStartTime;
    const tableConsumed = didTableConsumeHorizontalSwipe(dx);
    state.touchTableWrap = null;

    if (state.mode === 'paginated' && !tableConsumed && Math.abs(dx) > 42 && Math.abs(dx) > Math.abs(dy) * 1.4 && dt < 650) {
      goToPage(state.currentPage + (dx < 0 ? 1 : -1), true);
      return;
    }
    if (ev.target.closest('a, button, img, [data-zoom-src]')) return;
    if (Math.abs(dx) < 12 && Math.abs(dy) < 12 && dt < 360) {
      const ratioX = t.clientX / pageWidth();
      if (state.mode === 'paginated' && ratioX < 0.22) {
        goToPage(state.currentPage - 1, true);
      } else if (state.mode === 'paginated' && ratioX > 0.72) {
        goToPage(state.currentPage + 1, true);
      } else if (bridge() && bridge().onToggleChrome) {
        bridge().onToggleChrome();
      }
    }
  }, { passive: true });

  viewport.addEventListener('touchcancel', function () {
    state.isTouching = false;
    state.touchTableWrap = null;
    scheduleAutoDictionaryCheck();
  }, { passive: true });

  document.addEventListener('selectionchange', function () {
    scheduleAutoDictionaryCheck();
  });

  let scrollTimer = null;
  window.addEventListener('scroll', function () {
    if (state.mode !== 'scroll') return;
    if (scrollTimer) clearTimeout(scrollTimer);
    scrollTimer = setTimeout(reportState, 140);
  }, { passive: true });

  let resizeTimer = null;
  window.addEventListener('resize', function () {
    if (resizeTimer) clearTimeout(resizeTimer);
    resizeTimer = setTimeout(function () {
      if (state.chapterReady) relayoutPreservingLocation();
    }, 90);
  });

  // ---------------------------------------------------------------------------
  // Public API invoked from Kotlin
  // ---------------------------------------------------------------------------

  window.DemicReader = {
    loadChapter: function (htmlFragment, chapterWords, initialProgress, initialAnchor, initialCharOffset, highlightsJson, prefsObj, searchQuery, searchFocus) {
      if (state.prefTimer) {
        clearTimeout(state.prefTimer);
        state.prefTimer = null;
      }
      state.loadGeneration += 1;
      const myGen = state.loadGeneration;
      state.chapterReady = false;
      state.currentPage = 0;
      state.lastLocation = null;
      if (prefsObj) applyPrefsImmediate(prefsObj);

      clearSearch();
      state.chapterWords = chapterWords || 0;
      root.innerHTML = htmlFragment || '';

      if (highlightsJson) {
        try { applyHighlights(JSON.parse(highlightsJson)); } catch (e) {}
      }

      root.querySelectorAll('img').forEach(function (img) {
        if (!img.complete) {
          img.addEventListener('load', function () {
            if (state.loadGeneration === myGen && state.chapterReady) relayoutPreservingLocation();
          });
        }
      });

      const finalize = function () {
        if (state.loadGeneration !== myGen) return;
        computePagination();
        if (!(initialAnchor && goToLocation(initialAnchor, initialCharOffset || 0))) {
          if (initialProgress > 0) {
            if (state.mode === 'paginated') {
              state.currentPage = Math.round(Math.min(1, initialProgress) * Math.max(0, state.totalPages - 1));
              applyTransform(false);
            } else {
              const maxScroll = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
              window.scrollTo(0, Math.round(Math.min(1, initialProgress) * maxScroll));
            }
          } else if (state.mode === 'scroll') {
            window.scrollTo(0, 0);
          }
        }
        state.chapterReady = true;
        if (searchQuery && searchQuery.trim().length >= 2) runSearch(searchQuery, searchFocus || 'none');
        reportState();
      };

      if (document.fonts && document.fonts.ready) {
        document.fonts.ready.then(function () { setTimeout(finalize, 30); });
      } else {
        setTimeout(finalize, 60);
      }
    },

    applyPreferences: function (prefs) {
      if (!prefs) return;
      const wasReady = state.chapterReady;
      if (wasReady) state.lastLocation = captureLocation();
      applyPrefsImmediate(prefs);
      if (!wasReady) return;
      if (state.prefTimer) clearTimeout(state.prefTimer);
      state.prefTimer = setTimeout(function () {
        state.prefTimer = null;
        if (state.chapterReady) relayoutPreservingLocation();
      }, 45);
    },

    nextPage: function () { return goToPage(state.currentPage + 1, true); },
    prevPage: function () { return goToPage(state.currentPage - 1, true); },
    jumpToAnchor: function (anchorId) {
      if (goToLocation(anchorId, 0)) {
        if (state.mode === 'scroll') setTimeout(reportState, 60); else reportState();
      }
    },
    jumpToProgress: jumpToProgress,
    applyHighlights: function (jsonStr) {
      try { applyHighlights(JSON.parse(jsonStr)); } catch (e) {}
    },
    search: runSearch,
    nextSearchHit: function () { stepSearch(1); },
    prevSearchHit: function () { stepSearch(-1); },
    focusSearchEdge: function (which) {
      if (!state.searchHits.length) return;
      focusSearchHit(which === 'last' ? state.searchHits.length - 1 : 0);
    },
    clearSearch: function () {
      clearSearch();
    },
    clearSelection: function () {
      state.lastDictSignature = '';
      try {
        const sel = window.getSelection();
        if (sel) sel.removeAllRanges();
      } catch (e) {}
    },
    captureSelection: captureSelection
  };
})();
