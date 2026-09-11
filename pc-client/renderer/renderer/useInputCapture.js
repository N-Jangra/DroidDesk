import { useCallback, useEffect, useRef } from 'react';

/**
 * Captures pointer and keyboard events and forwards them to the Android device.
 *
 * USB mode:  events sent via ADB IPC (window.dex.sendInput)
 * Wi-Fi mode: events sent over a WebSocket opened directly to ws://host:inputPort
 *
 * Also tracks mouse position so the caller can render a cursor overlay.
 */
export function useInputCapture({ enabled, connected, containerRef, mapToStream, usbMode, host, inputPort, onCursorMove, onLatency }) {
  const lastPos = useRef({ x: 0, y: 0 });
  const moveThrottle = useRef(0);
  const isDragging = useRef(false);
  const wsRef = useRef(null);
  const onLatencyRef = useRef(onLatency);
  onLatencyRef.current = onLatency;

  // Open/close the input WebSocket for Wi-Fi mode — use `connected` so the socket
  // stays open even when input events are disabled (needed for ping/pong).
  useEffect(() => {
    if (!connected || usbMode || !host || !inputPort) return;
    const ws = new WebSocket(`ws://${host}:${inputPort}`);
    ws.onopen = () => {
      console.log('[InputWS] open — sending first ping');
      try {
        ws.send(JSON.stringify({ type: 'ping', timestamp: Date.now() }));
      } catch (_) {}
    };
    ws.onerror = (e) => { console.warn('[InputWS] error', e); };
    ws.onmessage = (ev) => {
      console.log('[InputWS] message', typeof ev.data, ev.data);
      if (!ev.data) return;
      try {
        const payload = typeof ev.data === 'string' ? JSON.parse(ev.data) : null;
        if (payload?.type === 'pong' && typeof payload.timestamp === 'number') {
          const latency = Math.max(0, Date.now() - payload.timestamp);
          console.log('[InputWS] pong latency', latency);
          onLatencyRef.current?.(latency);
        }
      } catch (_) {
        // ignore
      }
    };
    ws.onclose = (e) => { console.log('[InputWS] closed', e.code, e.reason); if (wsRef.current === ws) wsRef.current = null; };
    wsRef.current = ws;
    return () => {
      wsRef.current = null;
      ws.onmessage = null;
      if (ws.readyState !== WebSocket.CLOSED) ws.close();
    };
  }, [connected, usbMode, host, inputPort]);

  const send = useCallback((ev) => {
    if (usbMode) {
      // USB: send via ADB IPC
      window.dex?.sendInput?.(ev)?.catch?.(() => {});
    } else {
      // Wi-Fi: send directly over WebSocket
      const ws = wsRef.current;
      if (ws?.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify(ev));
      }
    }
  }, [usbMode]);

  const sendControl = useCallback((payload) => {
    if (usbMode) return;
    const ws = wsRef.current;
    if (ws?.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(payload));
    }
  }, [usbMode]);

  const attach = useCallback(() => {
    const el = containerRef.current;
    if (!el || !enabled) return;

    const onPointerDown = (e) => {
      e.preventDefault();
      el.setPointerCapture(e.pointerId);
      const pos = mapToStream(e.clientX, e.clientY);
      lastPos.current = pos;
      isDragging.current = true;
      send({ type: 'tap', x: Math.round(pos.x), y: Math.round(pos.y) });
    };

    const onPointerMove = (e) => {
      e.preventDefault();
      const pos = mapToStream(e.clientX, e.clientY);
      // Always update cursor overlay
      onCursorMove?.(pos);

      if (!isDragging.current) return;
      const now = Date.now();
      if (now - moveThrottle.current < 16) return; // ~60 fps
      moveThrottle.current = now;
      send({
        type: 'swipe',
        x1: Math.round(lastPos.current.x),
        y1: Math.round(lastPos.current.y),
        x2: Math.round(pos.x),
        y2: Math.round(pos.y),
        dur: 50,
      });
      lastPos.current = pos;
    };

    const onPointerUp = (e) => {
      e.preventDefault();
      isDragging.current = false;
      try { el.releasePointerCapture(e.pointerId); } catch (_) {}
    };

    const onPointerLeave = () => {
      isDragging.current = false;
      onCursorMove?.(null); // hide cursor when leaving
    };

    const onKeyDown = (e) => {
      e.preventDefault();
      // Printable single chars — use `input text` for reliable text entry
      if (e.key.length === 1 && !e.ctrlKey && !e.metaKey && !e.altKey) {
        send({ type: 'text', text: e.key });
        return;
      }
      const code = androidKeyCode(e);
      if (code != null) send({ type: 'key', keycode: code, down: true });
    };

    const onKeyUp = (e) => {
      e.preventDefault();
      if (e.key.length === 1 && !e.ctrlKey && !e.metaKey && !e.altKey) return; // handled on keydown
      const code = androidKeyCode(e);
      if (code != null) send({ type: 'key', keycode: code, down: false });
    };

    el.setAttribute('tabIndex', '0');
    el.addEventListener('pointerdown',  onPointerDown,  true);
    el.addEventListener('pointermove',  onPointerMove,  true);
    el.addEventListener('pointerup',    onPointerUp,    true);
    el.addEventListener('pointercancel', onPointerUp,   true);
    el.addEventListener('pointerleave', onPointerLeave, true);
    el.addEventListener('keydown',      onKeyDown,      true);
    el.addEventListener('keyup',        onKeyUp,        true);

    return () => {
      el.removeEventListener('pointerdown',  onPointerDown,  true);
      el.removeEventListener('pointermove',  onPointerMove,  true);
      el.removeEventListener('pointerup',    onPointerUp,    true);
      el.removeEventListener('pointercancel', onPointerUp,   true);
      el.removeEventListener('pointerleave', onPointerLeave, true);
      el.removeEventListener('keydown',      onKeyDown,      true);
      el.removeEventListener('keyup',        onKeyUp,        true);
    };
  }, [enabled, containerRef, mapToStream, send, onCursorMove]);

  return { attach, sendControl };
}

// Map browser KeyboardEvent to Android KeyEvent keycode
function androidKeyCode(e) {
  const map = {
    Backspace: 67, Enter: 66,  Tab: 61,  Escape: 111, ' ': 62,
    ArrowLeft: 21, ArrowUp: 19, ArrowRight: 22, ArrowDown: 20,
    Home: 122, End: 123, Delete: 112, PageUp: 92, PageDown: 93,
    F1: 131, F2: 132, F3: 133, F4: 134, F5: 135, F6: 136,
    F7: 137, F8: 138, F9: 139, F10: 140, F11: 141, F12: 142,
    // Modifier keys (send as keyevents so Android can use Ctrl+C etc.)
    Control: 113, Shift: 59, Alt: 57, Meta: 117,
    CapsLock: 115, VolumeUp: 24, VolumeDown: 25,
  };
  if (map[e.key] != null) return map[e.key];
  // Ctrl/Meta combos → forward as keycode
  if ((e.ctrlKey || e.metaKey) && e.key.length === 1) {
    const c = e.key.toLowerCase().charCodeAt(0);
    if (c >= 97 && c <= 122) return 29 + (c - 97); // KEYCODE_A..Z
  }
  return null;
}
