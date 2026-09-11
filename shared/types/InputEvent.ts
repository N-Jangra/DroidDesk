/**
 * Input event types for PC → Android (port 7111).
 * Matches protocol/messages.proto InputEvent.
 */
export type KeyAction = 0 | 1; // ACTION_DOWN, ACTION_UP

export interface KeyEvent {
  type: 'key';
  action: KeyAction;
  keycode: number;
  metaState?: number;
}

export interface MotionEvent {
  type: 'motion';
  action: number; // ACTION_DOWN, MOVE, UP, etc.
  x: number;
  y: number;
  pointerId?: number;
}

export interface ScrollEvent {
  type: 'scroll';
  x: number;
  y: number;
  deltaX: number;
  deltaY: number;
}

export type InputEvent = KeyEvent | MotionEvent | ScrollEvent;
