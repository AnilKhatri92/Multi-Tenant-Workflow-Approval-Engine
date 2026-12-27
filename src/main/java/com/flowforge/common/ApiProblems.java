package com.flowforge.common;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

public final class ApiProblems {
    private ApiProblems() {}

    public static ProblemDetail create(HttpStatusCode status, String detail, HttpServletRequest request) {
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        decorate(problem, request, Map.of());
        return problem;
    }

    static void decorate(ProblemDetail problem, HttpServletRequest request, Map<String, String> errors) {
        HttpStatus known = HttpStatus.resolve(problem.getStatus());
        problem.setType(URI.create("urn:flowforge:problem:http-" + problem.getStatus()));
        if (known != null && problem.getTitle() == null) {
            problem.setTitle(known.getReasonPhrase());
        }
        if (problem.getDetail() == null) {
            problem.setDetail(problem.getTitle() == null ? "Request failed" : problem.getTitle());
        }
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("traceId", MDC.get("traceId"));
        problem.setProperty("errors", errors);
    }
}
