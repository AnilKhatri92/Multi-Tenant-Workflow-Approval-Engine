package com.flowforge.common;

import jakarta.persistence.OptimisticLockException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Renders MVC failures as trace-correlated problem details and suppresses internal details
 * from server-error responses.
 */
@RestControllerAdvice
class ProblemDetailAdvice extends ResponseEntityExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ProblemDetailAdvice.class);

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors().forEach(error ->
                errors.putIfAbsent(error.getField(), message(error.getDefaultMessage())));
        ex.getBindingResult().getGlobalErrors().forEach(error ->
                errors.putIfAbsent(error.getObjectName(), message(error.getDefaultMessage())));
        return invalid(ex, headers, status, request, errors, "Request validation failed");
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (status.is5xxServerError()) {
            LOG.error("Response validation failed", ex);
            return handleExceptionInternal(ex, null, headers, status, request);
        }
        Map<String, String> errors = new LinkedHashMap<>();
        for (var result : ex.getParameterValidationResults()) {
            String name = result.getMethodParameter().getParameterName();
            if (result instanceof org.springframework.validation.method.ParameterErrors parameterErrors) {
                parameterErrors.getFieldErrors().forEach(error ->
                        errors.putIfAbsent(error.getField(), message(error.getDefaultMessage())));
            } else {
                result.getResolvableErrors().forEach(error ->
                        errors.putIfAbsent(name == null ? "request" : name, message(error.getDefaultMessage())));
            }
        }
        return invalid(ex, headers, status, request, errors, "Request validation failed");
    }

    @Override
    protected ResponseEntity<Object> handleTypeMismatch(TypeMismatchException ex, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        String name = ex instanceof MethodArgumentTypeMismatchException argument ? argument.getName() : "request";
        return invalid(ex, headers, status, request, Map.of(name, "Invalid value"), "Request parameter has an invalid type");
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return invalid(ex, headers, status, request, Map.of("body", "Invalid JSON or field value"), "Could not read request body");
    }

    @Override
    protected ResponseEntity<Object> createResponseEntity(Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = !status.is5xxServerError() && body instanceof ProblemDetail existing
                ? existing : ProblemDetail.forStatusAndDetail(status, "The request could not be completed");
        Object errors = problem.getProperties() == null ? null : problem.getProperties().get("errors");
        ApiProblems.decorate(problem, ((ServletWebRequest) request).getRequest(), Map.of());
        if (errors != null) {
            problem.setProperty("errors", errors);
        }
        HttpHeaders output = new HttpHeaders();
        output.putAll(headers);
        output.setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        return super.createResponseEntity(problem, output, status, request);
    }

    /**
     * Maps Spring optimistic locking failures and JPA optimistic lock exceptions to HTTP 409.
     *
     * @param request request used to identify the problem instance
     * @return HTTP 409 problem details
     */
    @ExceptionHandler({OptimisticLockingFailureException.class, OptimisticLockException.class})
    ResponseEntity<ProblemDetail> optimistic(HttpServletRequest request) {
        return response(HttpStatus.CONFLICT, "The resource has changed", request);
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ProblemDetail> denied(HttpServletRequest request) {
        return response(HttpStatus.FORBIDDEN, "Access is denied", request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception ex, HttpServletRequest request) {
        LOG.error("Request processing failed", ex);
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "The request could not be completed", request);
    }

    private ResponseEntity<Object> invalid(Exception ex, HttpHeaders headers, HttpStatusCode status,
            WebRequest request, Map<String, String> errors, String detail) {
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("errors", errors);
        return handleExceptionInternal(ex, problem, headers, status, request);
    }

    private ResponseEntity<ProblemDetail> response(HttpStatus status, String detail, HttpServletRequest request) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(ApiProblems.create(status, detail, request));
    }

    private String message(String text) {
        return text == null ? "Invalid value" : text;
    }
}
