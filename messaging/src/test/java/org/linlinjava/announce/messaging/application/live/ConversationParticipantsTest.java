package org.linlinjava.announce.messaging.application.live;

import org.junit.jupiter.api.Test;
import org.linlinjava.announce.messaging.application.ConversationQueries;
import org.linlinjava.announce.messaging.application.MessagingProperties;
import org.linlinjava.announce.messaging.application.live.ConversationParticipants.Facts;
import org.linlinjava.announce.messaging.application.live.ConversationParticipants.Ref;
import org.linlinjava.announce.messaging.domain.conversation.ParticipantType;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The participant look-up behind the per-user fan-out: one read per conversation per minute, an empty answer
 * looked up again (the projection trails) and never cached, a join evicting the entry.
 */
class ConversationParticipantsTest {

    static final Ref BUYER = new Ref(ParticipantType.USER, 7);
    static final Ref SELLER = new Ref(ParticipantType.USER, 8);
    static final Ref STAFF = new Ref(ParticipantType.ADMIN, 3);
    static final int RECHECKS = 3;

    final ConversationQueries queries = mock(ConversationQueries.class);
    final AtomicInteger reads = new AtomicInteger();
    final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-10-25T10:00:00Z"));
    final Clock clock = new Clock() {
        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };

    ConversationParticipants participants() {
        MessagingProperties properties = new MessagingProperties();
        properties.getAttach().setRechecks(RECHECKS);
        properties.getAttach().setRecheckInterval(Duration.ofMillis(5));
        return new ConversationParticipants(queries, properties, clock);
    }

    static Facts facts(Ref... refs) {
        return new Facts("c1", "LISTING", "a1", null, List.of(refs));
    }

    @Test
    void aLookUpIsServedFromTheCacheForAMinute() {
        when(queries.facts("c1")).thenReturn(Mono.fromSupplier(() -> {
            reads.incrementAndGet();
            return facts(BUYER, SELLER);
        }));
        ConversationParticipants cache = participants();
        assertThat(cache.of("c1").block()).isEqualTo(facts(BUYER, SELLER));
        now.updateAndGet(t -> t.plusSeconds(59));
        assertThat(cache.of("c1").block().participants()).containsExactly(BUYER, SELLER);
        assertThat(reads).hasValue(1);

        now.updateAndGet(t -> t.plusSeconds(2));
        assertThat(cache.of("c1").block().participants()).containsExactly(BUYER, SELLER);
        assertThat(reads).as("read again once the entry expired").hasValue(2);
    }

    @Test
    void anEmptyAnswerIsLookedUpAgainAndNeverCached() {
        // the projection writes the rows after two look-ups found nothing
        when(queries.facts("c1")).thenReturn(Mono.defer(() -> reads.incrementAndGet() <= 2 ? Mono.empty() : Mono.just(facts(BUYER, SELLER))));
        ConversationParticipants cache = participants();
        assertThat(cache.of("c1").block().participants()).containsExactly(BUYER, SELLER);
        assertThat(reads).hasValue(3);
        assertThat(cache.size()).isEqualTo(1);

        // a conversation that never appears answers empty once the rechecks are used up, and leaves no entry
        reads.set(0);
        when(queries.facts("c2")).thenReturn(Mono.defer(() -> {
            reads.incrementAndGet();
            return Mono.empty();
        }));
        assertThat(cache.of("c2").blockOptional()).isEmpty();
        assertThat(reads).hasValue(1 + RECHECKS);
        assertThat(cache.size()).isEqualTo(1);
        // a row without participants counts as not there
        when(queries.facts("c3")).thenReturn(Mono.just(new Facts("c3", "SUPPORT", null, "s", List.of())));
        assertThat(cache.of("c3").blockOptional()).isEmpty();
    }

    @Test
    void aJoinEvictsTheEntryAndTheNewParticipantIsWaitedFor() {
        AtomicReference<Facts> row = new AtomicReference<>(facts(BUYER));
        when(queries.facts("c1")).thenReturn(Mono.fromSupplier(() -> {
            reads.incrementAndGet();
            return row.get();
        }));
        ConversationParticipants cache = participants();
        assertThat(cache.of("c1").block().participants()).containsExactly(BUYER);

        cache.evict("c1");
        assertThat(cache.size()).isZero();
        // the JOINED record arrived before the projection wrote the staff row: looked up again until it is there
        reads.set(0);
        when(queries.facts("c1")).thenReturn(Mono.fromSupplier(() -> reads.incrementAndGet() < 3 ? facts(BUYER) : facts(BUYER, STAFF)));
        assertThat(cache.of("c1", STAFF).block().participants()).containsExactly(BUYER, STAFF);
        assertThat(reads).hasValue(3);
        // and the complete list is what the cache now serves
        assertThat(cache.of("c1").block().participants()).containsExactly(BUYER, STAFF);
        assertThat(reads).hasValue(3);
    }

    @Test
    void aParticipantThatNeverAppearsIsAnsweredWithoutCaching() {
        when(queries.facts("c1")).thenReturn(Mono.fromSupplier(() -> {
            reads.incrementAndGet();
            return facts(BUYER);
        }));
        ConversationParticipants cache = participants();
        assertThat(cache.of("c1", STAFF).block().participants()).containsExactly(BUYER);
        assertThat(reads).hasValue(1 + RECHECKS);
        assertThat(cache.size()).as("an incomplete answer is not kept").isZero();
    }
}
