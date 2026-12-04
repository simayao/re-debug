const tabId = chrome.devtools.inspectedWindow.tabId;
let scenario, active = false, panel, uploading = false;
let revision = 0, acknowledged = 0;
let inspectedUrl = '';
let authorizedPattern;
function updateInspectedUrl() {
  chrome.tabs.get(tabId, tab => {
    if (!chrome.runtime.lastError) inspectedUrl = tab?.url || '';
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

function report(message) {
  if (panel) panel.document.getElementById('status').textContent = message;
}

function append(event) {
  if (!active) return;
  if (scenario.events.length < 1000) scenario.events.push(event);
  else scenario.dropped++;
  revision++;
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
    frames.push(...(initiator.callFrames || []).slice(0, 12 - frames.length));
  }
  append({
    type: 'request', at, url: safeUrl(entry.request.url), method: entry.request.method,
    status: entry.response.status, duration: entry.time, resourceType: entry._resourceType || '',
    recordingId: entry.response.status === 304 || entry._fromCache || entry.response._fromCache
      ? '' : header(entry.response.headers, 'x-redebug-recording-id'),
    debugRequestId: header(entry.request.headers, 'x-redebug-request-id'),
    stack: frames.map(frame => ({
      url: /^(webpack|vite):\/\//.test(frame.url)
        ? frame.url.split(/[?#]/, 1)[0].slice(0, 512) : safeUrl(frame.url), line: frame.lineNumber, column: frame.columnNumber
    }))
  });
});
chrome.devtools.network.onNavigated.addListener(url => {
  inspectedUrl = url;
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
  if (sender.tab?.id === tabId && message.type === 'click') {
    append({type: 'click', at: message.at, url: safeUrl(sender.url), role: message.role, components: message.components});
  }
});

async function sync() {
  if (!scenario || uploading || revision === acknowledged || !panel) return;
  const connection = /^(\d{1,5}):([a-f0-9]{64})$/.exec(panel.document.getElementById('connection').value.trim());
  if (!connection || Number(connection[1]) > 65535) {
    report('Enter the connection from IDEA.');
    return;
  }
  uploading = true;
  const sent = revision;
  try {
    const response = await fetch('http://127.0.0.1:' + connection[1] + '/scenario', {
      method: 'POST', redirect: 'error', credentials: 'omit',
      headers: {'Authorization': 'Bearer ' + connection[2], 'Content-Type': 'application/json'},
      body: JSON.stringify({...scenario, revision: sent})
    });
    if (!response.ok) throw Error('HTTP ' + response.status);
    acknowledged = sent;
    report(scenario.events.length + ' events · ' + scenario.dropped + ' dropped · synced');
  } catch (error) {
    report('Sync failed · ' + error.message);
  } finally {
    uploading = false;
  }
}

chrome.devtools.panels.create('ReDebug', '', 'panel.html', devtoolsPanel => {
  devtoolsPanel.onShown.addListener(window => {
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
      if (active || uploading || revision !== acknowledged) return;
      scenario = {version: 1, id: crypto.randomUUID(), startedAt: Date.now(), events: [], dropped: 0};
      revision = 1;
      acknowledged = 0;
      active = true;
      report('Recording');
      if (reload) {
        append({type: 'navigation', at: scenario.startedAt, url: ''});
        chrome.devtools.inspectedWindow.reload();
      }
    }
    button('start').onclick = () => start(false);
    button('reload').onclick = () => start(true);
    button('stop').onclick = () => {
      if (!active) return;
      active = false;
      scenario.endedAt = Date.now();
      revision++;
      sync();
    };
    button('sync').onclick = sync;
  });
});
setInterval(sync, 1500);
