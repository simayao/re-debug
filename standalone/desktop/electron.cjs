const { app, BrowserWindow, ipcMain, dialog } = require('electron');
const { spawn } = require('node:child_process');
const { join } = require('node:path');
const readline = require('node:readline');
const { existsSync } = require('node:fs');
const pending = new Map(); let bridge; let sequence = 0;
function startBridge() {
  const bundled = existsSync(join(process.resourcesPath, 'redebug-runtime', 'bin', 'java'));
  const backendRoot = bundled ? join(process.resourcesPath, 'redebug-backend') : join(__dirname, '..', 'build', 'install', 'standalone');
  const executable = join(backendRoot, 'bin', process.platform === 'win32' ? 'redebug-bridge.bat' : 'redebug-bridge');
  const environment = { ...process.env };
  if (bundled) environment.JAVA_HOME = join(process.resourcesPath, 'redebug-runtime');
  bridge = spawn(executable, [], { stdio: ['pipe', 'pipe', 'pipe'], env: environment });
  bridge.stderr.on('data', bytes => process.stderr.write(bytes));
  readline.createInterface({ input: bridge.stdout }).on('line', line => {
    try { const reply = JSON.parse(line); const item = pending.get(reply.id); if (!item) return; pending.delete(reply.id); clearTimeout(item.timer); reply.error ? item.reject(new Error(reply.error)) : item.resolve(reply.result); }
    catch (error) { process.stderr.write(`Bridge response error: ${error.message}\n`); }
  });
  const failed = error => { for (const item of pending.values()) { clearTimeout(item.timer); item.reject(error); } pending.clear(); };
  bridge.on('error', error => { process.stderr.write(`Backend start failed: ${error.message}\n`); failed(error); }); bridge.on('exit', () => failed(new Error('调试后端已退出')));
}
function call(action, params) {
  if (!bridge || bridge.exitCode !== null || bridge.killed) return Promise.reject(new Error('调试后端不可用'));
  return new Promise((resolve, reject) => {
    const timeout = action === 'remote-download' ? 5 * 60 * 60 * 1000 : 150000;
    const id = ++sequence, timer = setTimeout(() => { pending.delete(id); reject(new Error('调试后端响应超时')); }, timeout);
    pending.set(id, { resolve, reject, timer });
    bridge.stdin.write(JSON.stringify({ id, action, params }) + '\n', error => { if (error && pending.has(id)) { clearTimeout(timer); pending.delete(id); reject(error); } });
  });
}
ipcMain.handle('redebug:call', (_event, action, params) => call(action, params));
ipcMain.handle('redebug:defaultDirectory', () => process.env.REDEBUG_RECORDINGS || join(app.getPath('home'), '.redebug', 'recordings'));
ipcMain.handle('redebug:directory', async () => { const result = await dialog.showOpenDialog({ properties: ['openDirectory', 'createDirectory'] }); return result.canceled ? null : result.filePaths[0]; });
app.whenReady().then(() => {
  startBridge();
  const window = new BrowserWindow({ width: 1360, height: 850, minWidth: 960, minHeight: 640, backgroundColor: '#111820', webPreferences: { preload: join(__dirname, 'preload.cjs'), contextIsolation: true, nodeIntegration: false, sandbox: true } });
  window.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  window.webContents.on('will-navigate', event => event.preventDefault());
  window.loadFile(join(__dirname, 'dist', 'index.html'));
});
app.on('window-all-closed', () => { if (bridge) bridge.kill(); app.quit(); });
