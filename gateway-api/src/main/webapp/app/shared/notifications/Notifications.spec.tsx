import { act, fireEvent, screen, waitFor, within } from '@testing-library/react';
import Layout from 'app/Layout';
import Inbox from 'app/modules/chat/Inbox';
import { renderPage, useMockServer } from 'app/test/testUtils';
import { FakeWebSocket, useFakeWebSocket } from 'app/test/fakeWebSocket';
import { ActivityFrame } from 'app/shared/model/chat';
import { activityReceived } from './notificationsSlice';

useMockServer();
useFakeWebSocket();

/** The /ws/me socket of the layout; the thread may open its own, so it is picked by URL. */
const meSocket = () => waitFor(() => FakeWebSocket.instances.find(ws => ws.url.includes('/ws/me')) as FakeWebSocket);

const activity = (conversationId: string, overrides: Record<string, unknown> = {}) => ({
  type: 'activity',
  conversationId,
  conversationType: 'LISTING',
  announceId: 'ann-fixed-9',
  subject: null,
  messageId: `${conversationId}-m9`,
  seq: 9,
  senderType: 'USER',
  senderId: 2,
  contentType: 'TEXT',
  preview: 'Still interested? I can lower the price a bit.',
  at: '2026-10-25T10:12:33',
  ...overrides,
});

describe('Notifications', () => {
  it('shows the unread conversation count from the count endpoint in the header and the title', async () => {
    renderPage(<Layout />, '/');
    // the fixtures: two conversations with unread messages (2 + 1), one closed
    expect(await screen.findByTestId('unread-badge')).toHaveTextContent('2');
    await waitFor(() => expect(document.title).toBe('(2) Announce'));
    const ws = await meSocket();
    expect(ws.url).toMatch(/^ws:\/\/localhost\/ws\/me\?access_token=t$/);
  });

  it('shows a toast for an activity frame and opens the thread from it', async () => {
    renderPage(<Layout />, '/');
    const ws = await meSocket();
    await screen.findByTestId('unread-badge');
    act(() => ws.push(activity('lst-ann-fixed-9-1')));
    const toast = await screen.findByTestId('activity-toast');
    expect(toast).toHaveTextContent('Member #2');
    expect(toast).toHaveTextContent('Still interested? I can lower the price a bit.');
    expect(toast).toHaveTextContent('Ad ann-fixed-9');
    // the frame moves the badge until the next count fetch; lst-ann-fixed-9-1 was already counted by the fixtures
    expect(screen.getByTestId('unread-badge')).toHaveTextContent('3');
    fireEvent.click(toast);
    await screen.findByTestId('elsewhere');
  });

  it('shows no toast for the thread on screen', async () => {
    renderPage(<Layout />, '/messages/:id', '/messages/lst-ann-fixed-9-1');
    const ws = await meSocket();
    await screen.findByTestId('unread-badge');
    act(() => ws.push(activity('lst-ann-fixed-9-1')));
    act(() => ws.push(activity('lst-ann-goods-4-1', { announceId: 'ann-goods-4', messageId: 'other-m1', senderId: 3 })));
    const toasts = await screen.findAllByTestId('activity-toast');
    expect(toasts).toHaveLength(1);
    expect(toasts[0]).toHaveTextContent('Ad ann-goods-4');
  });

  it('words an offer, a picture and a support join instead of the empty preview', async () => {
    renderPage(<Layout />, '/');
    const ws = await meSocket();
    await screen.findByTestId('unread-badge');
    act(() => ws.push(activity('lst-ann-fixed-9-1', { contentType: 'OFFER', preview: '', messageId: 'o1' })));
    act(() => ws.push(activity('lst-ann-fixed-9-1', { contentType: 'IMAGE', preview: '', messageId: 'i1' })));
    act(() =>
      ws.push(activity('sup-1-1', { conversationType: 'SUPPORT', announceId: null, subject: 'Payment stuck on pending', messageId: null, seq: 0, senderType: 'ADMIN', senderId: 5, contentType: null, preview: null }))
    );
    const toasts = await screen.findAllByTestId('activity-toast');
    // newest first
    expect(toasts.map(t => t.textContent)).toEqual([
      expect.stringContaining('A support agent joined your conversation'),
      expect.stringContaining('New picture'),
      expect.stringContaining('New offer'),
    ]);
    expect(toasts[0]).toHaveTextContent('Support');
    expect(toasts[0]).toHaveTextContent('Payment stuck on pending');
    // the same frame delivered twice (at-least-once) shows once
    act(() => ws.push(activity('lst-ann-fixed-9-1', { contentType: 'OFFER', preview: '', messageId: 'o1' })));
    expect(screen.getAllByTestId('activity-toast')).toHaveLength(3);
  });

  it('updates the inbox row from the frame and offers the desktop opt-in', async () => {
    const requestPermission = jest.fn(() => Promise.resolve('granted' as NotificationPermission));
    (globalThis as { Notification?: unknown }).Notification = { permission: 'default', requestPermission };
    try {
      const { store } = renderPage(<Inbox />, '/messages');
      const list = await screen.findByTestId('inbox-list');
      act(() => {
        store.dispatch(activityReceived(activity('lst-ann-fixed-9-1') as ActivityFrame));
      });
      await waitFor(() => expect(list).toHaveTextContent('Still interested? I can lower the price a bit.'));
      const row = screen.getByText('Ad ann-fixed-9').closest('a') as HTMLElement;
      expect(within(row).getByTestId('unread')).toHaveTextContent('2'); // one unread in the fixtures, plus the frame

      const toggle = screen.getByTestId('desktop-switch') as HTMLInputElement;
      expect(toggle.checked).toBe(false);
      fireEvent.click(toggle);
      expect(requestPermission).toHaveBeenCalledTimes(1);
      await waitFor(() => expect((screen.getByTestId('desktop-switch') as HTMLInputElement).checked).toBe(true));
      expect(window.localStorage.getItem('announce.desktopNotifications')).toBe('true');
    } finally {
      delete (globalThis as { Notification?: unknown }).Notification;
      window.localStorage.removeItem('announce.desktopNotifications');
    }
  });
});
