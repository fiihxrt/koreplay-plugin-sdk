(() => {
  'use strict';
  const root = document.getElementById('terminal');
  const term = new Terminal({
    fontFamily: 'monospace', fontSize: 14, cursorBlink: true, scrollback: 2000,
    theme: { background: '#101418', foreground: '#e0e6eb' },
    disableStdin: true, logLevel: 'off', linkHandler: { activate() {} }
  });
  const fit = new FitAddon.FitAddon();
  term.loadAddon(fit);
  term.open(root);
  const textarea = term.textarea;
  textarea.setAttribute('aria-label', 'SSH 终端输入');
  textarea.setAttribute('autocapitalize', 'off');
  textarea.setAttribute('autocomplete', 'off');
  textarea.setAttribute('autocorrect', 'off');
  textarea.setAttribute('enterkeyhint', 'enter');
  textarea.spellcheck = false;

  let port, ready = false, replay = false, foreground = true, lastSize = '';
  // Startup failures before port transfer are covered by the native watchdog.
  // Once connected, use an opaque error signal, including for async UI faults.
  function reportFailure() { if (port) port.postMessage('failed'); }
  window.addEventListener('error', reportFailure);
  window.addEventListener('unhandledrejection', reportFailure);
  const encoder = new TextEncoder();
  const outgoing = new Uint8Array(16384);
  let used = 0;
  function flushInput() {
    if (used) port.postMessage('input ' + btoa(String.fromCharCode(...outgoing.subarray(0, used))));
    used = 0;
  }
  function sendBytes(bytes) {
    if (!port || replay || term.options.disableStdin) return;
    for (let i = 0; i < bytes.length;) {
      const n = Math.min(bytes.length - i, outgoing.length - used);
      outgoing.set(bytes.subarray(i, i + n), used);
      used += n;
      i += n;
      if (used === outgoing.length) flushInput();
    }
    if (used) queueMicrotask(flushInput);
  }
  term.onData(data => {
    if (!port || replay || term.options.disableStdin) return;
    if (data.length === 1 && data.charCodeAt(0) < 128) {
      flushInput();
      port.postMessage('key ' + data.charCodeAt(0));
    } else {
      // VT reports from this xterm start with ESC. IME commits and pasted
      // text pass through unchanged and release a pending one-shot Ctrl.
      if (!data.startsWith('\x1b') || data.startsWith('\x1b[200~')) port.postMessage('typed');
      sendBytes(encoder.encode(data));
    }
  });
  term.onKey(({ key }) => { if (!replay && key.length > 1 && port) port.postMessage('typed'); });
  term.onBinary(data => sendBytes(Uint8Array.from(data, ch => ch.charCodeAt(0))));

  // Android's process-key (229) can precede a direct InputEvent or a full
  // composition. Use the committed text once. xterm owns composing text,
  // physical key events and paste encoding (including bracketed-paste mode).
  let composing = false, finishing = false, processKey = false, consumedEdit = false;
  root.addEventListener('compositionstart', () => { composing = true; }, true);
  root.addEventListener('compositionend', () => {
    composing = false;
    finishing = true;
    setTimeout(() => { finishing = false; }, 0);
  }, true);
  root.addEventListener('keydown', e => {
    processKey = e.keyCode === 229;
    if (processKey && !composing) e.stopImmediatePropagation();
  }, true);
  root.addEventListener('input', e => {
    if (consumedEdit) { e.stopImmediatePropagation(); return; }
    if (composing || e.isComposing || e.inputType !== 'insertText') return;
    if (finishing) { e.stopImmediatePropagation(); return; }
    if (e.data && (processKey || /[\r\n]/.test(e.data))) {
      e.stopImmediatePropagation();
      if (/[\r\n]/.test(e.data)) term.paste(e.data);
      else term.input(e.data);
      textarea.value = '';
    }
  }, true);
  root.addEventListener('paste', e => {
    if (!e.clipboardData) return;
    e.preventDefault();
    e.stopPropagation();
    term.paste(e.clipboardData.getData('text/plain'));
  }, true);
  root.addEventListener('beforeinput', e => {
    if (composing || finishing || e.isComposing) return;
    const keys = { deleteContentBackward: '\x7f', deleteContentForward: '\x1b[3~', insertLineBreak: '\r', insertParagraph: '\r' };
    const key = keys[e.inputType];
    // Chromium can split one multiline IME commit into several input events,
    // including an empty event for the newline. beforeinput still has it intact.
    const text = e.data ?? e.dataTransfer?.getData('text/plain');
    const paste = text && (e.inputType === 'insertFromPaste' || (e.inputType === 'insertText' && /[\r\n]/.test(text)));
    if (!key && !paste) return;
    if (e.cancelable) e.preventDefault();
    else {
      consumedEdit = true;
      setTimeout(() => { consumedEdit = false; if (!composing) textarea.value = ''; }, 0);
    }
    if (paste) term.paste(text);
    else term.input(key);
  }, true);
  let pendingFocus = false;
  function focusInput() {
    if (!ready || term.options.disableStdin) { pendingFocus = true; return; }
    pendingFocus = false;
    term.focus();
    if (document.activeElement === textarea) port.postMessage('ime');
  }
  root.addEventListener('click', focusInput);

  function measure(force) {
    if (!port || !foreground) return;
    const height = Math.min(document.documentElement.clientHeight, window.visualViewport?.height ?? innerHeight);
    if (height < 1 || !root.clientWidth) return;
    root.style.height = height + 'px';
    if (!fit.proposeDimensions()) return;
    fit.fit();
    const rect = root.querySelector('.xterm-screen').getBoundingClientRect();
    const w = Math.round(rect.width * devicePixelRatio), h = Math.round(rect.height * devicePixelRatio);
    if (!w || !h) return;
    const size = [term.cols, term.rows, w, h].join(' ');
    if (force || size !== lastSize) port.postMessage('size ' + size);
    lastSize = size;
    if (!ready) { ready = true; port.postMessage('ready'); }
  }
  let frame = 0;
  function scheduleFit() {
    if (!frame) frame = requestAnimationFrame(() => { frame = 0; measure(false); });
  }
  new ResizeObserver(scheduleFit).observe(document.documentElement);
  window.addEventListener('resize', scheduleFit);
  window.visualViewport?.addEventListener('resize', scheduleFit);
  document.fonts.ready.then(scheduleFit);

  // Copy plain text only on a native user request. Preserve soft-wrapped lines
  // and bound the native clipboard transaction, including for a huge selection.
  function copyScreen() {
    const limit = 128 * 1024;
    let text = term.getSelection();
    if (!text) {
      const buffer = term.buffer.active, parts = [];
      let length = 0, nextWrapped = false;
      for (let i = buffer.length - 1; i >= 0 && length <= limit; i--) {
        const line = buffer.getLine(i);
        const part = line.translateToString(!nextWrapped) + (nextWrapped || !parts.length ? '' : '\n');
        if (part || parts.length) { parts.push(part); length += part.length; }
        nextWrapped = line.isWrapped;
      }
      text = parts.reverse().join('');
    }
    const truncated = text.length > limit;
    port.postMessage((truncated ? 'copy-tail ' : 'copy ') + text.slice(-limit));
  }
  function clearScrollback() {
    if (term.buffer.active.type !== 'normal' || !term.buffer.active.baseY) return;
    term.clearSelection();
    // xterm 6.0.0 has no public history-only clear. Invoke its ED(3) handler
    // directly: inserting a CSI into the SSH stream can corrupt a split VT
    // sequence, and resizing the scrollback option also resets scroll margins.
    term._core._inputHandler.eraseInDisplay({ params: [3] });
    term.scrollToBottom();
    term.refresh(0, term.rows - 1);
  }

  function receive({ data }) {
    if (data.startsWith('live ') || data.startsWith('replay ')) {
      replay = data[0] === 'r';
      const raw = atob(data.slice(data.indexOf(' ') + 1));
      term.write(Uint8Array.from(raw, ch => ch.charCodeAt(0)), () => {
        flushInput();
        replay = false;
        port.postMessage('ack');
      });
    } else if (data === 'gap') {
      // CAN and RIS cancel an interrupted control string and reset VT state.
      term.write(encoder.encode('\x18\x1bc[部分终端输出因积压已省略]\r\n'));
    } else if (data === 'active' || data === 'readonly') {
      term.options.disableStdin = data !== 'active';
      if (pendingFocus && data === 'active') focusInput();
    } else if (data === 'focus') focusInput();
    else if (data === 'blur') { foreground = false; pendingFocus = false; term.blur(); }
    else if (data === 'measure') { foreground = true; measure(true); }
    else if (data === 'copy') copyScreen();
    else if (data === 'clear') clearScrollback();
    else if (/^arrow [ABCD]$/.test(data)) term.input((term.modes.applicationCursorKeysMode ? '\x1bO' : '\x1b[') + data[6]);
  }
  window.addEventListener('message', e => {
    if (port || e.data !== 'terminal-port' || e.ports.length !== 1) return;
    port = e.ports[0];
    port.onmessage = receive;
    measure(true);
  });
})();
