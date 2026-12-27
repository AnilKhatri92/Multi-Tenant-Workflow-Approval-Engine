package com.flowforge.tenant;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Binds tenant and user logging context from the authenticated JWT, never from request headers
 * or the body. It also logs completion and clears the request context on exit.
 */
public final class TenantFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(TenantFilter.class);
    /**
     * Runs the chain and logs completion while tenant and user context are available.
     * The {@code finally} blocks clear the context even if processing or logging fails.
     *
     * @param request incoming servlet request
     * @param response outgoing servlet response
     * @param chain downstream filter chain
     * @throws ServletException if servlet processing fails
     * @throws IOException if I/O fails during processing
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        long started = System.nanoTime();
        try {
            if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token
                    && token.isAuthenticated()) {
                TenantContext.bindRequest(UUID.fromString(token.getToken().getClaimAsString("tenant_id")));
                MDC.put("userId", token.getToken().getSubject());
            }
            chain.doFilter(request, response);
        } finally {
            try {
                LOG.atInfo().addKeyValue("method", request.getMethod())
                        .addKeyValue("status", response.getStatus())
                        .addKeyValue("durationMs", (System.nanoTime() - started) / 1_000_000)
                        .log("HTTP request completed");
            } finally {
                TenantContext.clear();
                MDC.remove("userId");
            }
        }
    }
}
