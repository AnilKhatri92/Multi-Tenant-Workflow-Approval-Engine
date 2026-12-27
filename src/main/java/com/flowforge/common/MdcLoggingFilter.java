package com.flowforge.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Assigns a fresh trace ID to the request's logging context and response header.
 */
public final class MdcLoggingFilter extends OncePerRequestFilter {
    /**
     * Sets {@code X-Trace-Id} and removes the trace MDC entry in {@code finally}
     * after the downstream chain completes or fails.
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
        String traceId = UUID.randomUUID().toString();
        MDC.put("traceId", traceId);
        response.setHeader("X-Trace-Id", traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove("traceId");
        }
    }
}
