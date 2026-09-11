import React, { useEffect, useRef, useState, useCallback } from 'react';
import { useVideoStream } from './useVideoStream';
import { useInputCapture } from './useInputCapture';
import { useAudioStream } from './useAudioStream';
import './VideoPlayer.css';

export default function VideoPlayer({ host, port = 7110, inputPort = 7111, audioPort = 7112, usbMode = false, onStatusChange, screenMode = 'duplicate', audioRoute = 'both', onLatencyChange, inputEnabled = true }) {
  const canvasRef = useRef(null);
  const containerRef = useRef(null);
  const [status, setStatus] = useState('idle');
  const [streamDims, setStreamDims] = useState({ width: 1280, height: 720 });
  const [cursor, setCursor] = useState(null);
  const [measuredLatency, setMeasuredLatency] = useState(null);

  const onStatusRef = useRef(onStatusChange);
  onStatusRef.current = onStatusChange;
  const handleStatus = useCallback((s) => {
    setStatus(s);
    onStatusRef.current?.(s);
  }, []);

  const { connect, disconnect } = useVideoStream(canvasRef, handleStatus, setStreamDims);
  const { connect: connectAudio, disconnect: disconnectAudio } = useAudioStream();

  const mapToStream = useCallback((clientX, clientY) => {
    const el = containerRef.current;
    if (!el) return { x: 0, y: 0 };
    const r = el.getBoundingClientRect();
    const x = ((clientX - r.left) / r.width) * streamDims.width;
    const y = ((clientY - r.top) / r.height) * streamDims.height;
    return {
      x: Math.max(0, Math.min(streamDims.width, x)),
      y: Math.max(0, Math.min(streamDims.height, y)),
    };
  }, [streamDims]);

  const onCursorMove = useCallback((pos) => {
    if (!pos) { setCursor(null); return; }
    setCursor({
      left: (pos.x / streamDims.width) * 100,
      top: (pos.y / streamDims.height) * 100,
    });
  }, [streamDims]);

  const interactive = status === 'connected' && inputEnabled;
  const connected = status === 'connected';

  const handleLatency = useCallback((value) => {
    if (typeof value !== 'number' || Number.isNaN(value)) {
      return;
    }
    const rounded = Math.max(0, Math.round(value));
    setMeasuredLatency(rounded);
    onLatencyChange?.(rounded);
  }, [onLatencyChange]);

  const { attach: attachInput, sendControl } = useInputCapture({
    enabled: interactive,
    connected,
    containerRef,
    mapToStream,
    usbMode,
    host,
    inputPort,
    onCursorMove,
    onLatency: handleLatency,
  });

  useEffect(() => {
    if (!sendControl || !connected) return;
    sendControl({
      type: 'routing',
      screen: screenMode,
      audio: audioRoute,
    });
  }, [screenMode, audioRoute, sendControl, connected]);

  useEffect(() => {
    if (!connected) return;
    if (usbMode) {
      // USB: measure ADB round-trip latency
      let cancelled = false;
      const poll = async () => {
        if (cancelled) return;
        const r = await window.dex?.pingUsb?.();
        if (!cancelled && r?.ok && typeof r.latency === 'number') {
          handleLatency(r.latency);
        }
        if (!cancelled) window.setTimeout(poll, 2500);
      };
      poll();
      return () => { cancelled = true; };
    }
    // Wi-Fi: ping via input WebSocket (first ping sent from onopen in useInputCapture)
    const sendPing = () => {
      sendControl({ type: 'ping', timestamp: Date.now() });
    };
    const id = window.setInterval(sendPing, 2500);
    return () => window.clearInterval(id);
  }, [connected, usbMode, sendControl, handleLatency]);

  useEffect(() => {
    if (!host || !port) { disconnect(); disconnectAudio(); return; }
    connect(`ws://${host}:${port}`);
    connectAudio(`ws://${host}:${audioPort}`);
    return () => { disconnect(); disconnectAudio(); };
  }, [host, port, audioPort, connect, disconnect, connectAudio, disconnectAudio]);

  useEffect(() => {
    if (!interactive || !containerRef.current) return;
    const cleanup = attachInput();
    containerRef.current.focus();
    return () => { cleanup?.(); };
  }, [interactive, attachInput]);

  // The outer wrapper fills the available flex space and clips.
  // The inner container uses the real aspect-ratio so the canvas is never stretched.
  const aspectRatio = `${streamDims.width} / ${streamDims.height}`;

  return (
    <div className="video-wrapper">
      <div
        ref={containerRef}
        className={`video-player${interactive ? ' video-player-interactive' : ''}`}
        style={{ aspectRatio }}
      >
        <canvas
          ref={canvasRef}
          width={streamDims.width}
          height={streamDims.height}
          className="video-canvas"
        />

        {interactive && cursor && (
          <div
            className="video-cursor"
            style={{ left: `${cursor.left}%`, top: `${cursor.top}%` }}
          />
        )}

        <div className={`video-overlay status-${status}`}>
        {status === 'connecting' && 'Connecting…'}
        {status === 'connected' && ''}
        {status === 'error' && (
          usbMode
            ? 'Could not connect via USB — click Setup USB again'
            : `Could not connect to ${host}:${port} — is the phone showing the streaming screen?`
        )}
      </div>
    </div>
  </div>
);
}
