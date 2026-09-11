import { useRef, useCallback } from 'react';

/**
 * Connects to the Android audio WebSocket and plays raw PCM via WebAudio.
 * Format: 16-bit signed LE, 44100 Hz, stereo (matches AudioCapture.kt constants).
 */
export function useAudioStream() {
  const wsRef = useRef(null);
  const ctxRef = useRef(null);
  const nextPlayTimeRef = useRef(0);

  const SAMPLE_RATE = 44100;
  const CHANNELS = 2;
  const BYTES_PER_SAMPLE = 2; // 16-bit

  const connect = useCallback((url) => {
    if (wsRef.current) return;

    // Create AudioContext lazily (must be after user gesture in some browsers,
    // but Electron allows it freely)
    if (!ctxRef.current) {
      ctxRef.current = new AudioContext({ sampleRate: SAMPLE_RATE, latencyHint: 'interactive' });
    }
    const ctx = ctxRef.current;
    if (ctx.state === 'suspended') ctx.resume();
    nextPlayTimeRef.current = ctx.currentTime;

    const ws = new WebSocket(url);
    ws.binaryType = 'arraybuffer';
    wsRef.current = ws;

    ws.onmessage = (ev) => {
      if (!ev.data) return;
      const raw = new DataView(ev.data);
      const sampleCount = raw.byteLength / (BYTES_PER_SAMPLE * CHANNELS);
      if (sampleCount < 1) return;

      // Convert interleaved 16-bit LE → float32 per channel
      const left = new Float32Array(sampleCount);
      const right = new Float32Array(sampleCount);
      for (let i = 0; i < sampleCount; i++) {
        const offset = i * BYTES_PER_SAMPLE * CHANNELS;
        left[i]  = raw.getInt16(offset,     true) / 32768;
        right[i] = raw.getInt16(offset + 2, true) / 32768;
      }

      const buf = ctx.createBuffer(CHANNELS, sampleCount, SAMPLE_RATE);
      buf.copyToChannel(left,  0);
      buf.copyToChannel(right, 1);

      const src = ctx.createBufferSource();
      src.buffer = buf;
      src.connect(ctx.destination);

      // Schedule playback to avoid gaps/glitches
      const now = ctx.currentTime;
      const startAt = Math.max(now + 0.02, nextPlayTimeRef.current);
      src.start(startAt);
      nextPlayTimeRef.current = startAt + buf.duration;
    };

    ws.onerror = () => {};
    ws.onclose = () => { if (wsRef.current === ws) wsRef.current = null; };
  }, []);

  const disconnect = useCallback(() => {
    const ws = wsRef.current;
    wsRef.current = null;
    if (ws && ws.readyState !== WebSocket.CLOSED) ws.close();
    // Don't close AudioContext — reuse it on reconnect
  }, []);

  return { connect, disconnect };
}
