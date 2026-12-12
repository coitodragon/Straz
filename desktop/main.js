// © 2026 Стразия (Strazia). Все права защищены.
// Windows-оболочка: та же страница, что в Android-приложении (app/src/main/assets), открывается по адресу strazia://app/
'use strict';
const { app, BrowserWindow, protocol, net, ipcMain, clipboard, shell, Menu, session } = require('electron');
const path = require('path');
const fs = require('fs');
const { pathToFileURL } = require('url');

const WWW = path.join(__dirname, 'www');
protocol.registerSchemesAsPrivileged([
  { scheme: 'strazia', privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true } }
]);

if (!app.requestSingleInstanceLock()) { app.quit(); }
app.setAppUserModelId('ru.strazia.app');

let win = null;
let lastSaved = '';

function saveDir() {
  const d = path.join(app.getPath('downloads'), 'Strazia');
  fs.mkdirSync(d, { recursive: true });
  return d;
}
function safeName(n) {
  n = path.basename(String(n || 'file')).replace(/[<>:"/\\|?*\x00-\x1f]/g, '_').replace(/^\.+/, '').slice(0, 150);
  return n || 'file';
}
function uniquePath(dir, name) {
  const ext = path.extname(name), base = name.slice(0, name.length - ext.length);
  let p = path.join(dir, name), i = 2;
  while (fs.existsSync(p)) p = path.join(dir, `${base} (${i++})${ext}`);
  return p;
}

ipcMain.on('save', (e, name, mime, b64) => {
  try {
    const p = uniquePath(saveDir(), safeName(name));
    fs.writeFileSync(p, Buffer.from(String(b64 || ''), 'base64'));
    lastSaved = p;
    e.returnValue = 'ok';
  } catch (err) { e.returnValue = 'Не удалось сохранить: ' + err.message; }
});
ipcMain.on('showLast', () => { if (lastSaved) shell.showItemInFolder(lastSaved); else shell.openPath(saveDir()); });
ipcMain.on('copy', (e, t) => clipboard.writeText(String(t || '')));
ipcMain.on('version', e => { e.returnValue = app.getVersion(); });

function createWindow() {
  win = new BrowserWindow({
    width: 1280, height: 860, minWidth: 380, minHeight: 560,
    title: 'Стразия', backgroundColor: '#ffffff', show: false,
    icon: path.join(__dirname, 'icon.png'),
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true, sandbox: true, nodeIntegration: false,
      spellcheck: false, devTools: !app.isPackaged
    }
  });
  win.once('ready-to-show', () => { win.maximize(); win.show(); });
  // никаких переходов за пределы приложения; внешние ссылки — в браузер
  win.webContents.on('will-navigate', (e, url) => {
    if (!url.startsWith('strazia://app/')) { e.preventDefault(); if (/^(https|mailto):/.test(url)) shell.openExternal(url); }
  });
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^(https|mailto):/.test(url)) shell.openExternal(url);
    return { action: 'deny' };
  });
  // «Сохранить как…» для обычных ссылок-скачиваний (если вдруг сработает не мост)
  session.defaultSession.on('will-download', (e, item) => {
    item.setSavePath(uniquePath(saveDir(), safeName(item.getFilename())));
    item.once('done', (ev, state) => { if (state === 'completed') lastSaved = item.getSavePath(); });
  });
  win.loadURL('strazia://app/index.html');
}

app.on('second-instance', () => { if (win) { if (win.isMinimized()) win.restore(); win.focus(); } });

app.whenReady().then(() => {
  Menu.setApplicationMenu(null);
  session.defaultSession.setPermissionRequestHandler((wc, perm, cb) => cb(perm === 'clipboard-sanitized-write'));
  protocol.handle('strazia', req => {
    const u = new URL(req.url);
    let rel = decodeURIComponent(u.pathname).replace(/^\/+/, '') || 'index.html';
    const file = path.normalize(path.join(WWW, rel));
    if (u.hostname !== 'app' || !file.startsWith(WWW + path.sep) || !fs.existsSync(file)) {
      return new Response('Not found', { status: 404 });
    }
    return net.fetch(pathToFileURL(file).toString());
  });
  createWindow();
});

app.on('window-all-closed', () => app.quit());
