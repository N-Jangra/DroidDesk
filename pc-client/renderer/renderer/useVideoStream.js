import { useRef, useCallback } from 'react';

/**
 * WebSocket (binary H.264 Annex B) + WebCodecs VideoDecoder → canvas.
 *
 * Android sends:
 *   1. On connect: SPS+PPS only (codec config, 30 bytes) — use to init decoder
 *   2. Every IDR (keyframe): SPS+PPS+IDR prepended together — decode as 'key'
 *   3. P-frames: NAL type 1 only — decode as 'delta'
 */
export function useVideoStream(canvasRef, onStatus, onStreamDims) {
  const wsRef = useRef(null);
  const decoderRef = useRef(null);  // null | 'initializing' | VideoDecoder
  const onStatusRef = useRef(onStatus);
  onStatusRef.current = onStatus;
  const onStreamDimsRef = useRef(onStreamDims);
  onStreamDimsRef.current = onStreamDims;
  const pendingRef = useRef([]); // EncodedVideoChunks queued while decoder initializes
  // Last known stream dims — used by decoder output to size the drawImage call
  const streamDimsRef = useRef({ width: 1280, height: 720 });

  // Build avc1.PPCCLL codec string from SPS NAL bytes (includes NAL header byte).
  function spsToCodecString(spsNal) {
    if (!spsNal || spsNal.length < 4) return 'avc1.42001f';
    const p = spsNal[1].toString(16).padStart(2, '0');
    const c = spsNal[2].toString(16).padStart(2, '0');
    const l = spsNal[3].toString(16).padStart(2, '0');
    return `avc1.${p}${c}${l}`;
  }


  // Find the first NAL unit of the given type in an Annex B chunk.
  // Returns the slice starting at the NAL header byte (after start code), or null.
  function findNal(chunk, targetType) {
    for (let i = 0; i < chunk.length - 4; i++) {
      if (chunk[i] === 0 && chunk[i + 1] === 0) {
        let skip = 0;
        if (chunk[i + 2] === 1) skip = 3;
        else if (chunk[i + 2] === 0 && chunk[i + 3] === 1) skip = 4;
        else continue;
        const nalStart = i + skip;
        if (nalStart < chunk.length && (chunk[nalStart] & 0x1F) === targetType) {
          return chunk.slice(nalStart);
        }
        i = nalStart - 1; // advance past start code
      }
    }
    return null;
  }

  function hasNalType(chunk, type) {
    return !!findNal(chunk, type);
  }

  // Parse coded width/height from a raw SPS NAL (starting at NAL header byte 0x67).
  // Uses a minimal Exp-Golomb bitstream reader.
  function parseSpsSize(spsNal) {
    try {
      // Skip NAL header byte, then RBSP de-emulation is not needed for just reading dims.
      // SPS RBSP: profile_idc(8), constraint_flags(8), level_idc(8), seq_param_set_id(ue)
      // then optionally chroma_format_idc etc., then pic_width_in_mbs_minus1(ue), pic_height_in_map_units_minus1(ue)
      let bitPos = 8; // skip NAL header
      const bits = spsNal;
      const totalBits = bits.length * 8;

      function readBit() {
        if (bitPos >= totalBits) return 0;
        const b = (bits[bitPos >> 3] >> (7 - (bitPos & 7))) & 1;
        bitPos++;
        return b;
      }
      function readBits(n) {
        let v = 0;
        for (let i = 0; i < n; i++) v = (v << 1) | readBit();
        return v;
      }
      function readUE() { // Exp-Golomb unsigned
        let lz = 0;
        while (readBit() === 0 && lz < 32) lz++;
        return lz === 0 ? 0 : ((1 << lz) - 1) + readBits(lz);
      }
      function readSE() { // Exp-Golomb signed
        const v = readUE();
        return v & 1 ? (v + 1) >> 1 : -(v >> 1);
      }

      const profileIdc = readBits(8);
      readBits(8); // constraint flags
      readBits(8); // level idc
      readUE();    // seq_parameter_set_id

      if ([100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135].includes(profileIdc)) {
        const chromaFmtIdc = readUE();
        if (chromaFmtIdc === 3) readBit(); // separate_colour_plane_flag
        readUE(); // bit_depth_luma_minus8
        readUE(); // bit_depth_chroma_minus8
        readBit(); // qpprime_y_zero_transform_bypass_flag
        if (readBit()) { // seq_scaling_matrix_present_flag
          const n = chromaFmtIdc !== 3 ? 8 : 12;
          for (let i = 0; i < n; i++) {
            if (readBit()) { // seq_scaling_list_present_flag
              const sz = i < 6 ? 16 : 64;
              let lastScale = 8, nextScale = 8;
              for (let j = 0; j < sz; j++) {
                if (nextScale !== 0) nextScale = (lastScale + readSE() + 256) % 256;
                lastScale = nextScale === 0 ? lastScale : nextScale;
              }
            }
          }
        }
      }

      readUE(); // log2_max_frame_num_minus4
      const picOrderCntType = readUE();
      if (picOrderCntType === 0) readUE();
      else if (picOrderCntType === 1) {
        readBit();
        readSE(); readSE();
        const n = readUE();
        for (let i = 0; i < n; i++) readSE();
      }
      readUE(); // max_num_ref_frames
      readBit(); // gaps_in_frame_num_value_allowed_flag

      const picWidthInMbsMinus1 = readUE();
      const picHeightInMapUnitsMinus1 = readUE();
      const frameMbsOnlyFlag = readBit();

      const width  = (picWidthInMbsMinus1 + 1) * 16;
      const height = (picHeightInMapUnitsMinus1 + 1) * 16 * (frameMbsOnlyFlag ? 1 : 2);

      if (width > 64 && width < 8192 && height > 64 && height < 8192) {
        return { width, height };
      }
    } catch (_) {}
    return null;
  }

  function flushPending(decoder) {
    const q = pendingRef.current;
    pendingRef.current = [];
    // Drop everything before the first key frame — decoder requires a key frame first
    let keyIdx = q.findIndex(c => c.type === 'key');
    if (keyIdx < 0) return; // no key frame queued, nothing safe to decode
    for (let i = keyIdx; i < q.length; i++) {
      try { decoder.decode(q[i]); } catch (_) {}
    }
  }

  async function initDecoder(codecStr, width, height) {
    // If already initializing, just update the pending keyframe (done by caller) and bail
    if (decoderRef.current === 'initializing') return null;
    const old = decoderRef.current;
    if (old && old.state !== 'closed') {
      try { old.close(); } catch (_) {}
    }
    decoderRef.current = 'initializing';

    const config = {
      codec: codecStr,
      codedWidth: width,
      codedHeight: height,
      hardwareAcceleration: 'no-preference',
      optimizeForLatency: true,
    };

    const decoder = new VideoDecoder({
      output: (frame) => {
        const w = frame.codedWidth || width;
        const h = frame.codedHeight || height;
        // Update stream dims on first frame (or if they change)
        if (w !== streamDimsRef.current.width || h !== streamDimsRef.current.height) {
          streamDimsRef.current = { width: w, height: h };
          const canvas = canvasRef?.current;
          if (canvas) { canvas.width = w; canvas.height = h; }
          onStreamDimsRef.current?.({ width: w, height: h });
        }
        const ctx = canvasRef?.current?.getContext('2d');
        if (ctx) ctx.drawImage(frame, 0, 0, w, h);
        frame.close();
      },
      error: (e) => {
        console.error('Decoder error', e.message ?? e);
        const d = decoderRef.current;
        if (d && d !== 'initializing' && d.state !== 'closed') {
          try { d.close(); } catch (_) {}
        }
        decoderRef.current = null;
      },
    });

    // For Annex B streams (Android MediaCodec default) do NOT pass a description.
    // Passing avc1.PPCCLL without description is correct; adding description would
    // require AVCC-formatted data which we don't have.
    try {
      const { supported } = await VideoDecoder.isConfigSupported(config);
      if (!supported) {
        // Try plain avc1 as fallback codec string
        const fallback = { ...config, codec: 'avc1' };
        const { supported: s2 } = await VideoDecoder.isConfigSupported(fallback).catch(() => ({ supported: false }));
        decoder.configure(s2 ? fallback : config);
      } else {
        decoder.configure(config);
      }
    } catch (_) {
      decoder.configure(config);
    }

    decoderRef.current = decoder;
    flushPending(decoder);
    return decoder;
  }

  const connect = useCallback((url) => {
    if (!url || wsRef.current) return;
    onStatusRef.current('connecting');
    const ws = new WebSocket(url);
    ws.binaryType = 'arraybuffer';
    wsRef.current = ws;

    let didOpen = false;

    ws.onopen = () => { didOpen = true; onStatusRef.current('connected'); };

    ws.onclose = () => {
      wsRef.current = null;
      pendingRef.current = [];
      const dec = decoderRef.current;
      decoderRef.current = null;
      if (dec && dec !== 'initializing' && dec.state !== 'closed') {
        try { dec.close(); } catch (_) {}
      }
      onStatusRef.current(didOpen ? 'idle' : 'error');
    };

    ws.onerror = () => {};

    ws.onmessage = (ev) => {
      if (!ev.data || typeof ev.data !== 'object') return;
      const chunk = new Uint8Array(ev.data);

      const hasSPS = hasNalType(chunk, 7);
      const hasIDR = hasNalType(chunk, 5);

      // Helper: extract dims+codec from SPS and init decoder
      function initFromSps(spsNal) {
        const codecStr = spsToCodecString(spsNal);
        const parsed = spsNal ? parseSpsSize(spsNal) : null;
        const { width, height } = parsed ?? streamDimsRef.current;
        // Update known dims immediately so canvas/overlay are right size before first frame
        if (parsed && (parsed.width !== streamDimsRef.current.width || parsed.height !== streamDimsRef.current.height)) {
          streamDimsRef.current = parsed;
          const canvas = canvasRef?.current;
          if (canvas) { canvas.width = parsed.width; canvas.height = parsed.height; }
          onStreamDimsRef.current?.(parsed);
        }
        return initDecoder(codecStr, width, height);
      }

      // SPS/PPS-only config message (no IDR) → init decoder, don't decode
      if (hasSPS && !hasIDR) {
        const spsNal = findNal(chunk, 7);
        initFromSps(spsNal).catch((e) => console.error('Decoder init error', e));
        return;
      }

      // Build the EncodedVideoChunk — keyframe if IDR (or SPS) present
      const isKey = hasIDR || hasSPS;
      const chunkObj = new EncodedVideoChunk({
        type: isKey ? 'key' : 'delta',
        timestamp: performance.now() * 1000,
        data: chunk,
      });

      const dec = decoderRef.current;

      if (!dec) {
        // No decoder — bootstrap from IDR, drop P-frames
        if (isKey) {
          const spsNal = findNal(chunk, 7);
          pendingRef.current = [chunkObj];
          // Don't re-init if already initializing — just update the pending keyframe
          initFromSps(spsNal).catch((e) => console.error('Decoder init error', e));
        }
        return;
      }

      if (dec === 'initializing') {
        // Replace pending with latest keyframe; drop P-frames until decoder is ready
        if (isKey) pendingRef.current = [chunkObj];
        return;
      }

      try {
        dec.decode(chunkObj);
      } catch (e) {
        console.error('Decode error', e.message ?? e);
        // Decoder is in an unrecoverable state — clear it so next keyframe reinitializes
        const d = decoderRef.current;
        if (d && d !== 'initializing' && d.state !== 'closed') {
          try { d.close(); } catch (_) {}
        }
        decoderRef.current = null;
      }
    };
  }, [canvasRef]);

  const disconnect = useCallback(() => {
    const ws = wsRef.current;
    wsRef.current = null;
    if (ws && ws.readyState !== WebSocket.CLOSED) ws.close();
    pendingRef.current = [];
    const dec = decoderRef.current;
    decoderRef.current = null;
    if (dec && dec !== 'initializing' && dec.state !== 'closed') {
      try { dec.close(); } catch (_) {}
    }
    onStatusRef.current('idle');
  }, []);

  return { connect, disconnect };
}
