package org.linlinjava.announce.messaging.infrastructure.live;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.linlinjava.announce.messaging.application.live.BulletinLive;
import org.linlinjava.announce.messaging.application.live.ConversationParticipants.Facts;
import org.linlinjava.announce.messaging.application.live.ConversationStatusLive;
import org.linlinjava.announce.messaging.application.live.MessageLive;
import org.linlinjava.announce.messaging.application.live.QueueLive;
import org.linlinjava.announce.messaging.domain.conversation.ContentType;
import org.linlinjava.announce.messaging.domain.conversation.PostResult;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The JSON frames a WebSocket client receives. Every frame carries a {@code type}: {@code message},
 * {@code status}, {@code bulletin}, {@code activity}, {@code queue} (from the live topic), {@code ack}, {@code error},
 * {@code pong} (answers to the client's own frames). See {@code doc/messaging-context.md}.
 */
@Component
public class LiveFrames {

    public static final String MESSAGE = "message";
    public static final String STATUS = "status";
    public static final String BULLETIN = "bulletin";
    public static final String ACTIVITY = "activity";
    public static final String QUEUE = "queue";
    public static final String ACK = "ack";
    public static final String ERROR = "error";
    public static final String PONG = "pong";

    /** Characters of a message's content an {@code activity} frame carries. */
    public static final int PREVIEW_LENGTH = 120;

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;

    public LiveFrames(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String message(MessageLive live) {
        return frame(MESSAGE, live);
    }

    public String status(ConversationStatusLive live) {
        return frame(STATUS, live);
    }

    public String bulletin(BulletinLive live) {
        return frame(BULLETIN, live);
    }

    /**
     * What a participant sees about a message posted in one of their conversations, whatever page is open:
     * the conversation (type, announce, subject), the message (id, seq, sender, content type), and a preview.
     */
    public String activity(MessageLive live, Facts facts) {
        Map<String, Object> frame = activityFrame(facts);
        frame.put("messageId", live.messageId());
        frame.put("seq", live.seq());
        frame.put("senderType", live.senderType());
        frame.put("senderId", live.senderId());
        frame.put("contentType", live.contentType());
        frame.put("preview", preview(live.contentType(), live.content()));
        frame.put("at", live.sentAt());
        return write(frame);
    }

    /**
     * The {@code activity} a member sees when staff joined their support conversation: no message ({@code messageId},
     * {@code contentType} and {@code preview} null, {@code seq} 0), the sender is the staff member.
     */
    public String joined(ConversationStatusLive live, Facts facts) {
        Map<String, Object> frame = activityFrame(facts);
        frame.put("messageId", null);
        frame.put("seq", 0);
        frame.put("senderType", live.participantType());
        frame.put("senderId", live.participantId());
        frame.put("contentType", null);
        frame.put("preview", null);
        frame.put("at", live.at());
        return write(frame);
    }

    public String queue(QueueLive live) {
        return frame(QUEUE, live);
    }

    /** The first {@link #PREVIEW_LENGTH} characters for TEXT and SYSTEM; empty for OFFER and IMAGE (the client words those). */
    public static String preview(String contentType, String content) {
        if (content == null || ContentType.OFFER.name().equals(contentType) || ContentType.IMAGE.name().equals(contentType)) {
            return "";
        }
        return content.length() <= PREVIEW_LENGTH ? content : content.substring(0, PREVIEW_LENGTH);
    }

    /** Acknowledges a frame the client sent; {@code action} is the client's frame type. */
    public String ack(String action, PostResult result) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", ACK);
        frame.put("action", action);
        if (result != null) {
            frame.putAll(objectMapper.convertValue(result, MAP));
        }
        return write(frame);
    }

    public String error(String action, String clientMsgId, int status, String code, String detail) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", ERROR);
        frame.put("action", action);
        if (clientMsgId != null) {
            frame.put("clientMsgId", clientMsgId);
        }
        frame.put("status", status);
        frame.put("code", code);
        frame.put("detail", detail);
        return write(frame);
    }

    public String pong() {
        return write(Map.of("type", PONG));
    }

    private static Map<String, Object> activityFrame(Facts facts) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", ACTIVITY);
        frame.put("conversationId", facts.conversationId());
        frame.put("conversationType", facts.type());
        frame.put("announceId", facts.announceId());
        frame.put("subject", facts.subject());
        return frame;
    }

    private String frame(String type, Object payload) {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("type", type);
        frame.putAll(objectMapper.convertValue(payload, MAP));
        return write(frame);
    }

    private String write(Map<String, Object> frame) {
        try {
            return objectMapper.writeValueAsString(frame);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialise live frame", e);
        }
    }
}
