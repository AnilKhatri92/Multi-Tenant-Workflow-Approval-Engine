package com.flowforge.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flowforge.common.ApiProblems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

/**
 * Adds JSON problem bodies to bearer authentication and authorization failures
 * while retaining Spring Security's challenge headers.
 */
@Component
class SecurityProblems implements AuthenticationEntryPoint, AccessDeniedHandler {
    private final BearerTokenAuthenticationEntryPoint entryPoint = new BearerTokenAuthenticationEntryPoint();
    private final BearerTokenAccessDeniedHandler deniedHandler = new BearerTokenAccessDeniedHandler();
    private final ObjectMapper json;

    SecurityProblems(ObjectMapper json) {
        this.json = json;
    }

    /**
     * Writes the problem for failed or required bearer authentication.
     *
     * @param request incoming servlet request
     * @param response response receiving the challenge and body
     * @param failure authentication failure used by the bearer entry point
     * @throws IOException if response serialization or writing fails
     */
    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException failure)
            throws IOException {
        entryPoint.commence(request, response, failure);
        write(request, response, "Bearer authentication failed or is required");
    }

    /**
     * Writes the problem for bearer authorization denial.
     *
     * @param request incoming servlet request
     * @param response response receiving denial status and body
     * @param failure access decision failure
     * @throws IOException if response serialization or writing fails
     */
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException failure)
            throws IOException {
        deniedHandler.handle(request, response, failure);
        write(request, response, "Access is denied");
    }

    private void write(HttpServletRequest request, HttpServletResponse response, String detail) throws IOException {
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        var problem = ApiProblems.create(HttpStatus.valueOf(response.getStatus()), detail, request);
        // Write bytes instead of letting Jackson close the servlet output stream.
        response.getOutputStream().write(json.writeValueAsBytes(problem));
    }
}
