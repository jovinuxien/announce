package org.linlinjava.announce.messaging.interfaces.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.linlinjava.announce.cqrs.command.CommandRejectedException;
import org.linlinjava.announce.messaging.application.ConversationQueries.Viewer;
import org.linlinjava.announce.messaging.infrastructure.live.LiveFrames;
import org.linlinjava.announce.messaging.infrastructure.live.LiveSessions;
import org.linlinjava.announce.messaging.infrastructure.live.LiveSink;
import org.linlinjava.announce.messaging.interfaces.Principals;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.socket.CloseStatus;
import org.springframework.web.reactive.socket.HandshakeInfo;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.WebSocketSession;
import reactor.core.publisher.Mono;

/**
 * {@code /ws/me}: the per-user notification channel of a member or a staff member, identified by {@code X-User-Id}
 * + {@code X-User-Type} as the other handlers are (4401 without a principal). It receives {@code activity} frames
 * for every conversation the caller takes part in, whatever page is open; the caller sends nothing but keep-alives
 * (a {@code ping} text frame is answered with {@code pong}, anything else is ignored). Pings, idle and
 * slow-consumer closes: {@link SocketLifecycle}.
 */
@Component
public class MeWebSocketHandler implements WebSocketHandler {

    private final LiveSessions sessions;
    private final LiveFrames frames;
    private final SocketLifecycle lifecycle;
    private final ObjectMapper objectMapper;

    public MeWebSocketHandler(LiveSessions sessions, LiveFrames frames, SocketLifecycle lifecycle, ObjectMapper objectMapper) {
        this.sessions = sessions;
        this.frames = frames;
        this.lifecycle = lifecycle;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> handle(WebSocketSession session) {
        HandshakeInfo handshake = session.getHandshakeInfo();
        Viewer viewer;
        try {
            viewer = Principals.viewer(handshake.getHeaders());
            if (viewer.staff()) {
                Principals.staff(handshake.getHeaders());
            }
        } catch (CommandRejectedException | IllegalArgumentException e) {
            return session.close(new CloseStatus(ConversationWebSocketHandler.NOT_AUTHENTICATED, e.getMessage()));
        }
        LiveSink sink = sessions.attachUser(viewer.type(), viewer.id());
        return lifecycle.run(session, sink, text -> {
                    if (isPing(text)) {
                        sink.emit(frames.pong());
                    }
                    return Mono.empty();
                })
                .doFinally(signal -> sessions.detachUser(viewer.type(), viewer.id(), sink));
    }

    private boolean isPing(String text) {
        try {
            return "ping".equals(objectMapper.readTree(text).path("type").asText());
        } catch (Exception e) {
            return false;
        }
    }
}
