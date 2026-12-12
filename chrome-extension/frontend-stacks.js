// This function is serialized into the authorized page's main frame.
function frontendStackProbe(origin, session, action) {
  if (location.origin !== origin || window !== window.top) return null;
  const key = '__redebugFrontendStackProbe';
  const current = window[key];
  if (action === 'stop') return current?.session === session ? current.stop() : null;
  if (current?.session === session) return current.drain();

  current?.stop();
  const pageFetch = window.fetch;
  const xhr = window.XMLHttpRequest?.prototype;
  const pageOpen = xhr?.open;
  const pageSend = xhr?.send;
  const targets = new WeakMap();
  const requestUrl = typeof Request === 'function'
    ? Object.getOwnPropertyDescriptor(Request.prototype, 'url')?.get : undefined;
  const captureStack = Error.captureStackTrace;
  const now = Date.now;
  const setTimer = window.setTimeout.bind(window);
  const clearTimer = window.clearTimeout.bind(window);
  let calls = [];
  let dropped = 0;
  let ended = false;
  let timer;

  function target(raw) {
    if (typeof raw !== 'string') return '';
    const url = new URL(raw, document.baseURI);
    return /^https?:$/.test(url.protocol) ? url.origin + url.pathname.slice(0, 384) : '';
  }

  function locationOnly(raw) {
    const url = new URL(raw);
    if (/^https?:$/.test(url.protocol)) return url.origin + url.pathname.slice(0, 384);
    if (/^(webpack|vite):$/.test(url.protocol)) return raw.split(/[?#]/, 1)[0].slice(0, 384);
    return '';
  }

  function capture(wrapper, transport, request) {
    if (ended) return;
    if (calls.length >= 128) {
      dropped++;
      return;
    }
    const error = {};
    captureStack(error, wrapper);
    const stackText = error.stack;
    if (typeof stackText !== 'string') return;
    const stack = [];
    for (const row of stackText.slice(0, 12000).split('\n').slice(1)) {
      const line = row.trim();
      if (!line.startsWith('at ')) continue;
      const frame = line.slice(3);
      const named = /^(.*?) \((.+)\)$/.exec(frame);
      const source = /^((?:https?|webpack|vite):\/\/.+):(\d+):(\d+)$/.exec(named ? named[2] : frame.replace(/^async /, ''));
      if (!source) continue;
      const url = locationOnly(source[1]);
      if (!url) continue;
      stack.push({functionName: (named?.[1] || '').slice(0, 120), url,
        line: Number(source[2]) - 1, column: Number(source[3]) - 1,
        async: frame.startsWith('async ')});
      if (stack.length === 10) break;
    }
    if (stack.length) calls.push({at: now(), transport, url: request?.url || '', method: request?.method || '', stack});
  }

  function redebugFetch(...args) {
    const result = Reflect.apply(pageFetch, this, args);
    if (ended) return result;
    try {
      let raw = args[0];
      if (typeof raw === 'object' && requestUrl) {
        try { raw = Reflect.apply(requestUrl, raw, []); }
        catch { raw = undefined; }
      }
      capture(redebugFetch, 'fetch', {url: target(raw)});
    } catch { /* Diagnostics must preserve the native return value. */ }
    return result;
  }

  function redebugOpen(...args) {
    const result = Reflect.apply(pageOpen, this, args);
    try {
      targets.delete(this);
      if (!ended) targets.set(this, {method: typeof args[0] === 'string' ? args[0].slice(0, 32) : '', url: target(args[1])});
    } catch { /* Diagnostics must preserve the native return value. */ }
    return result;
  }

  function redebugSend(...args) {
    const result = Reflect.apply(pageSend, this, args);
    if (ended) return result;
    try {
      capture(redebugSend, 'xhr', targets.get(this));
    } catch { /* Diagnostics must preserve the native return value. */ }
    return result;
  }

  function take() {
    const batch = {calls, dropped};
    calls = [];
    dropped = 0;
    return batch;
  }

  function stop() {
    ended = true;
    clearTimer(timer);
    if (window.fetch === redebugFetch) window.fetch = pageFetch;
    if (xhr?.open === redebugOpen) xhr.open = pageOpen;
    if (xhr?.send === redebugSend) xhr.send = pageSend;
    if (window[key] === probe) delete window[key];
    return take();
  }

  function drain() {
    clearTimer(timer);
    timer = setTimer(stop, 15000);
    return take();
  }

  const probe = {session, drain, stop};
  window[key] = probe;
  try {
    if (typeof pageFetch === 'function') window.fetch = redebugFetch;
    if (typeof pageOpen === 'function' && typeof pageSend === 'function') {
      xhr.open = redebugOpen;
      xhr.send = redebugSend;
    }
    return drain();
  } catch {
    stop();
    return null;
  }
}
