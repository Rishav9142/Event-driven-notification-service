package dev.notifyflow.live;

import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.*;
import org.springframework.web.socket.config.annotation.*;

@Configuration
@EnableWebSocket
class LiveConfig implements WebSocketConfigurer {
    private final InboxHub hub;
    private final LiveTickets tickets;

    LiveConfig(InboxHub hub, LiveTickets tickets) {
        this.hub = hub;
        this.tickets = tickets;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(hub, "/ws/inbox").addInterceptors(tickets);
    }

    @Bean
    RedisMessageListenerContainer inboxMessages(RedisConnectionFactory connection) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connection);
        container.addMessageListener((message, pattern) ->
                hub.broadcast(new String(message.getBody(), StandardCharsets.UTF_8)),
                new ChannelTopic(InboxHub.CHANNEL));
        return container;
    }
}
