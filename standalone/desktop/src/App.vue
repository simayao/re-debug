<script setup>
import { ref, computed, onMounted, onBeforeUnmount } from 'vue';
import { processCpuPercent } from './metrics.js';
const directory = ref(''); const token = ref(''); const targets = ref([]); const jvms = ref([]); const recordings = ref([]);
const selected = ref(''); const record = ref(''); const status = ref(null); const history = ref(null); const snapshot = ref(null);
const offset = ref(0); const activeTab = ref('targets'); const busy = ref(false); const notice = ref('');
const filter = ref({ method: '', path: '', header: '', value: '' });
const remoteOpen = ref(false); const remote = ref({ host: '', sshPort: 22, agentPort: 63343, remoteDirectory: '~/.redebug/recordings' });
const remoteAgents = ref([]); const remoteRecordings = ref([]); const probe = ref({ className: '', methodName: '', line: -1, hits: 100, seconds: 300 });
const probeOpen = ref(false); const sourceRoot = ref(''); const source = ref(null);
const expression = ref(''); const expressionResult = ref(null); const live = ref(null); const variableEdit = ref({ name: '', literal: '' }); const liveConfig = ref({ host: '', sshPort: 22, port: 5005, className: '', line: 1, condition: '' });
let liveGeneration = 0; let livePolling = false;
const current = computed(() => targets.value.find(target => target.instance === selected.value));
const metrics = computed(() => status.value?.jvmMetrics);
const cpuPercent = ref(null); let previousMetrics = null; let previousInstance = '';
function mib(value) { return value == null ? '—' : `${(value / 1048576).toFixed(1)} MiB`; }
async function run(action, params = {}, quiet = false) {
  if (!window.redebug) throw new Error('请在 ReDebug 桌面应用中运行');
  if (!quiet) { busy.value = true; notice.value = ''; }
  try { return await window.redebug.call(action, { directory: directory.value, ...params }); }
  catch (error) { if (!quiet) notice.value = error.message; throw error; }
  finally { if (!quiet) busy.value = false; }
}
async function selectLiveThread(threadId) {
  liveGeneration++; expressionResult.value = null;
  try { live.value = await run('live-select-thread', { threadId }); } catch { /* displayed by run */ }
}
async function selectLiveFrame(index) {
  liveGeneration++; expressionResult.value = null;
  try { live.value = await run('live-select-frame', { index }); } catch { /* displayed by run */ }
}
async function refresh() {
  try {
    const data = await run('discover'); targets.value = data.targets; jvms.value = data.jvms; recordings.value = data.recordings;
    if (!targets.value.some(target => target.instance === selected.value)) { selected.value = ''; status.value = null; }
  } catch { /* displayed by run */ }
}
async function chooseDirectory() { const value = await window.redebug.chooseDirectory(); if (value) { directory.value = value; await refresh(); } }
async function selectTarget(target) { selected.value = target.instance; status.value = null; cpuPercent.value = null; previousMetrics = null; previousInstance = ''; await updateStatus(); }
async function updateStatus(quiet = false) {
  if (!selected.value || !token.value) return;
  const instance = selected.value;
  try { const result = await run('status', { instance, token: token.value }, quiet); if (instance === selected.value) { const currentMetrics = result.jvmMetrics; cpuPercent.value = processCpuPercent(previousInstance === instance ? previousMetrics : null, currentMetrics); previousMetrics = currentMetrics; previousInstance = instance; status.value = result; } } catch { if (quiet && instance === selected.value) status.value = null; }
}
async function command(action) {
  if (!selected.value || !token.value) { notice.value = '请选择 Agent 并输入 token。'; return; }
  try { status.value = await run(action, { instance: selected.value, token: token.value, ...filter.value }); } catch { /* displayed by run */ }
}
async function discoverRemote() {
  if (!remote.value.host) { notice.value = '请输入 SSH 地址。'; return; }
  try { remoteAgents.value = await run('remote-discover', remote.value); if (!remoteAgents.value.length) notice.value = '未发现远程 Agent，请检查录制目录。'; } catch { /* displayed by run */ }
}
async function connectRemote(item = null) {
  if (!token.value) { notice.value = '请输入远程 Agent token。'; return; }
  try {
    const target = await run('remote-connect', { ...remote.value, agentPort: item?.port ?? Number(remote.value.agentPort), expectedInstance: item?.instance ?? '', token: token.value });
    remoteOpen.value = false; remoteAgents.value = []; await refresh(); await selectTarget(target);
  } catch { /* displayed by run */ }
}
async function disconnectRemote() {
  if (!current.value?.remote) return;
  try { await run('remote-disconnect', { instance: selected.value }); selected.value = ''; status.value = null; remoteRecordings.value = []; await refresh(); } catch { /* displayed by run */ }
}
async function listRemoteRecordings() {
  if (!selected.value || !token.value) { notice.value = '请选择 Agent 并输入 token。'; return; }
  try { remoteRecordings.value = await run('remote-recordings', { instance: selected.value, token: token.value }); if (!remoteRecordings.value.length) notice.value = '目标没有已完成的录制。'; } catch { /* displayed by run */ }
}
async function downloadRecording(item) {
  try { await run('remote-download', { instance: selected.value, token: token.value, recordingId: item.id }); remoteRecordings.value = []; await refresh(); activeTab.value = 'history'; await openHistory(item.id); } catch { /* displayed by run */ }
}
async function setProbe() {
  if (!selected.value || !token.value) { notice.value = '请选择 Agent 并输入 token。'; return; }
  try { status.value = await run('set-probe', { instance: selected.value, token: token.value, ...probe.value }); probeOpen.value = false; } catch { /* displayed by run */ }
}
async function clearProbe() {
  if (!selected.value || !token.value) { notice.value = '请选择 Agent 并输入 token。'; return; }
  try { status.value = await run('clear-probe', { instance: selected.value, token: token.value }); } catch { /* displayed by run */ }
}
async function openHistory(id, page = 0) {
  record.value = id; offset.value = page; snapshot.value = null; source.value = null;
  try { const result = await run('history', { recordingId: id, offset: page }); if (record.value === id && offset.value === page) history.value = result; } catch { history.value = null; }
}
async function openSnapshot(item) {
  const id = record.value;
  source.value = null;
  try { const result = await run('snapshot', { recordingId: id, snapshotId: item.id }); if (record.value === id) { snapshot.value = { ...result, ...item }; if (sourceRoot.value) await loadSource(item.id); } } catch { /* displayed by run */ }
}
async function chooseSourceRoot() {
  const root = await window.redebug.chooseDirectory();
  if (!root) return;
  sourceRoot.value = root;
  if (snapshot.value) await loadSource(snapshot.value.id);
}
async function loadSource(snapshotId) {
  const id = record.value, root = sourceRoot.value;
  try {
    const result = await run('source', { recordingId: id, snapshotId, sourceRoot: root }, true);
    if (record.value === id && snapshot.value?.id === snapshotId && sourceRoot.value === root) source.value = result;
  } catch (error) { if (record.value === id && snapshot.value?.id === snapshotId) source.value = { error: error.message }; }
}
async function stepSnapshot(direction) {
  if (!snapshot.value) return;
  const id = record.value, currentId = snapshot.value.id;
  try {
    const result = await run('snapshot-neighbor', { recordingId: id, snapshotId: currentId, direction });
    if (record.value !== id || snapshot.value?.id !== currentId) return;
    const page = Math.floor(result.index / 100) * 100;
    if (page !== offset.value) await openHistory(id, page);
    await openSnapshot(result.snapshot);
  } catch { /* displayed by run */ }
}
async function connectLive() {
  liveGeneration++;
  try { const config = liveConfig.value; live.value = await run(config.host.trim() ? 'live-connect-remote' : 'live-connect', { host: config.host.trim(), sshPort: Number(config.sshPort), port: Number(config.port) }); } catch { /* displayed by run */ }
}
async function liveBreakpoint() {
  liveGeneration++;
  try { live.value = await run('live-breakpoint', { className: liveConfig.value.className, line: Number(liveConfig.value.line), condition: liveConfig.value.condition }); } catch { /* displayed by run */ }
}
async function removeLiveBreakpoint(item) {
  liveGeneration++;
  try { live.value = await run('live-remove-breakpoint', { className: item.className, line: item.line }); } catch { /* displayed by run */ }
}
async function evaluateLiveExpression() {
  try { const result = await run('live-evaluate', { expression: expression.value }); expressionResult.value = JSON.stringify(result.value); } catch { /* displayed by run */ }
}
async function setLiveVariable() {
  let value;
  try { value = JSON.parse(variableEdit.value.literal); }
  catch { notice.value = '请输入有效 JSON 值，例如 42、true、"文本" 或 null。'; return; }
  liveGeneration++;
  try { live.value = await run('live-set-variable', { name: variableEdit.value.name, value }); } catch { /* displayed by run */ }
}
async function liveResume(mode) {
  liveGeneration++; expressionResult.value = null;
  try { live.value = await run('live-resume', { mode }); } catch { /* displayed by run */ }
}
async function disconnectLive() {
  liveGeneration++; expressionResult.value = null;
  try { await run('live-disconnect'); live.value = null; } catch { /* displayed by run */ }
}
async function pollLive() {
  if (!live.value || livePolling || ['disconnected', 'error'].includes(live.value.state)) return;
  const generation = liveGeneration; livePolling = true;
  try { const result = await run('live-status', {}, true); if (generation === liveGeneration) live.value = result; }
  catch { if (generation === liveGeneration) live.value = { state: 'error', message: '调试后端不可用', frames: [], variables: [] }; }
  finally { livePolling = false; }
}
let metricsTimer, liveTimer;
onMounted(async () => {
  if (!window.redebug) { notice.value = '请通过 Electron 启动工作台。'; return; }
  directory.value = await window.redebug.defaultDirectory(); await refresh();
  metricsTimer = setInterval(() => { if (activeTab.value === 'targets') updateStatus(true); }, 5000);
  liveTimer = setInterval(() => { if (activeTab.value === 'live') pollLive(); }, 1000);
});
onBeforeUnmount(() => { clearInterval(metricsTimer); clearInterval(liveTimer); });
</script>
<template>
  <div class="app-shell">
    <aside class="rail">
      <div class="brand"><span class="brand-mark">R</span><div><strong>ReDebug</strong><small>WORKBENCH</small></div></div>
      <div class="rail-label">工作区</div>
      <button :class="{ active: activeTab === 'targets' }" :aria-current="activeTab === 'targets' ? 'page' : undefined" @click="activeTab = 'targets'">◉ <span>进程与监控</span><small>{{ targets.length }}</small></button>
      <button :class="{ active: activeTab === 'live' }" :aria-current="activeTab === 'live' ? 'page' : undefined" @click="activeTab = 'live'">◈ <span>实时调试</span><small>{{ live?.state === 'suspended' ? '暂停' : '' }}</small></button>
      <button :class="{ active: activeTab === 'history' }" :aria-current="activeTab === 'history' ? 'page' : undefined" @click="activeTab = 'history'">▤ <span>历史录制</span><small>{{ recordings.length }}</small></button>
      <div class="rail-footer"><span class="signal"></span> 本地工作区<br><small>独立调试工作台</small></div>
    </aside>
    <main class="workspace">
      <header class="topbar"><div><div class="eyebrow">DEBUGGING WORKSPACE</div><h1>{{ activeTab === 'targets' ? '进程与监控' : activeTab === 'live' ? '实时调试' : '历史录制' }}</h1></div><div class="top-actions"><button v-if="activeTab === 'targets'" class="button secondary" @click="remoteOpen = true">＋ 远程连接</button><button class="button ghost" :disabled="busy" @click="refresh">↻ 刷新</button></div></header>
      <div class="directory"><span>录制目录</span><code>{{ directory || '未选择' }}</code><button @click="chooseDirectory">更改</button></div>
      <div v-if="notice" class="notice" role="alert">{{ notice }} <button @click="notice = ''">×</button></div>
      <template v-if="activeTab === 'targets'">
        <section class="section-heading"><div><h2>已注册的 Agent</h2><p>选择本地或远程服务，查看 JVM 状态并控制请求录制。</p></div><span class="count">{{ targets.length }} 个目标</span></section>
        <div class="target-layout">
          <div class="panel target-list"><div v-if="!targets.length" class="empty">未发现 Agent。<br><small>使用 -javaagent 启动目标并确认录制目录。</small></div>
            <button v-for="target in targets" :key="target.instance" class="target-row" :class="{ selected: selected === target.instance }" @click="selectTarget(target)">
              <span class="target-icon">J</span><span class="target-name"><strong>{{ target.name }}</strong><small>PID {{ target.pid }} · {{ target.remote ? 'SSH' : '本地' }} · 端口 {{ target.port }}</small></span><span class="arrow">›</span>
            </button>
            <div class="list-footer">可见 JVM {{ jvms.length }} 个 · 已注册 {{ targets.length }} 个</div>
          </div>
          <div class="panel inspector">
            <div v-if="!current" class="empty center"><span class="empty-icon">⌁</span><strong>选择一个 Agent</strong><small>状态、监控指标和录制操作会显示在这里。</small></div>
            <template v-else><div class="inspector-header"><div><div class="eyebrow">SELECTED TARGET</div><h3>{{ current.name }}</h3><p>PID {{ current.pid }} · {{ current.instance }}</p></div><span class="status-tag" :class="{ offline: !status }"><i></i>{{ status?.state || '未连接' }}</span></div>
              <label class="field token"><span>Agent token</span><input v-model="token" type="password" autocomplete="off" placeholder="输入目标进程的 token" @change="updateStatus()"></label>
              <div class="metric-grid"><div><span>进程 CPU</span><strong>{{ cpuPercent == null ? '—' : `${cpuPercent.toFixed(1)}%` }}</strong><small>单核为 100%</small></div><div><span>堆内存</span><strong>{{ mib(metrics?.heapUsedBytes) }}</strong><small>上限 {{ mib(metrics?.heapMaxBytes) }}</small></div><div><span>线程</span><strong>{{ metrics?.threadCount ?? '—' }}</strong><small>当前活动线程</small></div><div><span>GC 次数</span><strong>{{ metrics?.gcCount ?? '—' }}</strong><small>累计 {{ metrics?.gcTimeMillis ?? '—' }} ms</small></div></div>
              <div class="divider"></div><div class="subheading"><h4>采集规则</h4><span>空值表示不限制</span></div>
              <div class="filters"><label class="field"><span>HTTP 方法</span><input v-model="filter.method" placeholder="GET"></label><label class="field"><span>精确路径</span><input v-model="filter.path" placeholder="/orders"></label><label class="field"><span>请求头</span><input v-model="filter.header" placeholder="X-Request-ID"></label><label class="field"><span>请求头值</span><input v-model="filter.value" placeholder="匹配值"></label></div>
              <div class="actions"><button class="button primary" :disabled="busy" @click="command('arm')">录制下个请求</button><button class="button secondary" :disabled="busy" @click="command('start')">连续录制</button><button class="button ghost" :disabled="busy" @click="command('disarm')">停止</button></div>
              <div class="actions extra-actions"><button class="button ghost" :disabled="busy" @click="probeOpen = true">设置快照探针</button><button class="button ghost" :disabled="busy" @click="clearProbe">清除探针</button><button class="button ghost" :disabled="busy" @click="listRemoteRecordings">下载录制</button><button v-if="current.remote" class="button ghost" :disabled="busy" @click="disconnectRemote">断开 SSH</button></div>
              <p v-if="status?.snapshotProbe?.enabled" class="probe-info">探针 {{ status.snapshotProbe.className }}.{{ status.snapshotProbe.methodName }} · 命中 {{ status.snapshotProbe.hits }}/{{ status.snapshotProbe.maxHits }} · {{ status.snapshotProbe.active ? '运行中' : '已停止' }}<template v-if="status.snapshotProbe.dynamicCleanup"> · 临时插桩{{ { scheduled: '等待恢复', pending: '等待恢复', restoring: '恢复中', restored: '已恢复', failed: '恢复失败，请清除探针重试' }[status.snapshotProbe.dynamicCleanup] || status.snapshotProbe.dynamicCleanup }}</template><template v-if="status.snapshotProbe.dynamicCleanupError">：{{ status.snapshotProbe.dynamicCleanupError }}</template></p>
              <div v-if="remoteRecordings.length" class="download-list"><div class="subheading"><h4>选择录制下载</h4><button @click="remoteRecordings = []">关闭</button></div><button v-for="item in remoteRecordings" :key="item.id" :disabled="busy" @click="downloadRecording(item)">{{ item.id }} <span>下载 ↓</span></button></div>
            </template>
          </div>
        </div>
        <section class="jvm-summary"><span class="signal muted"></span>发现 {{ jvms.length }} 个 Java 进程 <small>仅展示操作系统允许访问的进程；未注册的 JVM 无法控制。</small></section>
      </template>
      <template v-else-if="activeTab === 'live'">
        <section class="section-heading"><div><h2>JDWP 调试会话</h2><p>连接本机 JDWP 端口；断点会暂停命中的目标线程。</p></div><span class="count">{{ live?.state || '未连接' }}</span></section>
        <div class="panel live-panel"><div class="live-fields"><label class="field wide"><span>SSH 地址（远程时填写）</span><input v-model="liveConfig.host" placeholder="user@host" :disabled="!!live"></label><label v-if="liveConfig.host" class="field"><span>SSH 端口</span><input v-model.number="liveConfig.sshPort" type="number" :disabled="!!live"></label><label class="field"><span>JDWP 端口</span><input v-model.number="liveConfig.port" type="number" :disabled="!!live"></label><button v-if="!live" class="button primary" :disabled="busy" @click="connectLive">连接 JVM</button><button v-else class="button ghost" :disabled="busy" @click="disconnectLive">断开并释放线程</button></div>
          <div class="live-warning">目标 JVM 需启动时开启 JDWP；远程连接使用已信任的 SSH 主机密钥和本机 SSH 密钥。JDWP 端口应绑定目标回环地址。</div>
          <template v-if="live"><div class="divider"></div><div class="live-fields"><label class="field wide"><span>完整类名</span><input v-model="liveConfig.className" placeholder="com.example.OrderService"></label><label class="field"><span>源码行号</span><input v-model.number="liveConfig.line" type="number"></label><label class="field wide"><span>条件（可选）</span><input v-model="liveConfig.condition" placeholder="value > 10"></label><button class="button secondary" :disabled="busy" @click="liveBreakpoint">设置断点</button></div>
            <p class="live-message">{{ live.message }} · {{ live.breakpoints }} 个断点位置 <span v-if="live.thread">· 线程 {{ live.thread }}</span><span v-if="live.pendingStops"> · {{ live.pendingStops }} 个线程等待处理</span><span v-if="live.skippedStops"> · {{ live.skippedStops }} 次命中超过上限已放行</span></p>
            <div v-if="live.breakpointList?.length" class="live-breakpoints"><div class="subheading"><h4>断点</h4><span>{{ live.breakpointList.length }} 条</span></div><div v-for="item in live.breakpointList" :key="`${item.className}:${item.line}`" class="live-breakpoint"><span><strong>{{ item.className }}:{{ item.line }}</strong><small>{{ item.status }} · {{ item.locations }} 个位置 <span v-if="item.condition">· {{ item.condition }}</span></small></span><button :disabled="busy" @click="removeLiveBreakpoint(item)">移除</button></div></div>
            <div class="actions"><button class="button primary" :disabled="busy || live.state !== 'suspended'" @click="liveResume('continue')">继续</button><button class="button secondary" :disabled="busy || live.state !== 'suspended'" @click="liveResume('over')">单步跳过</button><button class="button secondary" :disabled="busy || live.state !== 'suspended'" @click="liveResume('into')">单步进入</button><button class="button secondary" :disabled="busy || live.state !== 'suspended'" @click="liveResume('out')">单步跳出</button></div>
            <div v-if="live.stoppedThreads?.length" class="paused-threads"><h4>暂停线程</h4><button v-for="item in live.stoppedThreads" :key="item.id" class="button" :class="item.selected ? 'primary' : 'secondary'" :disabled="busy" :aria-pressed="item.selected" @click="selectLiveThread(item.id)">{{ item.name }} · {{ item.reason }}</button></div>
            <div class="live-details"><section><h4>调用栈</h4><div v-for="(frame, i) in live.frames" :key="i" class="history-row" role="button" tabindex="0" :aria-current="live.selectedFrame === i ? 'true' : undefined" @click="selectLiveFrame(i)" @keydown.enter="selectLiveFrame(i)"><div><strong>{{ frame.className }}.{{ frame.method }}</strong><small>行 {{ frame.line }}</small></div></div></section><section><h4>当前帧局部变量</h4><div v-for="(variable, i) in live.variables" :key="i" class="live-variable"><strong>{{ variable.name }}</strong><small>{{ variable.type }}</small><code>{{ variable.value }}</code></div><div v-if="live.state === 'suspended'" class="live-fields variable-edit"><label class="field wide"><span>只读表达式</span><input v-model="expression" placeholder="value + 1"></label><button class="button secondary" :disabled="busy || !expression" @click="evaluateLiveExpression">求值</button><code v-if="expressionResult !== null">{{ expressionResult }}</code></div><div v-if="live.state === 'suspended'" class="live-fields variable-edit"><label class="field"><span>变量名</span><input v-model="variableEdit.name" placeholder="变量名"></label><label class="field"><span>JSON 值</span><input v-model="variableEdit.literal" placeholder='42 或 "文本"'></label><button class="button secondary" :disabled="busy || !variableEdit.name" @click="setLiveVariable">修改变量</button></div><p v-if="live.state === 'suspended' && !live.variables.length" class="empty">未取得局部变量；编译时需包含调试信息。</p></section></div>
          </template>
        </div>
      </template>
      <template v-else>
        <section class="section-heading"><div><h2>请求录制</h2><p>浏览已保存的调用和历史快照。历史数据为只读。</p></div><span class="count">{{ recordings.length }} 条记录</span></section>
        <div class="history-layout"><div class="panel recording-list"><div v-if="!recordings.length" class="empty">暂无录制<small>完成一次请求录制后刷新列表。</small></div><button v-for="item in recordings" :key="item" :class="{ selected: record === item }" @click="openHistory(item)"><span>▧</span><div><strong>{{ item }}</strong><small>本地录制</small></div><b>›</b></button></div>
          <div class="panel history-panel"><div v-if="!history" class="empty center"><span class="empty-icon">⌁</span><strong>选择一条录制</strong><small>查看方法调用、行快照和冻结变量。</small></div>
            <template v-else><div class="history-header"><div><div class="eyebrow">RECORDING</div><h3>{{ record }}</h3></div><div class="history-tools"><button class="button ghost" @click="chooseSourceRoot">{{ sourceRoot ? '更改源码目录' : '选择源码目录' }}</button><span class="count">{{ history.total }} 个快照</span></div></div><div v-if="history.diagnostics.length" class="diagnostic">{{ history.diagnostics.join(' · ') }}</div>
              <div class="history-columns"><section><h4>方法调用 <small>{{ history.calls.length }}</small></h4><div class="scroll"><div v-for="call in history.calls" :key="call.id" class="history-row"><span :class="call.failed ? 'failure' : 'call-dot'">{{ call.failed ? '!' : '·' }}</span><div><strong>{{ call.className.split('.').pop() }}.{{ call.method }}</strong><small>#{{ call.id }} · 父调用 #{{ call.parentId }}</small></div></div></div></section>
              <section><h4>快照时间线</h4><div class="scroll"><button v-for="item in history.snapshots" :key="item.id" class="history-row snapshot-row" :class="{ selected: snapshot?.id === item.id }" @click="openSnapshot(item)"><span class="call-dot">·</span><div><strong>#{{ item.id }} · 行 {{ item.line }}</strong><small>调用 #{{ item.callId }}</small></div></button></div><div class="pager"><button :disabled="offset === 0" @click="openHistory(record, Math.max(0, offset - 100))">上一页</button><span>{{ history.total ? offset + 1 : 0 }} / {{ history.total }}</span><button :disabled="offset + 100 >= history.total" @click="openHistory(record, offset + 100)">下一页</button></div></section>
              <section><h4>变量与调用栈</h4><div v-if="snapshot" class="step-controls"><button :disabled="snapshot.position.index <= 0 || busy" @click="stepSnapshot(-1)">← 上一快照</button><span>#{{ snapshot.id }}</span><button :disabled="snapshot.position.index >= history.total - 1 || busy" @click="stepSnapshot(1)">下一快照 →</button></div><div v-if="!snapshot" class="empty">选择快照查看变量。</div><div v-else class="scroll vars"><p>调用栈：{{ snapshot.stack.join(' → ') }}</p><div v-for="variable in snapshot.variables" :key="variable.name"><strong>{{ variable.name }}</strong><code>{{ variable.json }}</code></div></div><div v-if="snapshot" class="source-preview"><div class="source-title"><strong>源码</strong><span v-if="source?.match === 'match'">指纹一致</span><span v-else-if="source?.match === 'mismatch'" class="source-warning">指纹不一致</span><span v-else-if="source && !source.error" class="source-warning">未验证</span></div><small v-if="source?.path">{{ source.path }}</small><p v-if="!sourceRoot">选择源码目录以查看上下文。</p><p v-else-if="source?.error">{{ source.error }}</p><div v-else-if="source" class="source-lines"><div v-for="line in source.lines" :key="line.number" :class="{ highlighted: line.selected }"><span>{{ line.number }}</span><code>{{ line.text }}</code></div></div></div></section></div>
            </template></div></div>
      </template>
    </main>
    <div v-if="remoteOpen" class="modal-backdrop" @click.self="remoteOpen = false"><section class="modal" role="dialog" aria-modal="true" aria-label="远程连接"><div class="subheading"><h3>连接远程 Agent</h3><button @click="remoteOpen = false">关闭</button></div><p>通过 SSH 发现 Agent 或手动输入控制端口。</p><div v-if="notice" class="modal-error" role="alert">{{ notice }}</div><div class="filters"><label class="field"><span>SSH 地址</span><input v-model="remote.host" placeholder="user@host"></label><label class="field"><span>SSH 端口</span><input v-model.number="remote.sshPort" type="number"></label><label class="field"><span>远程录制目录</span><input v-model="remote.remoteDirectory"></label><label class="field"><span>Agent 控制端口</span><input v-model.number="remote.agentPort" type="number"></label><label class="field full"><span>Agent token</span><input v-model="token" type="password" autocomplete="off"></label></div><div class="actions"><button class="button secondary" :disabled="busy" @click="discoverRemote">发现 Agent</button><button class="button primary" :disabled="busy" @click="connectRemote()">手动连接</button></div><div class="download-list"><button v-for="item in remoteAgents" :key="item.instance" :disabled="busy" @click="connectRemote(item)">PID {{ item.pid }} · 端口 {{ item.port }} <span>连接 ›</span></button></div></section></div>
    <div v-if="probeOpen" class="modal-backdrop" @click.self="probeOpen = false"><section class="modal" role="dialog" aria-modal="true" aria-label="快照探针"><div class="subheading"><h3>设置快照探针</h3><button @click="probeOpen = false">关闭</button></div><p>筛选允许的业务代码快照，必要时重转换目标类，不暂停目标 JVM。</p><div v-if="notice" class="modal-error" role="alert">{{ notice }}</div><div class="filters"><label class="field full"><span>完整类名</span><input v-model="probe.className" placeholder="com.example.OrderService"></label><label class="field full"><span>方法名</span><input v-model="probe.methodName" placeholder="createOrder"></label><label class="field"><span>行号（-1 为全部）</span><input v-model.number="probe.line" type="number"></label><label class="field"><span>最大命中数</span><input v-model.number="probe.hits" type="number"></label><label class="field"><span>有效秒数</span><input v-model.number="probe.seconds" type="number"></label></div><div class="actions"><button class="button primary" :disabled="busy" @click="setProbe">安装探针</button></div></section></div>
  </div>
</template>
