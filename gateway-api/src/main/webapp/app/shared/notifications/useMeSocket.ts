import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { features } from 'app/config/features';
import { useAppDispatch, useAppSelector } from 'app/config/store';
import { tokenStore } from 'app/config/tokenStore';
import { chatApi } from 'app/shared/api/chatApi';
import { ActivityFrame, ServerFrame } from 'app/shared/model/chat';
import type { SocketState } from 'app/modules/chat/useConversationSocket';
import { activityBody, activityTitle, threadPath } from './activityText';
import { activityReceived, refreshCounts, selectDesktopOptIn } from './notificationsSlice';

/** While the socket is not open the counts are fetched at this interval; the badge then lags by a minute at most. */
export const ME_POLL_MS = 60000;

/**
 * The per-user channel (/ws/me?access_token=...), opened once in the Layout while a member is signed in and
 * `features.chat` is on. Every `activity` frame goes to the notifications slice (badge, toasts, inbox rows) and,
 * when the member opted in and the tab is hidden, to a browser Notification. The counts are fetched when the
 * socket opens (it says nothing about what happened while it was down) and every ME_POLL_MS while it is not open.
 * Reconnects with the same backoff as useConversationSocket and gives up as `unavailable` after repeated failures.
 */
export function useMeSocket(): SocketState {
  const dispatch = useAppDispatch();
  const navigate = useNavigate();
  const { t } = useTranslation('chat');
  const status = useAppSelector(s => s.auth.status);
  const desktop = useAppSelector(selectDesktopOptIn);
  const [state, setState] = useState<SocketState>('closed');
  const enabled = status === 'authenticated' && features.chat;

  const desktopRef = useRef(desktop);
  desktopRef.current = desktop;
  const notify = useRef((f: ActivityFrame) => {
    dispatch(activityReceived(f));
    if (!desktopRef.current || typeof document === 'undefined' || !document.hidden) return;
    if (typeof Notification === 'undefined' || Notification.permission !== 'granted') return;
    try {
      const n = new Notification(activityTitle(f, t), { body: activityBody(f, t), tag: f.conversationId });
      n.onclick = () => {
        window.focus();
        navigate(threadPath(f.conversationId));
        n.close();
      };
    } catch {
      // a browser without Notification support in this context
    }
  });

  useEffect(() => {
    if (!enabled || typeof WebSocket === 'undefined') return;
    let attempts = 0;
    let closedByUs = false;
    let timer: number | undefined;
    let socket: WebSocket | null = null;

    const connect = () => {
      const token = tokenStore.get();
      if (!token) {
        setState('unavailable');
        return;
      }
      setState('connecting');
      const ws = new WebSocket(chatApi.meSocketUrl(token));
      socket = ws;
      ws.onopen = () => {
        attempts = 0;
        setState('open');
        void dispatch(refreshCounts());
      };
      ws.onmessage = ev => {
        try {
          const f = JSON.parse(ev.data) as ServerFrame;
          if (f.type === 'activity') notify.current(f);
        } catch {
          // ignore unparseable frames
        }
      };
      ws.onclose = () => {
        socket = null;
        if (closedByUs) return;
        attempts += 1;
        if (attempts > 3) {
          setState('unavailable');
          return;
        }
        setState('closed');
        timer = window.setTimeout(connect, 1000 * attempts);
      };
      ws.onerror = () => ws.close();
    };
    connect();

    return () => {
      closedByUs = true;
      window.clearTimeout(timer);
      socket?.close();
      socket = null;
      setState('closed');
    };
  }, [enabled, dispatch]);

  // the counts: once now, then every minute while the socket is not the source of what happens
  useEffect(() => {
    if (!enabled || state === 'open') return;
    void dispatch(refreshCounts());
    const timer = window.setInterval(() => void dispatch(refreshCounts()), ME_POLL_MS);
    return () => window.clearInterval(timer);
  }, [enabled, state, dispatch]);

  return state;
}
