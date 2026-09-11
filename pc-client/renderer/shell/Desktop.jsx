import React, { useEffect, useRef, useState } from 'react';
import VideoPlayer from '../renderer/VideoPlayer';
import './Desktop.css';

const MODE_USB = 'usb';
const MODE_NETWORK = 'network';
const AUDIO_OPTIONS = [
  { value: 'mobile', label: 'Mobile only' },
  { value: 'pc', label: 'PC only' },
  { value: 'both', label: 'Both' },
];

export default function Desktop() {
  const [mode, setMode] = useState(MODE_NETWORK);
  const [host, setHost] = useState('');
  const [videoPort, setVideoPort] = useState(7110);
  const [inputPort, setInputPort] = useState(7111);
  const [audioPort, setAudioPort] = useState(7112);
  const [activeHost, setActiveHost] = useState(null);
  const [activeVideoPort, setActiveVideoPort] = useState(7110);
  const [activeAudioPort, setActiveAudioPort] = useState(7112);
  const [streamStatus, setStreamStatus] = useState('idle');
  const [usbState, setUsbState] = useState('idle');
  const [usbError, setUsbError] = useState('');
  const [audioRoute, setAudioRoute] = useState(AUDIO_OPTIONS[2].value);
  const [inputEnabled, setInputEnabled] = useState(true);
  const [latency, setLatency] = useState(null);
  const [audioMenuOpen, setAudioMenuOpen] = useState(false);
  const [isFullscreen, setIsFullscreen] = useState(false);
  const audioMenuRef = useRef(null);

  const isUsb = mode === MODE_USB;
  const isConnected = streamStatus === 'connected';
  const isAttempting = activeHost !== null;

  // Track fullscreen state
  useEffect(() => {
    const onChange = () => setIsFullscreen(!!document.fullscreenElement);
    document.addEventListener('fullscreenchange', onChange);
    return () => document.removeEventListener('fullscreenchange', onChange);
  }, []);

  // F11 toggles fullscreen
  useEffect(() => {
    const onKey = (e) => {
      if (e.key === 'F11') {
        e.preventDefault();
        if (!document.fullscreenElement) {
          document.documentElement.requestFullscreen().catch(() => {});
        } else {
          document.exitFullscreen().catch(() => {});
        }
      }
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, []);

  useEffect(() => {
    if (!audioMenuOpen) return undefined;
    const handleClick = (event) => {
      if (audioMenuRef.current?.contains(event.target)) return;
      setAudioMenuOpen(false);
    };
    const handleKey = (event) => {
      if (event.key === 'Escape') setAudioMenuOpen(false);
    };
    document.addEventListener('mousedown', handleClick);
    document.addEventListener('keydown', handleKey);
    return () => {
      document.removeEventListener('mousedown', handleClick);
      document.removeEventListener('keydown', handleKey);
    };
  }, [audioMenuOpen]);

  useEffect(() => {
    if (!isConnected) setAudioMenuOpen(false);
  }, [isConnected]);

  useEffect(() => {
    if (!isConnected) setLatency(null);
  }, [isConnected]);

  const onSetupUsb = async () => {
    if (!window.dex?.setupUsb) {
      setUsbState('err');
      setUsbError('dex bridge not available — rebuild the app');
      return;
    }
    setUsbState('pending');
    setUsbError('');
    const r = await window.dex.setupUsb({ videoPort, inputPort, audioPort });
    if (r.ok) {
      setUsbState('ok');
    } else {
      setUsbState('err');
      setUsbError(r.error || 'Unknown ADB error');
    }
  };

  const onConnect = () => {
    const h = isUsb ? 'localhost' : host.trim();
    if (!h) return;
    setStreamStatus('idle');
    setActiveHost(h);
    setActiveVideoPort(videoPort);
    setActiveAudioPort(audioPort);
  };

  const onDisconnect = () => {
    setActiveHost(null);
    setActiveVideoPort(videoPort);
    setActiveAudioPort(audioPort);
    setStreamStatus('idle');
    setInputEnabled(true);
  };

  const onStatusChange = (s) => setStreamStatus(s);

  const canConnect = isUsb ? usbState === 'ok' : host.trim().length >= 7;
  const latencyDisplay = latency !== null ? `${latency} ms` : '—';
  const audioLabel = audioRoute === 'pc'
    ? 'PC only'
    : audioRoute === 'mobile'
      ? 'Mobile only'
      : 'Both';

  // Header autohides only in fullscreen
  const headerAutohide = isConnected && isFullscreen;

  return (
    <div className={`desktop${isFullscreen ? ' desktop-fullscreen' : ''}`}>
      {headerAutohide && <div className="header-trigger" />}
      <header className={`desktop-header${headerAutohide ? ' desktop-header-autohide' : ''}`}>
        <div className="header-top">
          <span className="title">DroidDesk</span>
          <button
            type="button"
            className="btn-fullscreen"
            onClick={() => {
              if (!document.fullscreenElement) {
                document.documentElement.requestFullscreen().catch(() => {});
              } else {
                document.exitFullscreen().catch(() => {});
              }
            }}
            title={isFullscreen ? 'Exit fullscreen (F11)' : 'Fullscreen (F11)'}
          >
            {isFullscreen ? '⛶' : '⛶'}
          </button>
        </div>

        {isConnected ? (
          <div className="connect-bar" ref={audioMenuRef}>
            <span className="status">
              Connected via {isUsb ? 'USB' : activeHost}
            </span>
            {/* Ping badge */}
            <div className="toolbar-badge" title={latency !== null ? `Round-trip ${latencyDisplay}` : 'Waiting for ping…'}>
              <span>⚡</span>
              <span>{latencyDisplay}</span>
            </div>
            {/* Audio toggle */}
            <div className="header-menu-wrap">
              <button
                type="button"
                className="toolbar-button"
                onClick={() => setAudioMenuOpen((open) => !open)}
                aria-expanded={audioMenuOpen}
              >
                Audio · {audioLabel}
              </button>
              {audioMenuOpen && (
                <div className="toolbar-panel">
                  <label>
                    <span>Audio output</span>
                    <select value={audioRoute} onChange={(e) => setAudioRoute(e.target.value)}>
                      {AUDIO_OPTIONS.map((opt) => (
                        <option key={opt.value} value={opt.value}>{opt.label}</option>
                      ))}
                    </select>
                  </label>
                </div>
              )}
            </div>
            {/* Input toggle */}
            <button
              type="button"
              className={`toolbar-button${inputEnabled ? ' toolbar-button-active' : ''}`}
              onClick={() => setInputEnabled((v) => !v)}
              title={inputEnabled ? 'Disable mouse & keyboard input' : 'Enable mouse & keyboard input'}
            >
              {inputEnabled ? 'Input: On' : 'Input: Off'}
            </button>
            <div className="connect-bar-spacer" />
            <button type="button" className="btn-setup" onClick={onDisconnect}>
              Disconnect
            </button>
          </div>
        ) : (
          <div className="connect-bar">
            <label className="mode-toggle">
              <input type="radio" name="mode" checked={!isUsb}
                onChange={() => { setMode(MODE_NETWORK); setUsbState('idle'); setActiveHost(null); }} />
              Wi-Fi
            </label>
            <label className="mode-toggle">
              <input type="radio" name="mode" checked={isUsb}
                onChange={() => { setMode(MODE_USB); setUsbState('idle'); setActiveHost(null); }} />
              USB
            </label>

            <input
              type="number"
              value={videoPort}
              onChange={(e) => { setVideoPort(parseInt(e.target.value, 10) || 7110); setUsbState('idle'); }}
              placeholder="Video port"
              min="1024" max="65535"
              style={{ width: '80px' }}
              title="Video port (default 7110)"
            />
            <input
              type="number"
              value={inputPort}
              onChange={(e) => { setInputPort(parseInt(e.target.value, 10) || 7111); setUsbState('idle'); }}
              placeholder="Input port"
              min="1024" max="65535"
              style={{ width: '80px' }}
              title="Input port (default 7111)"
            />
            <input
              type="number"
              value={audioPort}
              onChange={(e) => { setAudioPort(parseInt(e.target.value, 10) || 7112); setUsbState('idle'); }}
              placeholder="Audio port"
              min="1024" max="65535"
              style={{ width: '80px' }}
              title="Audio port (default 7112)"
            />

            {isUsb ? (
              <>
                <button
                  type="button"
                  className={`btn-setup${usbState === 'ok' ? ' btn-ok' : ''}`}
                  onClick={onSetupUsb}
                  disabled={usbState === 'pending'}
                >
                  {usbState === 'pending' ? 'Checking…' : usbState === 'ok' ? '✓ USB ready' : 'Setup USB'}
                </button>
                {usbState === 'err' && <span className="usb-err">{usbError}</span>}
              </>
            ) : (
              <input
                type="text"
                value={host}
                onChange={(e) => setHost(e.target.value)}
                onKeyDown={(e) => e.key === 'Enter' && canConnect && onConnect()}
                placeholder="Phone IP  e.g. 192.168.1.5"
              />
            )}

            {isAttempting && streamStatus === 'connecting' ? (
              <button disabled>Connecting…</button>
            ) : isAttempting && streamStatus === 'error' ? (
              <button onClick={onConnect}>Retry</button>
            ) : (
              <button onClick={onConnect} disabled={!canConnect}>Connect</button>
            )}
          </div>
        )}
      </header>

      <main className={`desktop-main${isConnected ? ' desktop-main-connected' : ''}`}>
        {!isAttempting && (
          <div className="hint-box">
            <p>
              <strong>Wi-Fi (easiest):</strong> Start streaming on your phone → the app shows
              the IP → enter it above → Connect. Phone and PC must be on the same Wi-Fi.
            </p>
            <p>
              <strong>USB:</strong> Connect phone via USB with USB Debugging on →
              click <em>Setup USB</em> → Connect. Requires ADB on this PC.
            </p>
            {isUsb && usbState === 'err' && (
              <p className="hint-err">
                <strong>ADB troubleshooting:</strong><br />
                • Linux: <code>sudo apt install adb</code><br />
                • Or download Android Platform Tools from developer.android.com<br />
                • Enable USB Debugging: Settings → Developer Options → USB Debugging<br />
                • Accept the debug dialog on your phone<br />
                • Verify in terminal: <code>adb devices</code> (should list your device)<br />
                <em>{usbError}</em>
              </p>
            )}
          </div>
        )}

        <VideoPlayer
          host={activeHost}
          port={activeVideoPort}
          inputPort={inputPort}
          audioPort={activeAudioPort}
          usbMode={isUsb}
          onStatusChange={onStatusChange}
          screenMode="duplicate"
          audioRoute={audioRoute}
          onLatencyChange={(val) => setLatency(val)}
          inputEnabled={inputEnabled}
        />

      </main>
    </div>
  );
}
