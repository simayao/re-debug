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
