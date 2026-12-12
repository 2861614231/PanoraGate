package com.panora.gate.web.fortress.desktop;

import java.util.*;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.*;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.socket.SubProtocolCapable;

@Configuration
@EnableWebSocket
public class DesktopWebSocketConfiguration implements WebSocketConfigurer {
    private final DesktopTickets tickets;
    private final DesktopSessions sessions;
    public DesktopWebSocketConfiguration(DesktopTickets tickets,DesktopSessions sessions) { this.tickets=tickets; this.sessions=sessions; }
    @Override public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(new TerminalHandler(sessions),"/fortress/desktop/ws")
                .addInterceptors(new TicketHandshake(tickets)).setAllowedOrigins(tickets.allowedOrigins());
    }
    static final class TicketHandshake implements HandshakeInterceptor {
        private final DesktopTickets tickets;
        TicketHandshake(DesktopTickets tickets) { this.tickets=tickets; }
        @Override public boolean beforeHandshake(ServerHttpRequest request,ServerHttpResponse response,WebSocketHandler handler,Map<String,Object> attributes) {
            try {
                if(!(request instanceof ServletServerHttpRequest servlet) || request.getURI().getRawQuery()!=null) throw new IllegalArgumentException();
                var values=request.getHeaders().get("Sec-WebSocket-Protocol");
                var protocols=values==null?List.<String>of():Arrays.stream(String.join(",",values).split(",")).map(String::trim).toList();
                if(protocols.size()!=2 || !protocols.contains("panoragate")) throw new IllegalArgumentException();
                String ticket=protocols.stream().filter(p->p.startsWith("ticket.")).findFirst().orElseThrow().substring(7);
                attributes.put("desktopHandshake",tickets.consume(ticket,request.getHeaders().getOrigin(),servlet.getServletRequest().getRemoteAddr()));
                return true;
            } catch(Exception ex) { response.setStatusCode(HttpStatus.FORBIDDEN);return false; }
        }
        @Override public void afterHandshake(ServerHttpRequest request,ServerHttpResponse response,WebSocketHandler handler,Exception exception) { }
    }
    static final class TerminalHandler extends TextWebSocketHandler implements SubProtocolCapable {
        private final DesktopSessions sessions;
        TerminalHandler(DesktopSessions sessions) { this.sessions=sessions; }
        @Override public List<String> getSubProtocols() { return List.of("panoragate"); }
        @Override public void afterConnectionEstablished(WebSocketSession socket) throws Exception {
            socket.setTextMessageSizeLimit(131072);
            Object context=socket.getAttributes().remove("desktopHandshake");
            if(!(context instanceof DesktopTickets.Handshake auth)) {socket.close(CloseStatus.POLICY_VIOLATION);return;}
            sessions.register(socket,auth);
        }
        @Override protected void handleTextMessage(WebSocketSession socket,TextMessage message) { sessions.message(socket,message.getPayload()); }
        @Override public void afterConnectionClosed(WebSocketSession socket,CloseStatus status) { sessions.transportClosed(socket); }
        @Override public void handleTransportError(WebSocketSession socket,Throwable exception) { sessions.disconnected(socket); }
    }
}
