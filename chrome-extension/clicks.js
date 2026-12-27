if (!globalThis.redebugClickListenerInstalled) {
  globalThis.redebugClickListenerInstalled = true;
  addEventListener('click', event => {
    if (!event.isTrusted) return;
    const element = event.target instanceof Element ? event.target.closest('button,a,[role=button],input') : null;
    let components = [];
    if (event.target instanceof Element) {
      const receive = response => {
        try {
          const result = JSON.parse(response.detail);
          if (Array.isArray(result)) components = result.slice(0, 12)
            .filter(item => typeof item?.url === 'string' && /\.vue$/i.test(item.url))
            .map(item => ({url: item.url.slice(0, 512)}));
        } catch { /* The inspected page may not expose component metadata. */ }
      };
      event.target.addEventListener('redebug:vue-component-result', receive, {once: true});
      event.target.dispatchEvent(new CustomEvent('redebug:vue-component-request', {bubbles: true}));
      event.target.removeEventListener('redebug:vue-component-result', receive);
    }
    chrome.runtime.sendMessage({
      type: 'click', at: Date.now(), role: element ? element.tagName : 'PAGE', components
    }, () => { void chrome.runtime.lastError; });
  }, {capture: true, passive: true});
}

// Chromium's Navigation API covers pushState, replaceState and traversal
// without replacing application functions. Older pages use native events.
if (!globalThis.redebugRouteListenerInstalled) {
  globalThis.redebugRouteListenerInstalled = true;
  let last = location.href;
  const changed = event => {
    if (!event.isTrusted || location.href === last) return;
    last = location.href;
    chrome.runtime.sendMessage({type: 'route', at: Date.now(),
      kind: event.navigationType || event.type}, () => { void chrome.runtime.lastError; });
  };
  window.navigation?.addEventListener('currententrychange', changed);
  addEventListener('popstate', changed);
  addEventListener('hashchange', changed);
}

// Development applications can publish a minimal state checkpoint as JSON.
// Do not inspect arbitrary page objects, getters, component props or store contents.
if (!globalThis.redebugStateListenerInstalled) {
  globalThis.redebugStateListenerInstalled = true;
  let lastStateAt = -Infinity;
  addEventListener('redebug:state', event => {
    if (typeof event.detail !== 'string' || event.detail.length > 512) return;
    const at = Date.now();
    if (at - lastStateAt < 100) return;
    try {
      const input = JSON.parse(event.detail);
      const state = {};
      for (const key of ['loading', 'valid', 'dirty', 'submitting', 'disabled']) {
        if (typeof input?.[key] === 'boolean') state[key] = input[key];
      }
      if (!Object.keys(state).length) return;
      lastStateAt = at;
      chrome.runtime.sendMessage({type: 'state', at, state}, () => { void chrome.runtime.lastError; });
    } catch { /* No application data in error output. */ }
  });
}
