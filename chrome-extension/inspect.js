function businessFailure(entry, expected, done) {
  const content = entry.response.content;
  if (!content || !/json/i.test(content.mimeType) || !(content.size > 0 && content.size <= 65536)
      || typeof entry.getContent !== 'function') return;
  entry.getContent((raw, encoding) => {
    if (encoding || !raw || raw.length > 65536) return;
    try {
      const value = JSON.parse(raw);
      if (typeof value?.success === 'boolean') return done(!value.success);
      if (['string','number'].includes(typeof value?.code)) done(String(value.code) !== expected);
    } catch { /* No classification for malformed JSON. */ }
  });
}

function renderEvents(doc, events, selected) {
  const get = id => doc.getElementById(id);
  if (!get('events')?.replaceChildren) return;
  const search = get('filter').value.toLowerCase();
  const fragment = doc.createDocumentFragment();
  let count = 0;
  for (const event of events) {
    const failed = event.status >= 400 || event.status === 0 || event.businessFailure;
    if (get('errors').checked && !failed) continue;
    const title = event.method || event.label || event.type;
    if (!((title + ' ' + event.url).toLowerCase().includes(search))) continue;
    const row = doc.createElement('tr');
    if (failed) row.className = 'bad';
    row.tabIndex = 0;
    row.setAttribute('aria-selected', String(event === selected));
    for (const value of [title, event.url, event.businessFailure ? 'Business failure' : event.status,
      Number.isFinite(event.duration) ? Math.round(event.duration) : '', event.recordingId ? '✓' : '']) {
      const cell = doc.createElement('td');
      cell.textContent = value ?? '';
      row.append(cell);
    }
    row.onclick = () => {
      selectedEvent = event;
      if (scenario.selectedRequest !== event.networkEventId) {
        scenario.selectedRequest = event.networkEventId;
        revision++;
      }
      get('events').querySelector('[aria-selected=true]')?.setAttribute('aria-selected','false');
      row.setAttribute('aria-selected','true');
      get('detail').textContent = JSON.stringify(event, null, 2);
    };
    row.onkeydown = e => { if (e.key === 'Enter') row.click(); };
    fragment.append(row);
    count++;
  }
  get('events').replaceChildren(fragment);
  get('count').textContent = count + ' / ' + events.length;
  if (selected) get('detail').textContent = JSON.stringify(selected, null, 2);
}

// Only suggest a frontend call if both sides have a single candidate.
// Never attach an action or a recording ID based on temporal proximity.
function correlate(events) {
  const byUrl = new Map(), claims = new Map(), proposals = new Map();
  for (const call of events) {
    if (call.type !== 'frontendCall' || !call.url || !call.pageId) continue;
    if (!byUrl.has(call.url)) byUrl.set(call.url, []);
    byUrl.get(call.url).push(call);
  }
  for (const request of events) {
    if (request.type !== 'request') continue;
    const candidates = (byUrl.get(request.url) || []).filter(call =>
      call.pageId === request.pageId && Math.abs(call.at - request.at) <= 100 &&
      (!call.method || call.method.toUpperCase() === request.method));
    for (const call of candidates) claims.set(call, (claims.get(call) || 0) + 1);
    if (candidates.length === 1) proposals.set(request, candidates[0]);
  }
  return events.map(event => {
    const call = proposals.get(event);
    return claims.get(call) === 1 ? {...event, candidateCallId: call.frontendCallId,
      evidence: 'url-time-candidate'} : event;
  });
}

// Compare serialized events because a late response can amend an earlier row.
function uploadBatch(snapshot, base) {
  const rows = snapshot.events.map(event => JSON.stringify(event));
  let prefix = 0;
  if (base && base.id === snapshot.id) {
    while (prefix < rows.length && rows[prefix] === base.rows[prefix]) prefix++;
  }
  const body = prefix ? {...snapshot, prefix, baseRevision: base.revision, events: snapshot.events.slice(prefix)} : snapshot;
  return {body, next: {id: snapshot.id, revision: snapshot.revision, rows}};
}
