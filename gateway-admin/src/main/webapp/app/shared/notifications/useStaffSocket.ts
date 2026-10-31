import { useCallback, useEffect } from 'react';
import { STAFF_CLIENT_TYPE } from 'app/config/constants';
import { features } from 'app/config/features';
import { useGetSummaryQuery, type ServerFrame } from 'app/shared/api/supportApi';
import { useAppDispatch } from 'app/shared/auth/useAuth';
import { useSocket } from 'app/modules/chat/useSocket';
import { activityReceived, bulletinReceived, queueReceived, socketChanged, summaryLoaded } from './notificationsSlice';

/** While the socket is not the source of what happens, the summary is polled at this interval. */
export const SUMMARY_POLL_MS = 60_000;

/**
 * The one staff socket of the session (`/ws/staff?clientType=web`), mounted in the shell: every `bulletin`,
 * `queue` and `activity` frame goes to the notifications slice (sidebar badge, toasts, pages). The summary
 * (queue length, own unread) is fetched on load and polled every minute, and refetched when a join invalidates it.
 */
export function useStaffSocket() {
  const dispatch = useAppDispatch();
  const enabled = features.chat;
  const onFrame = useCallback(
    (f: ServerFrame) => {
      if (f.type === 'queue') dispatch(queueReceived(f));
      else if (f.type === 'activity') dispatch(activityReceived(f));
      else if (f.type === 'bulletin') dispatch(bulletinReceived(f));
    },
    [dispatch],
  );
  const { state } = useSocket(enabled ? '/ws/staff' : undefined, { clientType: STAFF_CLIENT_TYPE }, onFrame);
  useEffect(() => {
    dispatch(socketChanged(state));
  }, [state, dispatch]);

  const { data } = useGetSummaryQuery(undefined, { skip: !enabled, pollingInterval: SUMMARY_POLL_MS });
  useEffect(() => {
    if (data) dispatch(summaryLoaded(data));
  }, [data, dispatch]);
}
