import { createSlice, type PayloadAction } from '@reduxjs/toolkit';
import { bulletinOfFrame, type ActivityFrame, type BulletinView, type QueueFrame, type ServerFrame, type SummaryResponse } from 'app/shared/api/supportApi';
import type { SocketState } from 'app/modules/chat/useSocket';

export const MAX_ITEMS = 20;

/** A `queue` or `activity` frame as the toasts see it; `shown` once the toast was displayed (or skipped). */
export type NotificationItem = (QueueFrame | ActivityFrame) & { key: string; shown: boolean };

export interface NotificationsState {
  /** The queue length from GET /api/admin/conversations/summary; null until the first answer. */
  waiting: number | null;
  /** This staff member's unread conversations, from the same summary. */
  myUnread: number;
  /** The last MAX_ITEMS queue and activity frames, newest first. */
  items: NotificationItem[];
  /** How many `queue` frames arrived; the queue page refetches when it changes. */
  queueFrames: number;
  /** Bulletins that arrived live on the staff socket, newest first (the bulletins page merges them with its list). */
  bulletins: BulletinView[];
  /** The state of the shell's staff socket, for the pages' live badge. */
  socket: SocketState;
}

export const initialNotifications: NotificationsState = {
  waiting: null,
  myUnread: 0,
  items: [],
  queueFrames: 0,
  bulletins: [],
  socket: 'closed',
};

const keyOf = (f: QueueFrame | ActivityFrame) =>
  f.type === 'queue' ? `queue:${f.conversationId}` : (f.messageId ?? `${f.conversationId}:${f.senderType}:${f.senderId}:${f.at}`);

const notificationsSlice = createSlice({
  name: 'notifications',
  initialState: initialNotifications,
  reducers: {
    summaryLoaded(state, action: PayloadAction<SummaryResponse>) {
      state.waiting = action.payload.waiting;
      state.myUnread = action.payload.myUnread;
    },
    /** A `queue` frame: the count moves at once; the next summary (or the join invalidation) sets it straight. */
    queueReceived(state, action: PayloadAction<QueueFrame>) {
      state.queueFrames += 1;
      const key = keyOf(action.payload);
      if (state.items.some((i) => i.key === key)) return;
      state.items = [{ ...action.payload, key, shown: false }, ...state.items].slice(0, MAX_ITEMS);
      state.waiting = (state.waiting ?? 0) + 1;
    },
    activityReceived(state, action: PayloadAction<ActivityFrame>) {
      const key = keyOf(action.payload);
      if (state.items.some((i) => i.key === key)) return; // at-least-once delivery: the same frame may come twice
      state.items = [{ ...action.payload, key, shown: false }, ...state.items].slice(0, MAX_ITEMS);
    },
    bulletinReceived(state, action: PayloadAction<Extract<ServerFrame, { type: 'bulletin' }>>) {
      if (state.bulletins.some((b) => b.id === action.payload.id)) return;
      state.bulletins = [bulletinOfFrame(action.payload), ...state.bulletins];
    },
    itemShown(state, action: PayloadAction<string>) {
      const item = state.items.find((i) => i.key === action.payload);
      if (item) item.shown = true;
    },
    socketChanged(state, action: PayloadAction<SocketState>) {
      state.socket = action.payload;
    },
    cleared() {
      return initialNotifications;
    },
  },
});

export const { summaryLoaded, queueReceived, activityReceived, bulletinReceived, itemShown, socketChanged, cleared } = notificationsSlice.actions;
export const notificationsReducer = notificationsSlice.reducer;

interface HasNotifications {
  notifications: NotificationsState;
}
export const selectWaiting = (s: HasNotifications) => s.notifications.waiting;
export const selectMyUnread = (s: HasNotifications) => s.notifications.myUnread;
export const selectNotificationItems = (s: HasNotifications) => s.notifications.items;
export const selectQueueFrames = (s: HasNotifications) => s.notifications.queueFrames;
export const selectLiveBulletins = (s: HasNotifications) => s.notifications.bulletins;
export const selectStaffSocket = (s: HasNotifications) => s.notifications.socket;
