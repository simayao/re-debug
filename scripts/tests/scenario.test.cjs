const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
function panel(storage) {
  let show;
  const controls = {};
  const noop = {addListener() {}};
  const chrome = {storage, runtime: {sendMessage() {}, onMessage: noop},
    devtools: {inspectedWindow: {}, network: {onRequestFinished: noop, onNavigated: noop},
      panels: {create(a,b,c,f) { f({onShown: {addListener(fn) { show = fn; }}}); }}}};
  const context = vm.createContext({chrome, setTimeout() {}, setInterval() {}, URL, crypto: require('node:crypto')});
  vm.runInContext(fs.readFileSync('chrome-extension/inspect.js','utf8'), context);
  vm.runInContext(fs.readFileSync('chrome-extension/devtools.js','utf8'), context);
  const win = {document: {getElementById(id) { return controls[id] ??= {value: ''}; }}};
  show(win);
  show(win);
  return {controls, context};
}
test('controls work without storage', () => {
  assert.ok(require('../../chrome-extension/manifest.json').permissions.includes('storage'));
  for (const storage of [undefined, {local: {get() {throw Error('offline');}}}]) {
    const {controls} = panel(storage);
    controls.start.onclick();
    assert.equal(controls.status.textContent, 'Recording');
    assert.equal(typeof controls.stop.onclick, 'function');
  }
});
test('restore pairing once per panel', () => {
  let reads = 0;
  const {controls} = panel({local: {get(key, cb) {reads++; cb({[key]: 'saved'});}}});
  assert.equal(reads, 1);
  assert.equal(controls.connection.value, 'saved');
});
test('only classify bounded JSON, never expose response fields', () => {
  const ctx = vm.createContext({});
  vm.runInContext(fs.readFileSync('chrome-extension/inspect.js','utf8'), ctx);
  const results = [];
  const classify = (raw, size=50) => ctx.businessFailure({
    response:{content:{mimeType:'application/json',size}},
    getContent(cb) { cb(raw); }
  },'000000', value => results.push(value));
  classify('{"code":"DENIED","password":"secret"}');
  classify('{"success":true}');
  classify('{"code":"000000"}');
  classify('{"success":false}', 100000);
  classify('{');
  assert.deepEqual(results,[true,false,false]);
});
test('SPA route events deduplicate and do not send URL parameters', () => {
  const handlers = {}, messages = [];
  const location = {href:'https://app/'};
  const addEventListener = (k,v) => handlers[k] = v;
  const ctx = vm.createContext({location,window:{navigation:{addEventListener}},addEventListener,
    chrome:{runtime:{sendMessage(m){messages.push(m);}}}});
  const script = fs.readFileSync('chrome-extension/clicks.js','utf8');
  vm.runInContext(script, ctx);
  vm.runInContext(script, ctx);
  location.href += 'new?secret=x';
  handlers.currententrychange({isTrusted:true,navigationType:'push'});
  handlers.popstate({isTrusted:true});
  assert.equal(messages.length, 1);
  assert.ok(!JSON.stringify(messages).includes('secret'));
});
test('same URL concurrency is ambiguous, unique matches remain candidates', () => {
  const ctx = vm.createContext({});
  vm.runInContext(fs.readFileSync('chrome-extension/inspect.js','utf8'),ctx);
  const call = {type:'frontendCall',at:1,url:'/a',pageId:'p',frontendCallId:'c'};
  const request = {type:'request',at:2,url:'/a',pageId:'p',method:'GET'};
  assert.equal(ctx.correlate([request,call])[0].candidateCallId,'c');
  assert.equal(ctx.correlate([request,call,{...request}])[0].candidateCallId,undefined);
  assert.equal(ctx.correlate([request,call,{...call}])[0].candidateCallId,undefined);
  assert.equal(ctx.correlate([request,{...call,pageId:'b'}])[0].candidateCallId,undefined);
});
test('delta keeps late edits, new scenario always sends a full snapshot', () => {
  const ctx = vm.createContext({});
  vm.runInContext(fs.readFileSync('chrome-extension/inspect.js','utf8'),ctx);
  const snapshot = {id:'a',revision:1,events:[{a:1},{b:2}]};
  const first = ctx.uploadBatch(snapshot);
  snapshot.events[1].b = 3;
  snapshot.revision++;
  const next = ctx.uploadBatch(snapshot, first.next);
  assert.equal(next.body.prefix,1);
  assert.equal(next.body.events[0].b,3);
  assert.equal(ctx.uploadBatch({...snapshot,id:'b'},next.next).body.events.length,2);
});
test('opt-in app checkpoints keep only boolean flags and freeze values', () => {
  const handlers = {}, messages = [];
  const ctx = vm.createContext({window:{},location:{href:'https://app/'},
    addEventListener(k,v){handlers[k]=v;},chrome:{runtime:{sendMessage(m){messages.push(m);}}}});
  vm.runInContext(fs.readFileSync('chrome-extension/clicks.js','utf8'),ctx);
  const emit = detail => handlers['redebug:state']({detail});
  const circular = {};
  circular.self = circular;
  emit(circular);
  emit(new Proxy({}, {get(){throw Error('getter');}}));
  emit('{"loading":"secret"}');
  const state = {valid:true,password:'secret',loading:false};
  emit(JSON.stringify(state));
  state.valid = false;
  assert.equal(messages.length,1);
  assert.equal(messages[0].state.valid,true);
  assert.ok(!JSON.stringify(messages).includes('secret'));
});
test('Chrome upload negotiates delta and falls back on a receiver gap', async () => {
  const {controls, context} = panel();
  const bodies = [];
  Object.assign(context,{AbortController,clearTimeout,fetch:async (url,options) => {
    bodies.push(JSON.parse(options.body));
    const gap = bodies.length === 2;
    return {ok:!gap,status:gap ? 409 : 204,headers:{get:()=> '1'}};
  }});
  controls.connection.value = '1234:' + 'a'.repeat(64);
  controls.start.onclick();
  await controls.sync.onclick();
  vm.runInContext("append({type:'click',at:Date.now()})",context);
  await controls.sync.onclick();
  await controls.sync.onclick();
  assert.equal(bodies[0].events.length,1);
  assert.equal(bodies[1].baseRevision,bodies[0].revision);
  assert.equal(bodies[1].prefix,1);
  assert.equal(bodies[2].prefix,undefined);
  assert.equal(bodies[2].events.length,2);
});
test('pending recording cannot migrate to a different pairing', async () => {
  const {controls,context} = panel();
  let sends = 0;
  Object.assign(context,{AbortController,clearTimeout,fetch:async () => {sends++; throw Error('offline');}});
  controls.connection.value = '5000:' + 'a'.repeat(64);
  controls.start.onclick();
  await controls.sync.onclick();
  controls.connection.value = '5001:' + 'b'.repeat(64);
  await controls.sync.onclick();
  assert.equal(sends,1);
  assert.match(controls.status.textContent,/Connection changed/);
});
