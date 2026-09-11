const { app, BrowserWindow, ipcMain } = require('electron');
const path = require('path');
const { execFile } = require('child_process');
const fs = require('fs');
const os = require('os');

// Enable WebCodecs API (required for H.264 hardware decoding in Electron renderer)
app.commandLine.appendSwitch('enable-blink-features', 'WebCodecs');
// Allow connections to phone's local WebSocket server
app.commandLine.appendSwitch('disable-web-security');

let mainWindow;

const VIDEO_PORT = 7110;
const INPUT_PORT = 7111;

// Find adb binary — Electron's exec() has a stripped PATH so we search common locations
function findAdb() {
  const candidates = [
    'adb', // on PATH (Linux/Mac if installed system-wide)
  ];

  if (process.platform === 'linux') {
    candidates.push(
      '/usr/bin/adb',
      '/usr/local/bin/adb',
      path.join(os.homedir(), 'Android/Sdk/platform-tools/adb'),
      path.join(os.homedir(), '.android/sdk/platform-tools/adb'),
      '/opt/android-sdk/platform-tools/adb',
      '/usr/lib/android-sdk/platform-tools/adb',
    );
  } else if (process.platform === 'darwin') {
    candidates.push(
      '/usr/local/bin/adb',
      '/opt/homebrew/bin/adb',
      path.join(os.homedir(), 'Library/Android/sdk/platform-tools/adb'),
    );
  } else if (process.platform === 'win32') {
    candidates.push(
      path.join(os.homedir(), 'AppData/Local/Android/Sdk/platform-tools/adb.exe'),
      'C:\\Android\\platform-tools\\adb.exe',
    );
  }

  for (const p of candidates) {
    try {
      if (p === 'adb') continue; // handled by execFile with env PATH
      if (fs.existsSync(p)) return p;
    } catch (_) {}
  }
  return 'adb'; // fall back to PATH lookup by execFile
}

function runAdb(args) {
  const adbPath = findAdb();
  return new Promise((resolve, reject) => {
    // Use execFile (safer, avoids shell injection) with augmented PATH
    const env = {
      ...process.env,
      PATH: [
        process.env.PATH || '',
        '/usr/local/bin',
        '/usr/bin',
        path.join(os.homedir(), 'Android/Sdk/platform-tools'),
        path.join(os.homedir(), '.android/sdk/platform-tools'),
        path.join(os.homedir(), 'Library/Android/sdk/platform-tools'),
      ].join(path.delimiter),
    };

    execFile(adbPath, args, { env, timeout: 8000 }, (err, stdout, stderr) => {
      if (err) {
        const msg = stderr?.trim() || err.message;
        reject(new Error(msg));
      } else {
        resolve(stdout.trim());
      }
    });
  });
}

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1280,
    height: 800,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
    },
  });

  const htmlPath = path.join(__dirname, '../dist/index.html');
  mainWindow.loadFile(htmlPath).catch(() => {
    mainWindow.loadFile(path.join(__dirname, '../renderer/index.html'));
  });
  mainWindow.on('closed', () => { mainWindow = null; });
}

// Check if adb is available and a device is connected
ipcMain.handle('check-adb', async () => {
  try {
    const out = await runAdb(['devices']);
    // "List of devices attached\nXXXXX\tdevice" means a device is connected
    const lines = out.split('\n').slice(1).filter(l => l.trim());
    const connected = lines.some(l => l.includes('\tdevice'));
    if (!connected) {
      return { ok: false, error: 'No device connected via USB (make sure USB Debugging is enabled)' };
    }
    return { ok: true, devices: lines };
  } catch (e) {
    return { ok: false, error: `ADB not found or failed: ${e.message}` };
  }
});

ipcMain.handle('setup-usb', async (_, opts) => {
  const videoPort = opts?.videoPort ?? VIDEO_PORT;
  const inputPort = opts?.inputPort ?? INPUT_PORT;
  const audioPort = opts?.audioPort ?? 7112;
  try {
    // First verify ADB works and a device is connected
    const check = await runAdb(['devices']);
    const lines = check.split('\n').slice(1).filter(l => l.trim());
    const connected = lines.some(l => l.includes('\tdevice'));
    if (!connected) {
      return { ok: false, error: 'No device found — connect phone via USB and enable USB Debugging' };
    }

    // Remove any existing forwards to avoid "already in use" errors
    try { await runAdb(['forward', '--remove', `tcp:${videoPort}`]); } catch (_) {}
    try { await runAdb(['forward', '--remove', `tcp:${inputPort}`]); } catch (_) {}
    try { await runAdb(['forward', '--remove', `tcp:${audioPort}`]); } catch (_) {}

    await runAdb(['forward', `tcp:${videoPort}`, `tcp:${videoPort}`]);
    await runAdb(['forward', `tcp:${inputPort}`, `tcp:${inputPort}`]);
    await runAdb(['forward', `tcp:${audioPort}`, `tcp:${audioPort}`]);
    return { ok: true };
  } catch (e) {
    return { ok: false, error: e.message };
  }
});

ipcMain.handle('send-input', async (_, ev) => {
  try {
    if (ev.type === 'tap') {
      const x = Math.round(ev.x);
      const y = Math.round(ev.y);
      if (!Number.isFinite(x) || !Number.isFinite(y)) return { ok: false, error: 'invalid coords' };
      await runAdb(['shell', 'input', 'tap', String(x), String(y)]);
    } else if (ev.type === 'key') {
      const code = parseInt(ev.keycode, 10);
      if (!Number.isFinite(code)) return { ok: false, error: 'invalid keycode' };
      if (ev.down === false) return { ok: true };
      await runAdb(['shell', 'input', 'keyevent', String(code)]);
    } else if (ev.type === 'swipe') {
      const x1 = Math.round(ev.x1);
      const y1 = Math.round(ev.y1);
      const x2 = Math.round(ev.x2);
      const y2 = Math.round(ev.y2);
      const dur = Math.max(50, ev.dur ?? 50);
      if ([x1, y1, x2, y2].some((n) => !Number.isFinite(n))) return { ok: false, error: 'invalid coords' };
      await runAdb(['shell', 'input', 'swipe', String(x1), String(y1), String(x2), String(y2), String(dur)]);
    }
    return { ok: true };
  } catch (e) {
    return { ok: false, error: e.message };
  }
});

ipcMain.handle('ping-usb', async () => {
  const t = Date.now();
  try {
    await runAdb(['shell', 'echo', 'ping']);
    return { ok: true, latency: Date.now() - t };
  } catch (e) {
    return { ok: false, error: e.message };
  }
});

app.whenReady().then(createWindow);
app.on('window-all-closed', () => app.quit());
app.on('activate', () => { if (BrowserWindow.getAllWindows().length === 0) createWindow(); });
