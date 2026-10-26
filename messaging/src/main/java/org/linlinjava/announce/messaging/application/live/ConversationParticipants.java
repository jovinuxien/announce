package org.linlinjava.announce.messaging.application.live;

import org.linlinjava.announce.messaging.application.ConversationQueries;
import org.linlinjava.announce.messaging.application.MessagingProperties;
import org.linlinjava.announce.messaging.domain.conversation.ParticipantType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who takes part in a conversation, for the per-user fan-out: the live records name the conversation but not its
 * participants, and the frame must not be enlarged for that. The answer comes from the read model and is kept for
 * {@link #TTL} per conversation, so a busy conversation costs one look-up a minute, not one per message.
 *
 * <p>The read model trails the command side: the first message of a conversation can arrive here before the
 * projection wrote its participant rows. An empty answer is therefore looked up again with the handshake's policy
 * ({@code messaging.attach}: rechecks, recheck-interval) and never cached, otherwise one early frame would silence
 * a conversation for a minute. A staff member joining later makes the cached list stale: {@link #evict} on a
 * JOINED status, and {@link #of(String, Ref)} looks up again until the new participant is there.
 */
@Component
public class ConversationParticipants {

    public static final Duration TTL = Duration.ofSeconds(60);
    /** Entries kept before the expired ones are dropped (and, if still too many, every one). */
    static final int CAP = 10_000;

    public record Ref(ParticipantType type, Integer id) {
        public boolean is(String type, Integer id) {
            return this.type.name().equals(type) && this.id.equals(id);
        }
    }

    /** The conversation as the frames need it, with its participants. */
    public record Facts(String conversationId, String type, String announceId, String subject, List<Ref> participants) {
        public boolean has(Ref ref) {
            return participants.contains(ref);
        }
    }

    private record Entry(Facts facts, Instant readAt) {
    }

    private final ConversationQueries queries;
    private final MessagingProperties.Attach attach;
    private final Clock clock;
    private final Duration ttl;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    @Autowired
    public ConversationParticipants(ConversationQueries queries, MessagingProperties properties, Clock clock) {
        this(queries, properties, clock, TTL);
    }

    ConversationParticipants(ConversationQueries queries, MessagingProperties properties, Clock clock, Duration ttl) {
        this.queries = queries;
        this.attach = properties.getAttach();
        this.clock = clock;
        this.ttl = ttl;
    }

    /** The conversation and its participants; empty when the read model does not know it after the rechecks. */
    public Mono<Facts> of(String conversationId) {
        return of(conversationId, null);
    }

    /**
     * Same, but a cached or freshly read answer that lacks {@code mustInclude} is looked up again (the projection
     * has not written that participant yet); when the rechecks run out, what was read is answered but not cached.
     */
    public Mono<Facts> of(String conversationId, Ref mustInclude) {
        Entry entry = cache.get(conversationId);
        if (entry != null && entry.readAt().plus(ttl).isAfter(clock.instant()) && (mustInclude == null || entry.facts().has(mustInclude))) {
            return Mono.just(entry.facts());
        }
        return lookup(conversationId, mustInclude, Math.max(0, attach.getRechecks()));
    }

    public void evict(String conversationId) {
        cache.remove(conversationId);
    }

    int size() {
        return cache.size();
    }

    private Mono<Facts> lookup(String conversationId, Ref mustInclude, int rechecksLeft) {
        return Mono.defer(() -> queries.facts(conversationId))
                .filter(facts -> !facts.participants().isEmpty())
                .flatMap(facts -> {
                    if (mustInclude != null && !facts.has(mustInclude)) {
                        return rechecksLeft == 0 ? Mono.just(facts)
                                : Mono.delay(attach.getRecheckInterval()).then(lookup(conversationId, mustInclude, rechecksLeft - 1));
                    }
                    remember(conversationId, facts);
                    return Mono.just(facts);
                })
                .switchIfEmpty(Mono.defer(() -> rechecksLeft == 0 ? Mono.empty()
                        : Mono.delay(attach.getRecheckInterval()).then(lookup(conversationId, mustInclude, rechecksLeft - 1))));
    }

    private void remember(String conversationId, Facts facts) {
        if (cache.size() >= CAP) {
            Instant now = clock.instant();
            cache.entrySet().removeIf(e -> !e.getValue().readAt().plus(ttl).isAfter(now));
            if (cache.size() >= CAP) {
                cache.clear();
            }
        }
        cache.put(conversationId, new Entry(facts, clock.instant()));
    }
}
