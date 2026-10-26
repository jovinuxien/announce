package org.linlinjava.announce.messaging.infrastructure.live;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Test;
import org.linlinjava.announce.messaging.application.live.ConversationParticipants.Facts;
import org.linlinjava.announce.messaging.application.live.ConversationParticipants.Ref;
import org.linlinjava.announce.messaging.application.live.ConversationStatusLive;
import org.linlinjava.announce.messaging.application.live.MessageLive;
import org.linlinjava.announce.messaging.application.live.QueueLive;
import org.linlinjava.announce.messaging.domain.conversation.ParticipantType;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The {@code activity} and {@code queue} frames: what they carry, and the preview rule. */
class LiveFramesPreviewTest {

    // as Spring Boot's mapper: ISO strings for dates
    final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules().disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    final LiveFrames frames = new LiveFrames(objectMapper);
    final LocalDateTime at = LocalDateTime.of(2026, 10, 25, 10, 12, 33);
    final Facts facts = new Facts("c1", "LISTING", "a1", null, List.of(new Ref(ParticipantType.USER, 7), new Ref(ParticipantType.USER, 8)));

    @Test
    void thePreviewIsTheFirst120CharactersOfTextAndSystemMessagesOnly() {
        String longText = "x".repeat(300);
        assertThat(LiveFrames.preview("TEXT", "Is it still available?")).isEqualTo("Is it still available?");
        assertThat(LiveFrames.preview("TEXT", longText)).hasSize(LiveFrames.PREVIEW_LENGTH);
        assertThat(LiveFrames.preview("SYSTEM", "Payment received.")).isEqualTo("Payment received.");
        assertThat(LiveFrames.preview("OFFER", "900")).isEmpty();
        assertThat(LiveFrames.preview("IMAGE", "https://x/y.jpg")).isEmpty();
        assertThat(LiveFrames.preview("TEXT", null)).isEmpty();
    }

    @Test
    void theActivityFrameCarriesTheConversationAndTheMessage() throws Exception {
        MessageLive live = new MessageLive("c1", "m1", 12, "USER", 7, "TEXT", "Is it still available?", null, null, null, "cm1", at);
        JsonNode frame = objectMapper.readTree(frames.activity(live, facts));
        assertThat(frame.get("type").asText()).isEqualTo("activity");
        assertThat(frame.get("conversationId").asText()).isEqualTo("c1");
        assertThat(frame.get("conversationType").asText()).isEqualTo("LISTING");
        assertThat(frame.get("announceId").asText()).isEqualTo("a1");
        assertThat(frame.get("subject").isNull()).isTrue();
        assertThat(frame.get("messageId").asText()).isEqualTo("m1");
        assertThat(frame.get("seq").asInt()).isEqualTo(12);
        assertThat(frame.get("senderType").asText()).isEqualTo("USER");
        assertThat(frame.get("senderId").asInt()).isEqualTo(7);
        assertThat(frame.get("contentType").asText()).isEqualTo("TEXT");
        assertThat(frame.get("preview").asText()).isEqualTo("Is it still available?");
        assertThat(frame.get("at").asText()).startsWith("2026-10-25T10:12:33");
        assertThat(frame.has("content")).as("the full content stays in the message frame").isFalse();
    }

    @Test
    void theJoinActivityHasNoMessageAndTheStaffMemberAsSender() throws Exception {
        ConversationStatusLive live = new ConversationStatusLive("c1", ConversationStatusLive.JOINED, "OPEN", null, null, null, "ADMIN", 3, at);
        JsonNode frame = objectMapper.readTree(frames.joined(live, new Facts("c1", "SUPPORT", null, "Where is my parcel?", facts.participants())));
        assertThat(frame.get("type").asText()).isEqualTo("activity");
        assertThat(frame.get("conversationType").asText()).isEqualTo("SUPPORT");
        assertThat(frame.get("subject").asText()).isEqualTo("Where is my parcel?");
        assertThat(frame.get("messageId").isNull()).isTrue();
        assertThat(frame.get("seq").asInt()).isZero();
        assertThat(frame.get("senderType").asText()).isEqualTo("ADMIN");
        assertThat(frame.get("senderId").asInt()).isEqualTo(3);
        assertThat(frame.get("contentType").isNull()).isTrue();
        assertThat(frame.get("preview").isNull()).isTrue();
    }

    @Test
    void theQueueFrameNamesTheConversationSubjectAndMember() throws Exception {
        JsonNode frame = objectMapper.readTree(frames.queue(new QueueLive("c9", "Where is my parcel?", 7, at)));
        assertThat(frame.get("type").asText()).isEqualTo("queue");
        assertThat(frame.get("conversationId").asText()).isEqualTo("c9");
        assertThat(frame.get("subject").asText()).isEqualTo("Where is my parcel?");
        assertThat(frame.get("memberId").asInt()).isEqualTo(7);
        assertThat(frame.get("at").asText()).startsWith("2026-10-25T10:12:33");
    }
}
