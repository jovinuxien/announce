package org.linlinjava.announce.messaging.application.live;

import org.linlinjava.announce.cqrs.messaging.PublicEvent;

import java.time.LocalDateTime;

/**
 * A support conversation entered the queue (a {@code ConversationOpened} of type SUPPORT): pushed as a {@code queue}
 * frame to every staff dashboard socket, whatever its client type. Internal to the messaging service, like
 * {@link BulletinLive}; it travels on {@code messaging.live} through the relay group {@code messaging-live}, so
 * the checkpoint guarantees it even when the node that opened the conversation dies right after.
 */
@PublicEvent(type = "messaging.live.queue", version = 1)
public record QueueLive(String conversationId,
                        String subject,
                        Integer memberId,
                        LocalDateTime at) {
}
