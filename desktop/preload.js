// © 2026 Стразия (Strazia). Все права защищены.
// Тот же мост, что в Android (AndroidBridge), но для Windows.
'use strict';
const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('StraziaDesktop', true);
contextBridge.exposeInMainWorld('AndroidBridge', {
  save: (name, mime, b64) => ipcRenderer.sendSync('save', name, mime, b64),
  shareLast: () => ipcRenderer.send('showLast'),
  openLast: () => ipcRenderer.send('openLast'),
  shareRecent: (n, subject) => ipcRenderer.send('mailRecent', n, subject),
  copy: text => ipcRenderer.send('copy', text),
  version: () => ipcRenderer.sendSync('version'),
  dpi: () => 0 // на компьютере точный размер — через калибровку по банковской карте
});
