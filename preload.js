const { contextBridge, ipcRenderer, webUtils } = require('electron');
contextBridge.exposeInMainWorld('cod', {
  pick: () => ipcRenderer.invoke('pick'),
  filePath: f => webUtils.getPathForFile(f),
  run: (f, fx) => ipcRenderer.invoke('run', f, fx),
  upload: (items, opts) => ipcRenderer.invoke('upload', items, opts),
  resume: a => ipcRenderer.invoke('resume', a),
  stop: () => ipcRenderer.invoke('stop'),
  logs: () => ipcRenderer.invoke('logs'),
  chromeLogin: () => ipcRenderer.invoke('chrome-login'),
  loginMsg: cb => ipcRenderer.on('loginmsg', (_, v) => cb(v)),
  folder: () => ipcRenderer.invoke('folder'),
  suno: () => ipcRenderer.invoke('suno'),
  external: () => ipcRenderer.invoke('external'),
  copy: p => ipcRenderer.invoke('copy', p),
  status: cb => ipcRenderer.on('status', (_, v) => cb(v)),
  pause: cb => ipcRenderer.on('pause', (_, v) => cb(v))
});
