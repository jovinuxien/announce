import { useEffect } from 'react';
import { Toast, ToastContainer as BootstrapToastContainer } from 'react-bootstrap';
import { useTranslation } from 'react-i18next';
import { useMatch, useNavigate } from 'react-router-dom';
import { useAppDispatch, useAppSelector } from 'app/config/store';
import { formatDateTime } from 'app/shared/util/dates';
import { activityBody, activityTitle, threadPath } from './activityText';
import { itemShown, selectActivity } from './notificationsSlice';

/** How long a toast stays before it hides by itself. */
export const TOAST_MS = 6000;

/**
 * The activity toasts, bottom right, one per frame not yet shown. A frame for the thread on screen is not shown
 * (the thread renders the message itself); clicking a toast opens the thread.
 */
export default function ToastContainer() {
  const { t, i18n } = useTranslation('chat');
  const dispatch = useAppDispatch();
  const navigate = useNavigate();
  const items = useAppSelector(selectActivity);
  const thread = useMatch('/messages/:id');
  const onScreen = thread?.params.id ? decodeURIComponent(thread.params.id) : null;

  // the thread on screen shows its own messages: its frames are marked shown without a toast
  useEffect(() => {
    items.filter(i => !i.shown && i.conversationId === onScreen).forEach(i => dispatch(itemShown(i.key)));
  }, [items, onScreen, dispatch]);

  const pending = items.filter(i => !i.shown && i.conversationId !== onScreen);
  if (pending.length === 0) return null;

  return (
    <BootstrapToastContainer position="bottom-end" className="p-3 position-fixed" style={{ zIndex: 1080 }} data-testid="activity-toasts">
      {pending.map(item => (
        <Toast
          key={item.key}
          autohide
          delay={TOAST_MS}
          onClose={() => dispatch(itemShown(item.key))}
          role="status"
          data-testid="activity-toast"
          onClick={() => {
            dispatch(itemShown(item.key));
            navigate(threadPath(item.conversationId));
          }}
          style={{ cursor: 'pointer' }}
        >
          <Toast.Header>
            <i className="bi bi-chat-dots me-2" />
            <strong className="me-auto">{activityTitle(item, t)}</strong>
            <small>{formatDateTime(item.at, i18n.language)}</small>
          </Toast.Header>
          <Toast.Body>
            <div>{activityBody(item, t)}</div>
            <div className="small text-muted">
              {item.conversationType === 'SUPPORT' ? item.subject || t('inbox.support') : t('inbox.listing', { id: item.announceId })}
            </div>
          </Toast.Body>
        </Toast>
      ))}
    </BootstrapToastContainer>
  );
}
