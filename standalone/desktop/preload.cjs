const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('redebug', {
  call: (action, params) => ipcRenderer.invoke('redebug:call', action, params),
  chooseDirectory: () => ipcRenderer.invoke('redebug:directory'),
  defaultDirectory: () => ipcRenderer.invoke('redebug:defaultDirectory')
});
