import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { Route, Routes } from 'react-router-dom';
import Shell from 'app/shared/layout/Shell';
import SupportQueuePage from 'app/modules/chat/SupportQueuePage';
import { renderPage, server, useMockServer } from 'app/test/testUtils';
import { FakeWebSocket, useFakeWebSocket } from 'app/test/fakeWebSocket';

useMockServer();
useFakeWebSocket();

/** The shell as the app mounts it, with a page under the queue route so a navigation can be seen. */
const renderShell = (initialEntry = '/') =>
  renderPage(
    <Routes>
      <Route element={<Shell />}>
        <Route index element={<div data-testid="home" />} />
        <Route path="/support" element={<SupportQueuePage />} />
        <Route path="/support/:id" element={<div data-testid="thread" />} />
      </Route>
    </Routes>,
    '*',
    initialEntry,
  );

const staffSocket = () => waitFor(() => FakeWebSocket.instances.find((ws) => ws.url.includes('/ws/staff')) as FakeWebSocket);

const queueFrame = (conversationId: string, subject: string) => ({ type: 'queue', conversationId, subject, memberId: 77, at: '2026-10-25T10:12:33' });
const activityFrame = (conversationId: string) => ({
  type: 'activity',
  conversationId,
  conversationType: 'SUPPORT',
  announceId: null,
  subject: 'Cannot change my e-mail',
  messageId: `${conversationId}-m9`,
  seq: 9,
  senderType: 'USER',
  senderId: 88,
  contentType: 'TEXT',
  preview: 'It still says the address is taken.',
  at: '2026-10-25T10:13:00',
});

describe('Notifications', () => {
  it('shows the WAITING count from the summary on the Support queue entry and opens one staff socket', async () => {
    renderShell();
    // the fixtures hold two WAITING conversations
    expect(await screen.findByTestId('queue-badge')).toHaveTextContent('2');
    const ws = await staffSocket();
    expect(ws.url).toBe('ws://localhost/ws/staff?clientType=web&access_token=t');
    expect(FakeWebSocket.instances.filter((s) => s.url.includes('/ws/staff'))).toHaveLength(1);
  });

  it('bumps the badge and shows a toast on a queue frame; the toast opens the queue', async () => {
    renderShell();
    await screen.findByTestId('queue-badge');
    const ws = await staffSocket();
    act(() => ws.push(queueFrame('sup-99-z9', 'Where is my parcel?')));
    expect(screen.getByTestId('queue-badge')).toHaveTextContent('3');
    const toast = await screen.findByTestId('staff-toast');
    expect(toast).toHaveTextContent('New support request');
    expect(toast).toHaveTextContent('Where is my parcel?');
    expect(toast).toHaveTextContent('Member #77');
    fireEvent.click(toast);
    expect(await screen.findByRole('table')).toBeInTheDocument(); // the queue page
    // the same frame delivered twice counts once
    act(() => ws.push(queueFrame('sup-99-z9', 'Where is my parcel?')));
    expect(screen.getByTestId('queue-badge')).toHaveTextContent('3');
  });

  it('refetches the queue on a queue frame', async () => {
    let listed = 0;
    server.events.on('request:start', ({ request }) => {
      if (request.method === 'GET' && new URL(request.url).pathname === '/api/admin/conversations') listed += 1;
    });
    renderShell('/support');
    await screen.findByRole('table');
    const before = listed;
    const ws = await staffSocket();
    act(() => ws.push(queueFrame('sup-98-y8', 'Second request')));
    await waitFor(() => expect(listed).toBeGreaterThan(before));
  });

  it('shows an activity toast that opens the conversation, and none for the conversation on screen', async () => {
    renderShell('/support/sup-88-c3');
    await screen.findByTestId('thread');
    const ws = await staffSocket();
    act(() => ws.push(activityFrame('sup-88-c3')));
    act(() => ws.push(activityFrame('sup-42-a1')));
    const toasts = await screen.findAllByTestId('staff-toast');
    expect(toasts).toHaveLength(1);
    expect(toasts[0]).toHaveTextContent('Member #88');
    expect(toasts[0]).toHaveTextContent('It still says the address is taken.');
    fireEvent.click(toasts[0]);
    await waitFor(() => expect(screen.getByTestId('thread')).toBeInTheDocument());
  });
});
