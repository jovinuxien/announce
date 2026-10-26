import { FormEvent, useCallback, useEffect, useRef, useState } from 'react';
import { Badge, Button, Card, Form, ListGroup } from 'react-bootstrap';
import { useTranslation } from 'react-i18next';
import { Link, useNavigate } from 'react-router-dom';
import { useAppDispatch, useAppSelector } from 'app/config/store';
import { chatApi } from 'app/shared/api/chatApi';
import ProblemAlert from 'app/shared/components/ProblemAlert';
import { ConversationView, otherMember } from 'app/shared/model/chat';
import { activityBody } from 'app/shared/notifications/activityText';
import { desktopToggled, selectActivity, selectDesktopOptIn } from 'app/shared/notifications/notificationsSlice';
import { formatDateTime } from 'app/shared/util/dates';
import { describeError } from 'app/shared/util/problem';

export const INBOX_POLL_MS = 30000;
const clientMsgId = () => (typeof crypto !== 'undefined' && 'randomUUID' in crypto ? crypto.randomUUID() : `${Date.now()}-${Math.random()}`);

/**
 * The member's conversations (GET /api/conversations, newest activity first, polled) and the way to reach
 * support: a subject and a first message open a SUPPORT conversation (WAITING until staff joins) and post the
 * message, then the thread opens. doc/frontend-edges.md §15.
 */
export default function Inbox() {
  const { t, i18n } = useTranslation('chat');
  const navigate = useNavigate();
  const dispatch = useAppDispatch();
  const me = useAppSelector(s => s.auth.user?.id);
  const activity = useAppSelector(selectActivity);
  const desktop = useAppSelector(selectDesktopOptIn);
  const [desktopDenied, setDesktopDenied] = useState(false);
  const [items, setItems] = useState<ConversationView[] | null>(null);
  /** The last activity preview per conversation, shown under the row's title. */
  const [previews, setPreviews] = useState<Record<string, string>>({});
  const appliedActivity = useRef<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [subject, setSubject] = useState('');
  const [message, setMessage] = useState('');
  const [opening, setOpening] = useState(false);
  const [openError, setOpenError] = useState<string | null>(null);

  const load = useCallback(
    () =>
      chatApi
        .inbox()
        .then(p => setItems(p.items))
        .catch(e => setError(describeError(e, t('loadFailed')))),
    [t]
  );

  useEffect(() => {
    void load();
    const timer = window.setInterval(() => void load(), INBOX_POLL_MS);
    return () => window.clearInterval(timer);
  }, [load]);

  // an activity frame moves its row at once (unread, time, preview); a conversation the list does not hold yet is loaded
  useEffect(() => {
    const latest = activity[0];
    if (!latest || latest.key === appliedActivity.current || !items) return;
    appliedActivity.current = latest.key;
    setPreviews(prev => ({ ...prev, [latest.conversationId]: activityBody(latest, t) }));
    if (!items.some(c => c.id === latest.conversationId)) {
      void load();
      return;
    }
    setItems(prev =>
      prev
        ? prev.map(c =>
            c.id === latest.conversationId
              ? { ...c, unread: (c.unread ?? 0) + (latest.messageId ? 1 : 0), lastMessageAt: latest.messageId ? latest.at : c.lastMessageAt, updatedAt: latest.at }
              : c
          )
        : prev
    );
  }, [activity, items, load, t]);

  // the opt-in: the permission prompt may only follow a click, so it is asked for here and never in the socket hook
  const toggleDesktop = (on: boolean) => {
    setDesktopDenied(false);
    if (!on) {
      dispatch(desktopToggled(false));
      return;
    }
    Notification.requestPermission().then(permission => {
      if (permission === 'granted') dispatch(desktopToggled(true));
      else setDesktopDenied(true);
    });
  };

  const contactSupport = async (e: FormEvent) => {
    e.preventDefault();
    const content = message.trim();
    if (!subject.trim() || !content) return;
    setOpening(true);
    setOpenError(null);
    try {
      const c = await chatApi.open({
        type: 'SUPPORT',
        subject: subject.trim(),
      });
      await chatApi.post(c.id, {
        clientMsgId: clientMsgId(),
        contentType: 'TEXT',
        content,
      });
      navigate(`/messages/${encodeURIComponent(c.id)}`);
    } catch (err) {
      setOpenError(describeError(err, t('openFailed')));
    } finally {
      setOpening(false);
    }
  };

  const title = (c: ConversationView) => (c.type === 'SUPPORT' ? c.subject || t('inbox.support') : t('inbox.listing', { id: c.announceId }));

  return (
    <div>
      <h1 className="h4">{t('inbox.title')}</h1>
      <ProblemAlert message={error} />
      {items && items.length === 0 && <p className="text-muted">{t('inbox.empty')}</p>}
      {items && items.length > 0 && (
        <ListGroup className="mb-4" data-testid="inbox-list">
          {items.map(c => {
            const other = otherMember(c, me);
            return (
              <ListGroup.Item key={c.id} as={Link} to={`/messages/${encodeURIComponent(c.id)}`} action className="d-flex justify-content-between align-items-center">
                <span>
                  <span className="fw-semibold">{title(c)}</span>
                  <span className="text-muted small ms-2">{t(`status.${c.status}`)}</span>
                  {other != null && <span className="text-muted small ms-2">{t('inbox.with', { id: other })}</span>}
                  {c.openOffer && (
                    <Badge bg="warning" text="dark" className="ms-2">
                      {t('inbox.openOffer')}
                    </Badge>
                  )}
                  {previews[c.id] && (
                    <span className="d-block small text-muted text-truncate" data-testid="preview">
                      {previews[c.id]}
                    </span>
                  )}
                </span>
                <span className="small text-muted text-nowrap">
                  {!!c.unread && (
                    <Badge bg="primary" pill className="me-2" data-testid="unread">
                      {c.unread}
                    </Badge>
                  )}
                  {formatDateTime(c.lastMessageAt ?? c.updatedAt, i18n.language)}
                </span>
              </ListGroup.Item>
            );
          })}
        </ListGroup>
      )}
      {typeof Notification !== 'undefined' && (
        <div className="mb-4">
          <Form.Check
            type="switch"
            id="desktop-notifications"
            label={t('desktop.label')}
            checked={desktop}
            onChange={e => toggleDesktop(e.target.checked)}
            data-testid="desktop-switch"
          />
          <div className="form-text">{desktopDenied ? t('desktop.denied') : t('desktop.hint')}</div>
        </div>
      )}
      <Card>
        <Card.Body>
          <h2 className="h6">{t('inbox.contactSupport')}</h2>
          <p className="small text-muted">{t('inbox.contactSupportHint')}</p>
          <ProblemAlert message={openError} onClose={() => setOpenError(null)} />
          <Form onSubmit={contactSupport}>
            <Form.Group className="mb-2" controlId="support-subject">
              <Form.Label>{t('inbox.subject')}</Form.Label>
              <Form.Control value={subject} onChange={e => setSubject(e.target.value)} maxLength={255} required />
            </Form.Group>
            <Form.Group className="mb-2" controlId="support-message">
              <Form.Label>{t('inbox.firstMessage')}</Form.Label>
              <Form.Control as="textarea" rows={3} value={message} onChange={e => setMessage(e.target.value)} required />
            </Form.Group>
            <Button type="submit" size="sm" disabled={opening || !subject.trim() || !message.trim()}>
              {t('inbox.start')}
            </Button>
          </Form>
        </Card.Body>
      </Card>
    </div>
  );
}
