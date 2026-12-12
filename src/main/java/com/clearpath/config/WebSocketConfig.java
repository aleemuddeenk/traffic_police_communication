package com.clearpath.config;

import com.clearpath.security.AuthIdentityResolver;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import java.util.List;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final AuthIdentityResolver authIdentityResolver;

    public WebSocketConfig(AuthIdentityResolver authIdentityResolver) {
        this.authIdentityResolver = authIdentityResolver;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.enableSimpleBroker("/topic", "/queue");
        config.setApplicationDestinationPrefixes("/app");
        config.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns("*")
                .withSockJS();
        registry.addEndpoint("/ws-direct")
                .setAllowedOriginPatterns("*");
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (accessor != null && StompCommand.CONNECT.equals(accessor.getCommand())) {
                    List<String> authHeaders = accessor.getNativeHeader("Authorization");
                    String token = null;
                    if (authHeaders != null && !authHeaders.isEmpty()) {
                        String header = authHeaders.get(0);
                        token = header.startsWith("Bearer ") ? header.substring(7) : header;
                    }

                    if (token == null) {
                        List<String> tokenParams = accessor.getNativeHeader("token");
                        if (tokenParams != null && !tokenParams.isEmpty()) {
                            token = tokenParams.get(0);
                        }
                    }

                    if (token != null) {
                        authIdentityResolver.authenticateToken(token).ifPresent(auth -> {
                            Object principalObj = auth.getPrincipal();
                            String principalName = (principalObj instanceof UserDetails ud)
                                    ? ud.getUsername()
                                    : String.valueOf(principalObj);
                            // Set principal name cleanly ("CIV:<key>" for civilians, officerId for police)
                            accessor.setUser(new UsernamePasswordAuthenticationToken(
                                    principalName, null, auth.getAuthorities()));
                        });
                    }
                }
                return message;
            }
        });
    }
}
