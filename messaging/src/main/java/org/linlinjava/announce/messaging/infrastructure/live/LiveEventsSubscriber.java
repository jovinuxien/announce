package org.linlinjava.announce.messaging.infrastructure.live;

import io.micrometer.core.instrument.MeterRegistry;
import org.linlinjava.announce.cqrs.messaging.PublicEventSubscriber;
import org.linlinjava.announce.cqrs.messaging.PublicEventSubscribers;
import org.linlinjava.announce.messaging.application.live.BulletinLive;
import org.linlinjava.announce.messaging.application.live.ConversationParticipants;
import org.linlinjava.announce.messaging.application.live.ConversationParticipants.Facts;
import org.linlinjava.announce.messaging.application.live.ConversationParticipants.Ref;
import org.linlinjava.announce.messaging.application.live.ConversationStatusLive;
import org.linlinjava.announce.messaging.application.live.MessageLive;
import org.linlinjava.announce.messaging.application.live.QueueLive;
import org.linlinjava.announce.messaging.domain.conversation.ParticipantType;
import org.linlinjava.announce.messaging.infrastructure.metrics.MessagingMeters;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.Message;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.function.Consumer;

/**
 * Every node consumes the whole live topic {@code messaging.live} (binding {@code liveEvents-in-0}, one consumer
 * group per node, start offset latest) and pushes each record to the sessions it holds. Delivery is at least once:
 * clients de-duplicate on the message id.
 *
 * <p>Who receives what:
 * <ul>
 *   <li>{@link MessageLive}: a {@code message} frame to the sockets of the conversation, then an {@code activity}
 *       frame to the per-user channel of every participant but the sender (and to the staff dashboard of a
 *       staff participant); a SYSTEM message notifies everyone;</li>
 *   <li>{@link ConversationStatusLive}: a {@code status} frame to the sockets of the conversation; for JOINED
 *       also an {@code activity} to the member whose support conversation staff joined;</li>
 *   <li>{@link BulletinLive}: a {@code bulletin} frame to the staff dashboards of its client type;</li>
 *   <li>{@link QueueLive}: a {@code queue} frame to every staff dashboard.</li>
 * </ul>
 * The participants come from the read model through {@link ConversationParticipants}; a look-up that fails is
 * logged and costs a notification, never the consumer (the badge is right again at the next count fetch).
 *
 * <p>Each record is measured twice: {@code messaging.live.latency} is the record's own timestamp (the event time
 * on the command side) to the push on this node, i.e. the whole path through EventSourcingDB, the relay
 * group, Kafka and this consumer; {@code messaging.live.transport} is the Kafka leg alone, from the relay's send
 * (the Kafka record timestamp, {@code CreateTime} on the producer) to the receipt here, so the store's pick-up
 * and the broker round trip can be told apart. {@code messaging.live.delivered} counts the frames pushed to
 * local sockets. The {@code activity} and {@code queue} pushes are measured under their own record names.
 */
@Configuration(proxyBeanMethods = false)
public class LiveEventsSubscriber {

    private static final Logger log = LoggerFactory.getLogger(LiveEventsSubscriber.class);

