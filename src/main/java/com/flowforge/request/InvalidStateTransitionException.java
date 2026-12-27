package com.flowforge.request;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * Signals a disallowed instance or task transition, stale task action, or ineligible escalation.
 * The API renders the failure as HTTP 409 Conflict problem details.
 */
public final class InvalidStateTransitionException extends ResponseStatusException {
    /**
     * Creates a transition conflict.
     *
     * @param message detail exposed in the problem response
     */
    public InvalidStateTransitionException(String message) {
        super(HttpStatus.CONFLICT, message);
    }
}
