import { createAsyncThunk, createSlice, PayloadAction } from '@reduxjs/toolkit';
import { chatApi } from 'app/shared/api/chatApi';
import { ActivityFrame, UnreadCounts } from 'app/shared/model/chat';
import type { RootState } from 'app/config/store';

export const MAX_ITEMS = 20;
export const DESKTOP_KEY = 'announce.desktopNotifications';

/** One `activity` frame as the toasts and the inbox see it; `shown` once the toast was displayed (or skipped). */
export interface ActivityItem extends ActivityFrame {
  key: string;
  shown: boolean;
}

export interface NotificationsState {
  /** From GET /api/conversations/unread: the read model's answer, the badge's source of truth. */
  unread: UnreadCounts;
  /** The last MAX_ITEMS activity frames, newest first. */
  items: ActivityItem[];
  /** Conversations bumped in `unread` since the last count fetch, so a second frame of the same one does not bump again. */
  bumped: string[];
  /** The "Desktop notifications" opt-in (localStorage); the permission itself is the browser's. */
  desktop: boolean;
}

function readDesktop(): boolean {
  try {
    return typeof window !== 'undefined' && window.localStorage.getItem(DESKTOP_KEY) === 'true';
  } catch {
    return false;
  }
}

function writeDesktop(value: boolean) {
  try {
    window.localStorage.setItem(DESKTOP_KEY, String(value));
  } catch {
    // storage may be unavailable; the choice then lasts for the session
  }
}

export const initialNotifications: NotificationsState = {
  unread: { conversations: 0, messages: 0 },
  items: [],
  bumped: [],
  desktop: readDesktop(),
};

/** The counts always come from the read model; a frame only moves the badge until the next fetch sets it straight. */
export const refreshCounts = createAsyncThunk('notifications/refreshCounts', () => chatApi.unread());

const notificationsSlice = createSlice({
  name: 'notifications',
  initialState: initialNotifications,
  reducers: {
    countsLoaded(state, action: PayloadAction<UnreadCounts>) {
      state.unread = action.payload;
      state.bumped = [];
    },
    activityReceived(state, action: PayloadAction<ActivityFrame>) {
      const f = action.payload;
      const key = f.messageId ?? `${f.conversationId}:${f.senderType}:${f.senderId}:${f.at}`;
      if (state.items.some(i => i.key === key)) return; // at-least-once delivery: the same frame may come twice
      state.items = [{ ...f, key, shown: false }, ...state.items].slice(0, MAX_ITEMS);
      if (f.messageId) {
        state.unread.messages += 1;
        if (!state.bumped.includes(f.conversationId)) {
          state.unread.conversations += 1;
          state.bumped.push(f.conversationId);
        }
      }
    },
    itemShown(state, action: PayloadAction<string>) {
      const item = state.items.find(i => i.key === action.payload);
      if (item) item.shown = true;
    },
    desktopToggled(state, action: PayloadAction<boolean>) {
      state.desktop = action.payload;
      writeDesktop(action.payload);
    },
    cleared(state) {
      state.unread = { conversations: 0, messages: 0 };
      state.items = [];
      state.bumped = [];
    },
  },
  extraReducers: builder => {
    builder.addCase(refreshCounts.fulfilled, (state, action) => {
      state.unread = action.payload;
      state.bumped = [];
    });
  },
});

export const { countsLoaded, activityReceived, itemShown, desktopToggled, cleared } = notificationsSlice.actions;
export default notificationsSlice.reducer;

export const selectUnreadConversations = (s: RootState) => s.notifications.unread.conversations;
export const selectUnreadMessages = (s: RootState) => s.notifications.unread.messages;
export const selectActivity = (s: RootState) => s.notifications.items;
export const selectDesktopOptIn = (s: RootState) => s.notifications.desktop;
