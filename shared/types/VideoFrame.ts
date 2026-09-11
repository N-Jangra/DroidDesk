/**
 * Shared type for video frame metadata (aligns with protocol/VideoFrame).
 * Actual H.264 payload is transferred as binary over WebSocket.
 */
export interface VideoFrameMetadata {
  ptsUs: number;
  keyframe: boolean;
  width?: number;
  height?: number;
}

export interface EncodedChunk {
  data: ArrayBuffer | Uint8Array;
  timestamp?: number;
  type: 'key' | 'delta';
}
