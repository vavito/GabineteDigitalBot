package br.com.gabinetedigital.telegram;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Restricts an app instance exposed through a temporary public tunnel to Telegram webhook traffic. */
@Component
@ConditionalOnProperty(prefix = "app.security", name = "public-webhook-only", havingValue = "true")
public class PublicWebhookOnlyFilter extends OncePerRequestFilter {
    private static final String WEBHOOK_PATH = "/api/telegram/webhook";
    private static final String HEALTH_PATH = "/actuator/health";
    private static final String GOOGLE_OAUTH_CALLBACK = "/api/integrations/google/oauth/callback";
    private static final String GOOGLE_OAUTH_START = "/api/integrations/google/oauth/start";
    private static final String GOOGLE_OAUTH_STATUS = "/api/integrations/google/oauth/status";
    private static final String GOOGLE_OAUTH_DISCONNECT = "/api/integrations/google/oauth/disconnect";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        boolean webhook = "POST".equals(request.getMethod()) && WEBHOOK_PATH.equals(request.getServletPath());
        boolean health = "GET".equals(request.getMethod()) && HEALTH_PATH.equals(request.getServletPath());
        boolean googleCallback = "GET".equals(request.getMethod()) && GOOGLE_OAUTH_CALLBACK.equals(request.getServletPath());
        boolean googleStart = "POST".equals(request.getMethod()) && GOOGLE_OAUTH_START.equals(request.getServletPath());
        boolean googleStatus = "GET".equals(request.getMethod()) && GOOGLE_OAUTH_STATUS.equals(request.getServletPath());
        boolean googleDisconnect = "POST".equals(request.getMethod()) && GOOGLE_OAUTH_DISCONNECT.equals(request.getServletPath());
        if (!webhook && !health && !googleCallback && !googleStart && !googleStatus && !googleDisconnect) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            response.setHeader("Cache-Control", "no-store");
            return;
        }
        chain.doFilter(request, response);
    }
}
