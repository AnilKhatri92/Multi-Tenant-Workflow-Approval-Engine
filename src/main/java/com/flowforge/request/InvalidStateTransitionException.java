package com.flowforge.request;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class InvalidStateTransitionException extends ResponseStatusException {
    public InvalidStateTransitionException(String message) {
        super(HttpStatus.CONFLICT, message);
    }
}
