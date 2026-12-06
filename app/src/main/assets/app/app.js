(() => {
  'use strict';

  const $ = (id) => document.getElementById(id);
  const state = {
    info: null,
    chapterIndex: 0,
    currentHref: '',
    editingHref: '',
    editor: null,
    editorBaseline: '',
    anchor: null,
    restoreAnchor: null,
    editorOpen: false,
    gesture: 'both',
    lastTwoTap: 0,
    gestureStart: null,
    searchCursor: null,
    readerScrollHandler: null,
    frameLoadToken: 0,
    lastBookTitle: ''
  };

  const preference = {
    fontSize: Number(localStorage.getItem('lumen-font-size') || 19),
    theme: localStorage.getItem('lumen-theme') || 'paper',
    width: localStorage.getItem('lumen-width') || 'normal',
    gesture: localStorage.getItem('lumen-gesture') || 'both'
  };

  const themes = {
    paper: { bg: '#f2eee5', ink: '#282a2c', muted: '#6e6e69', link: '#986344' },
    warm: { bg: '#eadcc3', ink: '#342d26', muted: '#766b5c', link: '#87583b' },
    night: { bg: '#272b33', ink: '#d9dce1', muted: '#a0a7b0', link: '#d8a47e' }
  };
  const widths = { narrow: '590px', normal: '740px', wide: '960px' };

  function toast(message) {
    const el = $('toast');
    el.textContent = message;
    el.classList.add('show');
    clearTimeout(toast.timer);
    toast.timer = setTimeout(() => el.classList.remove('show'), 2400);
  }

  function safeNativeDirty() {
    try { return !!Native.isBookDirty(); } catch (_) { return false; }
  }

  function editorDirty() {
    return !!state.editor && state.editor.getValue() !== state.editorBaseline;
  }

  function hasUnsavedChanges() {
    return editorDirty() || safeNativeDirty();
  }

  function refreshSaveState() {
    const changed = hasUnsavedChanges();
    $('save-btn').disabled = !changed;
    $('save-btn').setAttribute('aria-label', changed ? 'Save EPUB changes' : 'No changes to save');
    $('editor-status').textContent = editorDirty() ? 'Unsaved source edits' : (safeNativeDirty() ? 'EPUB has staged changes' : 'No unsaved edits');
    $('update-reader-btn').disabled = !editorDirty();
  }

  function appStart() {
    try {
      const raw = Native.getBookInfo();
      if (raw) {
        const info = JSON.parse(raw);
        if (info && info.chapters && info.chapters.length) onNativeBookReady(info);
      }
    } catch (_) { /* The first run has no open book. */ }
  }

  function onNativeBookReady(info) {
    $('workspace').classList.remove('loading-book');
    $('open-btn').disabled = false;
    $('edit-btn').disabled = false;
    $('open-first').disabled = false;
    $('open-first').innerHTML = '<span>＋</span> Open an EPUB';
    state.info = info;
    const oldTitle = localStorage.getItem('lumen-last-title') || '';
    const oldPath = localStorage.getItem('lumen-last-href') || '';
    if (oldTitle === info.title && oldPath) {
      const match = info.chapters.findIndex((c) => c.href === oldPath);
      if (match >= 0) state.chapterIndex = match;
      else state.chapterIndex = Math.min(Number(localStorage.getItem('lumen-last-index') || 0), info.chapters.length - 1);
    } else {
      state.chapterIndex = 0;
      localStorage.setItem('lumen-last-scroll', '0');
    }
    $('welcome').classList.add('hidden');
    $('reader-view').classList.remove('hidden');
    $('editor-view').classList.add('hidden');
    $('edit-btn').disabled = false;
    $('book-title').textContent = info.title || 'Untitled EPUB';
    $('book-subtitle').textContent = `${info.chapterCount || info.chapters.length} chapters · EPUB book`;
    $('book-details').innerHTML = `<div>${escapeHtml(info.title || 'Untitled EPUB')}</div><div>${info.chapters.length} chapters · ${info.editableFiles.length} editable XHTML/HTML files</div>`;
    localStorage.setItem('lumen-last-title', info.title || '');
    buildChapterMenu();
    populateFilePicker();
    setCurrentChapter(state.chapterIndex, true);
    refreshSaveState();
  }

  function onBookError(message) {
    $('chapter-loading').classList.add('hidden');
    $('workspace').classList.remove('loading-book');
    $('open-btn').disabled = false;
    $('edit-btn').disabled = !state.info;
    $('open-first').disabled = false;
    $('open-first').innerHTML = '<span>＋</span> Open an EPUB';
    toast(message || 'Could not open that EPUB.');
  }

  function showBookLoading() {
    $('workspace').classList.add('loading-book');
    $('open-btn').disabled = true;
    $('edit-btn').disabled = true;
    if (!$('welcome').classList.contains('hidden')) {
      $('open-first').disabled = true;
      $('open-first').innerHTML = '<span>…</span> Preparing EPUB';
    } else {
      $('chapter-loading').classList.remove('hidden');
    }
  }

  function openBookAction() {
    if (hasUnsavedChanges()) {
      toast('Save your changes before opening another book.');
      return;
    }
    Native.openBook();
  }

  function escapeHtml(value) {
    return String(value).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  }

  function bookUrl(href) {
    const encoded = String(href).split('/').map((part) => encodeURIComponent(part)).join('/');
    return `https://reader.local/book/${encoded}?r=${Date.now()}`;
  }

  function buildChapterMenu() {
    const menu = $('chapter-menu');
    menu.innerHTML = '';
    state.info.chapters.forEach((chapter, index) => {
      const button = document.createElement('button');
      button.className = 'chapter-option';
      button.textContent = `${String(index + 1).padStart(2, '0')}  ${chapter.title || `Chapter ${index + 1}`}`;
      button.addEventListener('click', () => {
        menu.classList.add('hidden');
        setCurrentChapter(index, true);
      });
      menu.appendChild(button);
    });
    updateChapterMenuActive();
  }

  function updateChapterMenuActive() {
    [...$('chapter-menu').children].forEach((node, index) => node.classList.toggle('active', index === state.chapterIndex));
  }

  function setCurrentChapter(index, resetScroll) {
    if (!state.info || !state.info.chapters.length) return;
    state.chapterIndex = Math.max(0, Math.min(index, state.info.chapters.length - 1));
    const chapter = state.info.chapters[state.chapterIndex];
    state.currentHref = chapter.href;
    $('chapter-label').textContent = chapter.title || `Chapter ${state.chapterIndex + 1}`;
    $('progress-chapter').textContent = `Chapter ${state.chapterIndex + 1} of ${state.info.chapters.length}`;
    $('prev-chapter').disabled = state.chapterIndex === 0;
    $('next-chapter').disabled = state.chapterIndex === state.info.chapters.length - 1;
    updateChapterMenuActive();
    localStorage.setItem('lumen-last-title', state.info.title || '');
    localStorage.setItem('lumen-last-href', state.currentHref);
    localStorage.setItem('lumen-last-index', String(state.chapterIndex));
    $('chapter-loading').classList.remove('hidden');
    state.restoreAnchor = resetScroll ? null : state.restoreAnchor;
    if (resetScroll) localStorage.setItem('lumen-last-scroll', '0');
    $('chapter-frame').src = bookUrl(chapter.href);
    updateProgress(0);
  }

  function injectReaderStyle(doc) {
    const palette = themes[preference.theme] || themes.paper;
    const maxWidth = widths[preference.width] || widths.normal;
    const styleText = `
      html, body { background: ${palette.bg} !important; color: ${palette.ink} !important; }
      body { box-sizing: border-box !important; width: auto !important; max-width: ${maxWidth} !important; min-height: 100vh !important;
        margin: 0 auto !important; padding: 34px clamp(24px, 7vw, 74px) 58px !important;
        background: ${palette.bg} !important; color: ${palette.ink} !important;
        font-family: Georgia, "Iowan Old Style", "Times New Roman", serif !important;
        font-size: ${preference.fontSize}px !important; line-height: 1.82 !important; }
      body, body * { box-sizing: border-box; }
      p { margin: 0 0 1.16em !important; text-align: justify; }
      h1, h2, h3, h4 { font-family: Georgia, "Times New Roman", serif !important; color: ${palette.ink} !important; line-height: 1.28 !important; margin: 1.6em 0 .8em !important; }
      h1 { font-size: 1.65em !important; } h2 { font-size: 1.38em !important; } h3 { font-size: 1.15em !important; }
      img, svg, video, audio { max-width: 100% !important; height: auto !important; }
      pre, code { white-space: pre-wrap; overflow-wrap: anywhere; }
      blockquote { margin: 1.2em 0 !important; padding-left: 1em; border-left: 2px solid ${palette.link}; opacity: .9; }
      a { color: ${palette.link} !important; text-decoration-thickness: 1px; }
      table { max-width: 100% !important; }
      hr { border: 0; border-top: 1px solid ${palette.muted}; opacity: .35; }
      ::selection { background: rgba(190,130,92,.25); }
      @media (max-width: 480px) { body { padding: 24px 23px 48px !important; line-height: 1.76 !important; } }
    `;
    const style = doc.createElementNS('http://www.w3.org/1999/xhtml', 'style');
    style.setAttribute('id', 'lumen-reader-style');
    style.textContent = styleText;
    const head = doc.head || doc.getElementsByTagName('head')[0] || doc.documentElement;
    const previous = doc.getElementById('lumen-reader-style');
    if (previous) previous.remove();
    head.appendChild(style);
  }

  function onChapterLoaded() {
    const frame = $('chapter-frame');
    let doc;
    try { doc = frame.contentDocument; } catch (_) { doc = null; }
    if (!doc) {
      $('chapter-loading').classList.add('hidden');
      return;
    }
    try {
      injectReaderStyle(doc);
      bindGestureEvents(doc);
      installChapterLinks(doc);
      if (state.readerScrollHandler) {
        try { frame.contentWindow.removeEventListener('scroll', state.readerScrollHandler); } catch (_) { }
      }
      state.readerScrollHandler = () => updateProgress(frame.contentWindow.scrollY || 0);
      frame.contentWindow.addEventListener('scroll', state.readerScrollHandler, { passive: true });
      const restore = state.restoreAnchor;
      state.restoreAnchor = null;
      if (restore) {
        requestAnimationFrame(() => restoreReadingAnchor(restore));
      } else {
        const saved = Number(localStorage.getItem('lumen-last-scroll') || 0);
        if (saved > 0) frame.contentWindow.scrollTo(0, saved);
        else frame.contentWindow.scrollTo(0, 0);
      }
      $('chapter-loading').classList.add('hidden');
      $('chapter-frame').focus({ preventScroll: true });
      setTimeout(() => updateProgress(frame.contentWindow.scrollY || 0), 70);
    } catch (error) {
      $('chapter-loading').classList.add('hidden');
      toast('This chapter could not be styled; its original layout is still available.');
    }
  }

  function installChapterLinks(doc) {
    doc.addEventListener('click', (event) => {
      const link = event.target && event.target.closest ? event.target.closest('a[href]') : null;
      if (!link) return;
      const raw = link.getAttribute('href') || '';
      if (!raw || raw.startsWith('#') || /^https?:|^mailto:/i.test(raw)) return;
      try {
        const u = new URL(raw, doc.location.href);
        const relative = decodeURIComponent(u.pathname.replace(/^\/book\//, ''));
        const next = state.info.chapters.findIndex((chapter) => chapter.href === relative);
        if (next >= 0) {
          event.preventDefault();
          setCurrentChapter(next, true);
        }
      } catch (_) { }
    }, true);
  }

  function updateProgress(scrollY) {
    const frame = $('chapter-frame');
    let max = 0;
    try { max = frame.contentDocument.documentElement.scrollHeight - frame.contentWindow.innerHeight; } catch (_) { }
    const ratio = max > 0 ? Math.max(0, Math.min(1, scrollY / max)) : 0;
    const overall = ((state.chapterIndex + ratio) / (state.info ? state.info.chapters.length : 1)) * 100;
    $('progress-fill').style.width = `${overall}%`;
    $('progress-percent').textContent = `${Math.round(overall)}%`;
    localStorage.setItem('lumen-last-scroll', String(Math.max(0, scrollY)));
  }

  function buildSelector(element, body) {
    const pieces = [];
    let node = element;
    while (node && node !== body && node.nodeType === 1) {
      const tag = node.tagName.toLowerCase();
      let index = 1;
      let sibling = node.previousElementSibling;
      while (sibling) {
        if (sibling.tagName.toLowerCase() === tag) index++;
        sibling = sibling.previousElementSibling;
      }
      pieces.unshift(`${tag}:nth-of-type(${index})`);
      node = node.parentElement;
    }
    return pieces.length ? `body > ${pieces.join(' > ')}` : 'body';
  }

  function captureReadingAnchor() {
    const frame = $('chapter-frame');
    try {
      const win = frame.contentWindow;
      const doc = frame.contentDocument;
      const x = Math.max(1, Math.floor(win.innerWidth * .5));
      const y = Math.max(1, Math.floor(win.innerHeight * .34));
      let node = doc.elementFromPoint(x, y) || doc.body;
      if (node && node.nodeType !== 1) node = node.parentElement;
      const anchor = node && node.closest ? (node.closest('p,h1,h2,h3,h4,li,blockquote,td') || node) : doc.body;
      const rect = anchor.getBoundingClientRect();
      const text = (anchor.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 96);
      const tag = (anchor.tagName || 'body').toLowerCase();
      let tagIndex = 1;
      let sib = anchor.previousElementSibling;
      while (sib) { if (sib.tagName.toLowerCase() === tag) tagIndex++; sib = sib.previousElementSibling; }
      return { selector: buildSelector(anchor, doc.body), offset: rect.top, scrollY: win.scrollY || 0, text, tag, tagIndex };
    } catch (_) {
      return { selector: 'body', offset: 0, scrollY: 0, text: '', tag: 'body', tagIndex: 1 };
    }
  }

  function restoreReadingAnchor(anchor) {
    try {
      const frame = $('chapter-frame');
      const doc = frame.contentDocument;
      const win = frame.contentWindow;
      let target = null;
      if (anchor.selector) target = doc.querySelector(anchor.selector);
      if (!target && anchor.text) {
        const nodes = doc.querySelectorAll('p,h1,h2,h3,h4,li,blockquote,td');
        target = [...nodes].find((el) => (el.textContent || '').replace(/\s+/g, ' ').trim().includes(anchor.text.slice(0, Math.min(anchor.text.length, 36)))) || null;
      }
      if (target) {
        const rect = target.getBoundingClientRect();
        win.scrollTo(0, Math.max(0, win.scrollY + rect.top - (Number(anchor.offset) || 0)));
      } else {
        win.scrollTo(0, Number(anchor.scrollY) || 0);
      }
      setTimeout(() => updateProgress(win.scrollY || 0), 60);
    } catch (_) { }
  }

  function populateFilePicker() {
    const select = $('source-file-select');
    select.innerHTML = '';
    (state.info.editableFiles || []).forEach((path) => {
      const option = document.createElement('option');
      option.value = path;
      option.textContent = path;
      select.appendChild(option);
    });
  }

  function initEditor() {
    if (state.editor) return;
    state.editor = CodeMirror.fromTextArea($('source-editor'), {
      mode: 'htmlmixed',
      theme: 'dracula',
      lineNumbers: true,
      lineWrapping: true,
      indentUnit: 2,
      tabSize: 2,
      indentWithTabs: false,
      matchBrackets: true,
      autoCloseBrackets: true,
      autoCloseTags: { whenClosing: true, whenOpening: true, indentTags: ['html', 'head', 'body'] },
      styleActiveLine: true,
      viewportMargin: 30,
      extraKeys: {
        'Tab': (cm) => cm.somethingSelected() ? cm.indentSelection('add') : cm.replaceSelection('  ', 'end'),
        'Ctrl-F': () => $('find-input').focus(),
        'Cmd-F': () => $('find-input').focus(),
        'Ctrl-S': () => updateReaderAndReturn(),
        'Cmd-S': () => updateReaderAndReturn()
      }
    });
    state.editor.on('change', () => {
      refreshSaveState();
      updateUndoRedo();
    });
  }

  function updateUndoRedo() {
    if (!state.editor) return;
    const history = state.editor.historySize();
    $('undo-btn').disabled = history.undo === 0;
    $('redo-btn').disabled = history.redo === 0;
  }

  function openEditor() {
    if (!state.info) return toast('Open an EPUB first.');
    state.anchor = captureReadingAnchor();
    state.editingHref = state.currentHref;
    initEditor();
    $('source-file-select').value = state.editingHref;
    loadEditorFile(state.editingHref, true);
    state.editorOpen = true;
    Native.setEditorOpen(true);
    $('reader-view').classList.add('hidden');
    $('editor-view').classList.remove('hidden');
    $('edit-btn').classList.add('active');
    state.editor.refresh();
    refreshSaveState();
  }

  function editorModeFor(href) {
    const lower = String(href).toLowerCase();
    if (lower.endsWith('.css')) return 'css';
    if (lower.endsWith('.js') || lower.endsWith('.json')) return 'javascript';
    if (lower.endsWith('.xhtml') || lower.endsWith('.html') || lower.endsWith('.htm')) return 'htmlmixed';
    if (lower.endsWith('.xml') || lower.endsWith('.opf') || lower.endsWith('.ncx') || lower.endsWith('.svg')) return 'xml';
    return 'text/plain';
  }

  function loadEditorFile(href, jumpToAnchor) {
    const text = Native.getChapterText(href);
    if (text.startsWith('<!-- Unable to load this file:')) {
      toast('This XHTML source could not be opened.');
      return;
    }
    state.editingHref = href;
    state.editor.setValue(text);
    state.editor.clearHistory();
    state.editorBaseline = text;
    $('editor-file-name').textContent = href.split('/').pop() || href;
    state.editor.setOption('mode', editorModeFor(href));
    $('source-file-select').value = href;
    if (jumpToAnchor && href === state.currentHref && state.anchor) jumpEditorToAnchor(state.anchor, text);
    else {
      state.editor.setCursor({ line: 0, ch: 0 });
      state.editor.scrollTo(0, 0);
    }
    state.editor.focus();
    updateUndoRedo();
    refreshSaveState();
  }

  function jumpEditorToAnchor(anchor, source) {
    let offset = -1;
    if (anchor.text) offset = source.indexOf(anchor.text);
    if (offset < 0 && anchor.tag && anchor.tag !== 'body') {
      const re = new RegExp(`<${anchor.tag}(?:\\s|>)`, 'ig');
      let match;
      let count = 0;
      while ((match = re.exec(source))) {
        count++;
        if (count === (anchor.tagIndex || 1)) { offset = match.index; break; }
      }
    }
    if (offset >= 0) {
      const pos = state.editor.doc().posFromIndex(offset);
      state.editor.setCursor(pos);
      state.editor.scrollIntoView({ line: pos.line, ch: pos.ch }, 100);
      state.editor.addLineClass(pos.line, 'background', 'CodeMirror-activeline-background');
      clearTimeout(jumpEditorToAnchor.timer);
      jumpEditorToAnchor.timer = setTimeout(() => state.editor && state.editor.removeLineClass(pos.line, 'background', 'CodeMirror-activeline-background'), 1200);
    }
  }

  function stageEditorChanges() {
    if (!state.editor || !editorDirty()) return true;
    const value = state.editor.getValue();
    const ok = Native.stageChapter(state.editingHref, value);
    if (ok) {
      state.editorBaseline = value;
      refreshSaveState();
      return true;
    }
    return false;
  }

  function updateReaderAndReturn() {
    if (!state.editorOpen) return;
    const changed = editorDirty();
    if (changed && !stageEditorChanges()) return;
    const shouldReload = changed;
    const restore = state.anchor || captureReadingAnchor();
    state.editorOpen = false;
    Native.setEditorOpen(false);
    $('editor-view').classList.add('hidden');
    $('reader-view').classList.remove('hidden');
    $('edit-btn').classList.remove('active');
    if (shouldReload) {
      state.restoreAnchor = restore;
      $('chapter-loading').classList.remove('hidden');
      $('chapter-frame').src = bookUrl(state.currentHref);
    } else if (restore) {
      requestAnimationFrame(() => restoreReadingAnchor(restore));
    }
    refreshSaveState();
  }

  function showSaveSheet() {
    if (!hasUnsavedChanges()) return;
    $('save-backdrop').classList.remove('hidden');
    $('save-sheet').classList.remove('hidden');
  }

  function hideSaveSheet() {
    $('save-backdrop').classList.add('hidden');
    $('save-sheet').classList.add('hidden');
  }

  function currentEditorPayload() {
    if (state.editorOpen && state.editor) return { href: state.editingHref, content: state.editor.getValue() };
    return { href: '', content: '' };
  }

  function saveOverwrite() {
    hideSaveSheet();
    const payload = currentEditorPayload();
    const ok = Native.saveOverwrite(payload.href, payload.content);
    if (ok) {
      if (state.editorOpen && state.editor) state.editorBaseline = state.editor.getValue();
      refreshSaveState();
      toast('Your EPUB has been saved.');
    } else {
      refreshSaveState();
    }
  }

  function saveAs() {
    hideSaveSheet();
    const payload = currentEditorPayload();
    const ok = Native.saveAs(payload.href, payload.content);
    if (ok) state.pendingSaveAs = payload.content;
    refreshSaveState();
  }

  function onSaveResult(success, message) {
    if (success && state.editorOpen && state.editor) state.editorBaseline = state.editor.getValue();
    if (success) toast(message || 'Saved.');
    else if (message && message !== 'Save As cancelled') toast(message);
    refreshSaveState();
  }

  function openSettings() {
    $('settings-backdrop').classList.remove('hidden');
    $('settings-panel').classList.remove('hidden');
  }
  function closeSettings() {
    $('settings-backdrop').classList.add('hidden');
    $('settings-panel').classList.add('hidden');
  }

  function applyPreferences() {
    $('font-size').value = preference.fontSize;
    $('font-size-value').textContent = `${preference.fontSize} px`;
    $('gesture-setting').value = preference.gesture;
    document.querySelectorAll('.theme-choice').forEach((el) => el.classList.toggle('active', el.dataset.theme === preference.theme));
    document.querySelectorAll('#width-setting button').forEach((el) => el.classList.toggle('active', el.dataset.width === preference.width));
    try {
      if ($('chapter-frame').contentDocument) injectReaderStyle($('chapter-frame').contentDocument);
    } catch (_) { }
  }

  function onFontSizeChanged(value) {
    preference.fontSize = Number(value);
    localStorage.setItem('lumen-font-size', String(preference.fontSize));
    $('font-size-value').textContent = `${preference.fontSize} px`;
    applyPreferences();
  }

  function setTheme(value) {
    preference.theme = value;
    localStorage.setItem('lumen-theme', value);
    applyPreferences();
  }

  function setWidth(value) {
    preference.width = value;
    localStorage.setItem('lumen-width', value);
    applyPreferences();
  }

  function setGesture(value) {
    preference.gesture = value;
    state.gesture = value;
    localStorage.setItem('lumen-gesture', value);
    $('gesture-setting').value = value;
  }

  function gesturesAllowed() {
    return state.gesture !== 'off';
  }

  function runConfiguredGesture(kind, dx, duration) {
    if (!gesturesAllowed()) return;
    if (kind === 'swipe') {
      if (state.gesture === 'swipe' || state.gesture === 'both') {
        if (dx < -65 && duration < 650) toggleReaderEditor();
      }
    } else if (kind === 'double') {
      if (state.gesture === 'double' || state.gesture === 'both') toggleReaderEditor();
    }
  }

  function bindGestureEvents(target) {
    if (!target || target.__lumenGestures) return;
    target.__lumenGestures = true;
    target.addEventListener('touchstart', (event) => {
      if (event.touches && event.touches.length === 2) {
        const a = event.touches[0], b = event.touches[1];
        state.gestureStart = { x: (a.clientX + b.clientX) / 2, y: (a.clientY + b.clientY) / 2, time: Date.now() };
      }
    }, { passive: true });
    target.addEventListener('touchend', (event) => {
      const start = state.gestureStart;
      if (!start) return;
      start.ends = start.ends || [];
      const changed = event.changedTouches || [];
      for (let i = 0; i < changed.length; i++) start.ends.push({ x: changed[i].clientX, y: changed[i].clientY });
      if (event.touches && event.touches.length > 0) return;
      state.gestureStart = null;
      const end = start.ends;
      if (!end.length) return;
      let x = 0, y = 0;
      for (let i = 0; i < end.length; i++) { x += end[i].x; y += end[i].y; }
      x /= end.length; y /= end.length;
      const dx = x - start.x;
      const dy = y - start.y;
      const duration = Date.now() - start.time;
      if (Math.abs(dx) > 65 && Math.abs(dx) > Math.abs(dy) * 1.15) {
        runConfiguredGesture('swipe', dx, duration);
      } else if (Math.abs(dx) < 24 && Math.abs(dy) < 24 && duration < 300) {
        const now = Date.now();
        if (now - state.lastTwoTap < 430) {
          state.lastTwoTap = 0;
          runConfiguredGesture('double', 0, duration);
        } else {
          state.lastTwoTap = now;
        }
      }
    }, { passive: true });
    target.addEventListener('touchcancel', () => { state.gestureStart = null; }, { passive: true });
  }

  function toggleReaderEditor() {
    if (state.editorOpen) updateReaderAndReturn();
    else openEditor();
  }

  function findInEditor() {
    if (!state.editor) return;
    const query = $('find-input').value;
    if (!query) return;
    if (!state.searchCursor || state.searchQuery !== query) {
      state.searchQuery = query;
      state.searchCursor = state.editor.getSearchCursor(query, state.editor.getCursor());
    }
    if (!state.searchCursor.findNext()) {
      state.searchCursor = state.editor.getSearchCursor(query, { line: 0, ch: 0 });
      if (!state.searchCursor.findNext()) return toast('No match found.');
    }
    state.editor.setSelection(state.searchCursor.from(), state.searchCursor.to());
    state.editor.scrollIntoView({ from: state.searchCursor.from(), to: state.searchCursor.to() }, 90);
  }

  function handleAndroidBack() {
    if (state.editorOpen) { updateReaderAndReturn(); return false; }
    if (!$('settings-panel').classList.contains('hidden')) { closeSettings(); return false; }
    if (!$('save-sheet').classList.contains('hidden')) { hideSaveSheet(); return false; }
    if (!$('chapter-menu').classList.contains('hidden')) { $('chapter-menu').classList.add('hidden'); return false; }
    return true;
  }

  // UI events
  $('open-first').addEventListener('click', openBookAction);
  $('open-btn').addEventListener('click', openBookAction);
  $('edit-btn').addEventListener('click', toggleReaderEditor);
  $('save-btn').addEventListener('click', showSaveSheet);
  $('settings-btn').addEventListener('click', openSettings);
  $('settings-close').addEventListener('click', closeSettings);
  $('settings-backdrop').addEventListener('click', closeSettings);
  $('save-backdrop').addEventListener('click', hideSaveSheet);
  $('save-cancel').addEventListener('click', hideSaveSheet);
  $('overwrite-btn').addEventListener('click', saveOverwrite);
  $('saveas-btn').addEventListener('click', saveAs);
  $('chapter-menu-btn').addEventListener('click', () => $('chapter-menu').classList.toggle('hidden'));
  $('prev-chapter').addEventListener('click', () => setCurrentChapter(state.chapterIndex - 1, true));
  $('next-chapter').addEventListener('click', () => setCurrentChapter(state.chapterIndex + 1, true));
  $('chapter-frame').addEventListener('load', onChapterLoaded);
  $('update-reader-btn').addEventListener('click', updateReaderAndReturn);
  $('undo-btn').addEventListener('click', () => state.editor && state.editor.undo());
  $('redo-btn').addEventListener('click', () => state.editor && state.editor.redo());
  $('find-btn').addEventListener('click', findInEditor);
  $('find-input').addEventListener('keydown', (event) => { if (event.key === 'Enter') findInEditor(); });
  $('source-file-select').addEventListener('change', () => {
    const next = $('source-file-select').value;
    if (!next || next === state.editingHref) return;
    if (!stageEditorChanges()) return;
    loadEditorFile(next, next === state.currentHref);
  });
  $('font-size').addEventListener('input', (event) => onFontSizeChanged(event.target.value));
  $('gesture-setting').addEventListener('change', (event) => setGesture(event.target.value));
  document.querySelectorAll('.theme-choice').forEach((el) => el.addEventListener('click', () => setTheme(el.dataset.theme)));
  document.querySelectorAll('#width-setting button').forEach((el) => el.addEventListener('click', () => setWidth(el.dataset.width)));
  document.addEventListener('click', (event) => {
    if (!$('chapter-menu').contains(event.target) && event.target !== $('chapter-menu-btn')) $('chapter-menu').classList.add('hidden');
  });
  window.addEventListener('resize', () => { if (state.editor) state.editor.refresh(); });
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'visible' && state.editor) state.editor.refresh(); });
  window.addEventListener('beforeunload', () => {
    try { if (state.info && !state.editorOpen) localStorage.setItem('lumen-last-href', state.currentHref); } catch (_) { }
  });

  // Public methods invoked by the Android host.
  window.appStart = appStart;
  window.onNativeBookReady = onNativeBookReady;
  window.onBookError = onBookError;
  window.onSaveResult = onSaveResult;
  window.showBookLoading = showBookLoading;
  window.handleAndroidBack = handleAndroidBack;
  window.isEditorOpen = () => state.editorOpen;

  state.gesture = preference.gesture;
  bindGestureEvents(document);
  applyPreferences();
})();
