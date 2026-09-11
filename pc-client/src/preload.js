const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('dex', {
  config: {
    videoPort: 7110,
    inputPort: 7111,
    defaultHost: 'localhost',
  },
  checkAdb: () => ipcRenderer.invoke('check-adb'),
  setupUsb: (opts) => ipcRenderer.invoke('setup-usb', opts),
  sendInput: (ev) => ipcRenderer.invoke('send-input', ev),
  pingUsb: () => ipcRenderer.invoke('ping-usb'),
});
