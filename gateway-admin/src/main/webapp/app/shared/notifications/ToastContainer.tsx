import { useEffect } from 'react';
import { Toast, ToastContainer as BootstrapToastContainer } from 'react-bootstrap';
import { useTranslation } from 'react-i18next';
import { useMatch, useNavigate } from 'react-router-dom';
import type { ActivityFrame } from 'app/shared/api/supportApi';
import { useAppDispatch, useAppSelector } from 'app/shared/auth/useAuth';
import { formatDateTime } from 'app/shared/format';
import { itemShown, selectNotificationItems, type NotificationItem } from './notificationsSlice';

/** How long a toast stays before it hides by itself. */
export const TOAST_MS = 6000;

/** Where a toast leads: a queue item to the queue (where Join lives), an activity item to the conversation. */
export const targetOf = (item: NotificationItem) => (item.type === 'queue' ? '/support' : `/support/${encodeURIComponent(item.conversationId)}`);

export function activityTitle(f: ActivityFrame, t: (key: string, options?: Record<string, unknown>) => string): string {
  if (f.senderType === 'ADMIN') return t('chat.notifications.support', { id: f.senderId ?? '' });
  if (f.senderType === 'SYSTEM') return t('chat.notifications.system');
  return t('chat.notifications.member', { id: f.senderId ?? '' });
}

export function activityBody(f: ActivityFrame, t: (key: string) => string): string {
  if (!f.messageId) return t('chat.notifications.joined');
  if (f.contentType === 'OFFER') return t('chat.notifications.offer');
  if (f.contentType === 'IMAGE') return t('chat.notifications.image');
  return f.preview ?? '';
}

/**
 * The staff toasts, bottom right: a `queue` item ("New support request: subject") and an `activity` item
 * (sender, preview). An activity for the conversation on screen is not shown. Clicking a toast navigates.
 */
export default function ToastContainer() {
  const { t, i18n } = useTranslation();
  const dispatch = useAppDispatch();
  const navigate = useNavigate();
  const items = useAppSelector(selectNotificationItems);
  const thread = useMatch('/support/:id');
  const onScreen = thread?.params.id ? decodeURIComponent(thread.params.id) : null;

  useEffect(() => {
    items.filter((i) => !i.shown && i.type === 'activity' && i.conversationId === onScreen).forEach((i) => dispatch(itemShown(i.key)));
  }, [items, onScreen, dispatch]);

  const pending = items.filter((i) => !i.shown && !(i.type === 'activity' && i.conversationId === onScreen));
  if (pending.length === 0) return null;

  return (
    <BootstrapToastContainer position="bottom-end" className="p-3 position-fixed" style={{ zIndex: 1080 }} data-testid="staff-toasts">
      {pending.map((item) => (
        <Toast
          key={item.key}
          autohide
          delay={TOAST_MS}
          onClose={() => dispatch(itemShown(item.key))}
          role="status"
          data-testid="staff-toast"
          onClick={() => {
            dispatch(itemShown(item.key));
            navigate(targetOf(item));
          }}
          style={{ cursor: 'pointer' }}
        >
          <Toast.Header>
            <i className={`bi ${item.type === 'queue' ? 'bi-inbox' : 'bi-chat-dots'} me-2`} aria-hidden />
            <strong className="me-auto">{item.type === 'queue' ? t('chat.notifications.queue') : activityTitle(item, t)}</strong>
            <small>{formatDateTime(item.at, i18n.language)}</small>
          </Toast.Header>
          <Toast.Body>
            {item.type === 'queue' ? (
              <>
                <div>{item.subject || t('chat.notifications.noSubject')}</div>
                {item.memberId != null && <div className="small text-muted">{t('chat.notifications.member', { id: item.memberId })}</div>}
              </>
            ) : (
              <>
                <div>{activityBody(item, t)}</div>
                <div className="small text-muted">{item.subject || t('chat.notifications.conversation', { id: item.conversationId })}</div>
              </>
            )}
          </Toast.Body>
        </Toast>
      ))}
    </BootstrapToastContainer>
  );
}