    @Bean
    Consumer<Message<byte[]>> liveEvents(PublicEventSubscribers subscribers, LiveSessions sessions, LiveFrames frames,
                                         ConversationParticipants participants, MeterRegistry meters, Clock clock) {
        return subscribers.forTopic("messaging.live")
                .on(MessageLive.class, (live, headers) -> Mono.fromRunnable(() -> {
                            int pushed = sessions.toConversation(live.conversationId(), frames.message(live));
                            measure(meters, clock, LiveFrames.MESSAGE, live.sentAt(), headers, pushed);
                        })
                        .then(participants.of(live.conversationId())
                                .map(facts -> activity(sessions, frames, live, facts))
                                .doOnNext(pushed -> measure(meters, clock, LiveFrames.ACTIVITY, live.sentAt(), headers, pushed))
                                .then())
                        .onErrorResume(e -> warn(live.conversationId(), e)))
                .on(ConversationStatusLive.class, (live, headers) -> Mono.fromRunnable(() -> {
                            int pushed = sessions.toConversation(live.conversationId(), frames.status(live));
                            measure(meters, clock, LiveFrames.STATUS, live.at(), headers, pushed);
                        })
                        .then(Mono.defer(() -> {
                            if (!ConversationStatusLive.JOINED.equals(live.change())) {
                                return Mono.empty();
                            }
                            participants.evict(live.conversationId());
                            Ref joined = new Ref(ParticipantType.valueOf(live.participantType()), live.participantId());
                            return participants.of(live.conversationId(), joined)
                                    .map(facts -> joined(sessions, frames, live, facts))
                                    .doOnNext(pushed -> measure(meters, clock, LiveFrames.ACTIVITY, live.at(), headers, pushed))
                                    .then();
                        }))
                        .onErrorResume(e -> warn(live.conversationId(), e)))
                .on(BulletinLive.class, (live, headers) -> Mono.fromRunnable(() -> {
                    int pushed = sessions.toStaff(live.clientType(), frames.bulletin(live));
                    measure(meters, clock, LiveFrames.BULLETIN, live.at(), headers, pushed);
                }))
                .on(QueueLive.class, (live, headers) -> Mono.fromRunnable(() -> {
                    int pushed = sessions.toStaff(null, frames.queue(live));
                    measure(meters, clock, LiveFrames.QUEUE, live.at(), headers, pushed);
                }))
                .build();
    }

    /** One {@code activity} JSON, pushed to every participant but the sender; a SYSTEM sender excludes nobody. */
    private static int activity(LiveSessions sessions, LiveFrames frames, MessageLive live, Facts facts) {
        String json = frames.activity(live, facts);
        int pushed = 0;
        for (Ref ref : facts.participants()) {
            if (!ref.is(live.senderType(), live.senderId())) {
                pushed += toUser(sessions, ref, json);
            }
        }
        return pushed;
    }

    /** The {@code activity} of a staff join, to the members of the conversation (the staff member knows). */
    private static int joined(LiveSessions sessions, LiveFrames frames, ConversationStatusLive live, Facts facts) {
        String json = frames.joined(live, facts);
        int pushed = 0;
        for (Ref ref : facts.participants()) {
            if (ref.type() == ParticipantType.USER) {
                pushed += toUser(sessions, ref, json);
            }
        }
        return pushed;
    }

    /** A member's per-user channels; a staff member's per-user channels and dashboard sockets (the admin SPA holds one socket). */
    private static int toUser(LiveSessions sessions, Ref ref, String json) {
        int pushed = sessions.toUser(ref.type(), ref.id(), json);
        if (ref.type() == ParticipantType.ADMIN) {
            pushed += sessions.toStaffMember(ref.id(), json);
        }
        return pushed;
    }

    private static Mono<Void> warn(String conversationId, Throwable e) {
        log.warn("No activity frames for conversation {}: {}", conversationId, e.toString());
        return Mono.empty();
    }

    private static void measure(MeterRegistry meters, Clock clock, String record, LocalDateTime sentAt,
                                PublicEventSubscriber.Headers headers, int pushed) {
        if (sentAt != null) {
            MessagingMeters.liveLatency(meters, record).record(MessagingMeters.nonNegative(Duration.between(sentAt, LocalDateTime.now(clock))));
        }
        // the binder exposes the record timestamp (CreateTime: the producer's clock at send) as a received header
        headers.get(KafkaHeaders.RECEIVED_TIMESTAMP).map(Long::parseLong).ifPresent(sentMillis ->
                MessagingMeters.liveTransport(meters, record).record(MessagingMeters.nonNegative(Duration.ofMillis(clock.millis() - sentMillis))));
        if (pushed > 0) {
            meters.counter(MessagingMeters.LIVE_DELIVERED, MessagingMeters.TAG_RECORD, record).increment(pushed);
        }
    }
}
