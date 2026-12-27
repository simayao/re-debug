const tabId = chrome.devtools.inspectedWindow.tabId;
const CONNECTION_KEY = 'redebug.connection';
let scenario, active = false, panel, uploading = false;
let revision = 0, acknowledged = 0;
let inspectedUrl = '';
let authorizedPattern;
let probeOrigin = '', probeRead, waitingForReload = false, stopping = false;
function updateInspectedUrl() {
  chrome.runtime.sendMessage({type: 'inspected-tab', tabId}, tab => {
    if (!chrome.runtime.lastError && !inspectedUrl) inspectedUrl = tab?.url || '';
  });
}
updateInspectedUrl();

function safeUrl(raw) {
  try {
    const url = new URL(raw);
    return /^https?:$/.test(url.protocol) ? url.origin + url.pathname.slice(0, 512) : url.protocol;
  } catch {
    return '';
  }
}

function stackUrl(raw) {
  return /^(webpack|vite):\/\//.test(raw)
    ? raw.split(/[?#]/, 1)[0].slice(0, 384) : safeUrl(raw).slice(0, 384);
}

function stackFrame(url, functionName, line, column, async) {
  return {
    url: typeof url === 'string' ? stackUrl(url) : '',
    functionName: typeof functionName === 'string' ? functionName.slice(0, 120) : '',
    line: Number.isSafeInteger(line) && line >= 0 ? line : null,
    column: Number.isSafeInteger(column) && column >= 0 ? column : null,
    async: async === true
  };
}

function probeExpression(action) {
  return '(' + frontendStackProbe.toString() + ')('
    + [probeOrigin, scenario.id, action].map(value => JSON.stringify(value)).join(',') + ')';
}

function readProbe(action = 'read') {
  if (!probeOrigin || waitingForReload) return Promise.resolve();
  if (probeRead) return action === 'stop' ? probeRead.then(() => readProbe('stop')) : probeRead;
  const recording = scenario;
  const expression = probeExpression(action);
  probeRead = new Promise(resolve => {
    chrome.devtools.inspectedWindow.eval(expression, (batch, error) => {
      try {
        if (error || scenario !== recording || !active || !Array.isArray(batch?.calls)) return;
        for (const call of batch.calls.slice(0, 128)) {
          if (!Number.isSafeInteger(call?.at) || call.at < recording.startedAt
            || !['fetch', 'xhr'].includes(call.transport) || !Array.isArray(call.stack)) continue;
          const stack = call.stack.slice(0, 10).filter(frame => frame && typeof frame === 'object')
            .map(frame => stackFrame(frame.url, frame.functionName, frame.line, frame.column, frame.async))
            .filter(frame => frame.url);
          if (!stack.length) continue;
          append({ type: 'frontendCall', at: call.at, transport: call.transport,
            url: typeof call.url === 'string' ? safeUrl(call.url) : '',
            method: typeof call.method === 'string' && /^[a-z]{1,32}$/i.test(call.method) ? call.method : '',
            stack });
        }
        if (Number.isSafeInteger(batch.dropped) && batch.dropped > 0) {
          recording.dropped += Math.min(batch.dropped, 1000000);
          revision++;
        }
      } finally {
        resolve();
      }
    });
  }).finally(() => { probeRead = undefined; });
  return probeRead;
}

function report(message) {
  if (panel) panel.document.getElementById('status').textContent = message;
}

let selectedEvent, scheduled;
function render() {
  if (scheduled || !panel || !scenario) return;
  scheduled = setTimeout(() => {
    scheduled = null;
    if (scenario) renderEvents(panel.document, scenario.events, selectedEvent);
  }, 100);
}

function append(event) {
  if (!active) return;
  if (event.type === 'navigation') event.pageId = crypto.randomUUID();
  if (event.type === 'click') event.actionId = crypto.randomUUID();
  if (event.type === 'frontendCall') event.frontendCallId = crypto.randomUUID();
  if (event.type === 'request') event.networkEventId = crypto.randomUUID();
  if (event.type !== 'navigation') {
    // Probe batches and request-finished notifications may arrive after navigation.
    const page = scenario.events.slice().reverse().find(e => e.type === 'navigation' && e.at <= event.at);
    if (page) event.pageId = page.pageId;
  }
  if (scenario.events.length < 1000) scenario.events.push(event);
  else scenario.dropped++;
  revision++;
  render();
}

function header(headers, name) {
  const matches = (headers || []).filter(item => item.name.toLowerCase() === name);
  const value = matches.length === 1 ? matches[0].value : '';
  return /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(value) ? value : '';
}

chrome.devtools.network.onRequestFinished.addListener(entry => {
  const at = Date.parse(entry.startedDateTime);
  if (!active || !Number.isFinite(at) || at < scenario.startedAt) return;
  const frames = [];
  let initiator = entry._initiator?.stack;
  for (let depth = 0; initiator && depth < 8 && frames.length < 12; depth++, initiator = initiator.parent) {
    frames.push(...(initiator.callFrames || []).slice(0, 12 - frames.length)
      .map(frame => stackFrame(frame.url, frame.functionName, frame.lineNumber, frame.columnNumber, depth > 0)));
  }
  const event = {
    timing: Object.fromEntries(['blocked','dns','connect','ssl','send','wait','receive']
      .filter(key => Number.isFinite(entry.timings?.[key])).map(key => [key, entry.timings[key]])),
    type: 'request', at, url: safeUrl(entry.request.url), method: entry.request.method,
    status: entry.response.status, duration: entry.time, resourceType: entry._resourceType || '',
    recordingId: entry.response.status === 304 || entry._fromCache || entry.response._fromCache
      ? '' : header(entry.response.headers, 'x-redebug-recording-id'),
    debugRequestId: header(entry.request.headers, 'x-redebug-request-id'),
    stack: frames
  };
  append(event);
  const recording = scenario;
  if (panel?.document.getElementById('business').checked && recording.events.includes(event)) {
    businessFailure(entry, panel.document.getElementById('successCode').value, failed => {
      if (scenario !== recording) return;
      event.businessFailure = failed;
      revision++;
      render();
    });
  }
});
chrome.devtools.network.onNavigated.addListener(url => {
  inspectedUrl = url;
  waitingForReload = false;
  if (authorizedPattern && url.startsWith(authorizedPattern.slice(0, -1))) {
    chrome.runtime.sendMessage({type: 'watch', tabId, refresh: true});
  }
  if (scenario && active && scenario.events[0]?.type === 'navigation' && scenario.events[0].url === '') {
    scenario.events[0].url = safeUrl(url);
    revision++;
  }
  else append({type: 'navigation', at: Date.now(), url: safeUrl(url)});
});
chrome.runtime.onMessage.addListener((message, sender) => {
  if (sender.tab?.id !== tabId || !active || !authorizedPattern ||
      !sender.url?.startsWith(authorizedPattern.slice(0, -1)) || message.at < scenario.startedAt) return;
  if (message.type === 'state' && panel.document.getElementById('state').checked) {
    append({type: 'state', at: message.at, state: message.state, evidence: 'application-reported'});
  }
  if (message.type === 'route') {
    append({type: 'navigation', at: message.at, url: safeUrl(sender.url), kind: message.kind});
  }
  if (message.type === 'click') {
    append({type: 'click', at: message.at, url: safeUrl(sender.url), role: message.role, components: message.components});
  }
});

let base, paired, destination, failures = 0, retryAt = 0;
async function sync() {
  if (!scenario || uploading || revision === acknowledged || !panel) return;
  const connection = /^(\d{1,5}):([a-f0-9]{64})$/.exec(panel.document.getElementById('connection').value.trim());
  if (!connection || Number(connection[1]) < 1 || Number(connection[1]) > 65535) {
    report('Enter the connection from IDEA.');
    return;
  }
  if (destination && destination !== connection[0]) {
    report('Connection changed. Restore the original pairing or export and discard this recording.');
    return;
  }
  destination = connection[0];
  uploading = true;
  const sent = revision;
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 10000);
  try {
    const batch = uploadBatch({...scenario, events: correlate(scenario.events), revision: sent},
      paired === connection[0] ? base : null);
    const response = await fetch('http://127.0.0.1:' + connection[1] + '/scenario', {
      method: 'POST', redirect: 'error', credentials: 'omit',
      headers: {'Authorization': 'Bearer ' + connection[2], 'Content-Type': 'application/json'},
      signal: controller.signal, body: JSON.stringify(batch.body)
    });
    if (response.status === 409) base = null;
    if (!response.ok) throw Error('HTTP ' + response.status);
    failures = retryAt = 0;
    paired = connection[0];
    base = response.headers.get('X-ReDebug-Delta') === '1' ? batch.next : null;
    acknowledged = sent;
    report(scenario.events.length + ' events · ' + scenario.dropped + ' dropped · synced');
  } catch (error) {
    retryAt = Date.now() + Math.min(30000, 1500 * 2 ** Math.min(5, failures++));
    report('Sync failed · ' + error.message);
  } finally {
    clearTimeout(timeout);
    uploading = false;
  }
}

chrome.devtools.panels.create('ReDebug', '', 'panel.html', devtoolsPanel => {
  devtoolsPanel.onShown.addListener(window => {
    if (panel === window) return;
    panel = window;
    const button = id => window.document.getElementById(id);
    button('authorize').onclick = () => {
      if (!/^https?:/.test(inspectedUrl)) return report('Open an HTTP or HTTPS page.');
      const url = new URL(inspectedUrl);
      const pattern = url.protocol + '//' + url.hostname + '/*';
      chrome.permissions.request({origins: [pattern]}, granted => {
        if (granted) {
          authorizedPattern = url.origin + '/*';
          chrome.runtime.sendMessage({type: 'watch', tabId, pattern});
        }
        report(granted ? 'Click capture enabled for this site.' : 'Site access declined.');
      });
    };
    function start(reload) {
      if (active) return report('Already recording.');
      if (uploading || revision !== acknowledged) return report('Previous recording is pending sync.');
      const collectStacks = button('frontendStacks').checked;
      const origin = /^https?:\/\//.test(inspectedUrl) ? new URL(inspectedUrl).origin : '';
      if (collectStacks && (!origin || origin + '/*' !== authorizedPattern)) {
        return report('Enable page clicks for this site before recording call stacks.');
      }
      probeOrigin = collectStacks ? origin : '';
      scenario = {version: 1, id: crypto.randomUUID(), startedAt: Date.now(), events: [], dropped: 0};
      revision = 1;
      destination = base = null;
      failures = retryAt = acknowledged = 0;
      active = true;
      selectedEvent = null;
      button('detail').textContent = 'Select an event to inspect timing and stack.';
      render();
      report('Recording');
      if (reload) {
        append({type: 'navigation', at: scenario.startedAt, url: ''});
        waitingForReload = Boolean(probeOrigin);
        chrome.devtools.inspectedWindow.reload(probeOrigin ? {injectedScript: probeExpression('read')} : {});
      } else {
        append({type: 'navigation', at: scenario.startedAt, url: safeUrl(inspectedUrl)});
        readProbe();
      }
    }
    button('start').onclick = () => start(false);
    button('reload').onclick = () => start(true);
    button('stop').onclick = async () => {
      if (!active || stopping) return;
      stopping = true;
      waitingForReload = false;
      await readProbe('stop');
      probeOrigin = '';
      active = false;
      stopping = false;
      scenario.endedAt = Date.now();
      revision++;
      sync();
    };
    button('filter').oninput = render;
    button('errors').onchange = render;
    render();
    button('sync').onclick = sync;
    button('export').onclick = () => {
      if (!scenario) return report('No recording to export.');
      const json = JSON.stringify({...scenario, events: correlate(scenario.events), revision});
      const url = URL.createObjectURL(new Blob([json], {type: 'application/json'}));
      const link = window.document.createElement('a');
      link.href = url;
      link.download = scenario.id + '.json';
      link.click();
      setTimeout(() => URL.revokeObjectURL(url), 30000);
    };
    button('discard').onclick = () => {
      if (active || stopping || uploading) return report('Stop and wait for the current upload first.');
      if (!scenario || !window.confirm('Discard the local recording? This does not delete IDEA history.')) return;
      scenario = selectedEvent = destination = base = null;
      revision = acknowledged = failures = retryAt = 0;
      button('events').replaceChildren();
      button('detail').textContent = button('count').textContent = '';
      report('Local recording discarded.');
    };
    const input = button('connection');
    const unavailable = () => report('Pairing storage unavailable · enter connection manually.');
    input.onchange = () => {
      try {
        chrome.storage.local.set({[CONNECTION_KEY]: input.value.trim()}, () => {
          if (chrome.runtime.lastError) unavailable();
        });
      } catch { unavailable(); }
    };
    try {
      chrome.storage.local.get(CONNECTION_KEY, stored => {
        if (chrome.runtime.lastError) return unavailable();
        if (panel === window && !input.value && stored?.[CONNECTION_KEY]) {
          input.value = stored[CONNECTION_KEY];
          sync();
        }
      });
    } catch { unavailable(); }
  });
});
setInterval(() => {
  if (active && !stopping) readProbe();
  if (Date.now() >= retryAt) sync();
}, 1500);
