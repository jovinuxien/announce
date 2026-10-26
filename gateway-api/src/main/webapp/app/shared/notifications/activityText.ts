import type { TFunction } from 'i18next';
import { ActivityFrame } from 'app/shared/model/chat';

/** The sender line of a toast or desktop notification: member, support or the system. The keys name their namespace because `t` is passed in. */
export function activityTitle(f: Pick<ActivityFrame, 'senderType' | 'senderId'>, t: TFunction): string {
  if (f.senderType === 'ADMIN') return t('chat:toast.support');
  if (f.senderType === 'SYSTEM') return t('chat:toast.system');
  return t('chat:toast.member', { id: f.senderId ?? '' });
}

/** The body: the preview, or a generic line for a join, an offer or a picture (whose preview is empty). */
export function activityBody(f: Pick<ActivityFrame, 'messageId' | 'contentType' | 'preview'>, t: TFunction): string {
  if (!f.messageId) return t('chat:toast.joined');
  if (f.contentType === 'OFFER') return t('chat:toast.offer');
  if (f.contentType === 'IMAGE') return t('chat:toast.image');
  return f.preview ?? '';
}

export const threadPath = (conversationId: string) => `/messages/${encodeURIComponent(conversationId)}`;
