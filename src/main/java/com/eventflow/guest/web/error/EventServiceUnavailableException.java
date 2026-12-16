package com.eventflow.guest.web.error;

public class EventServiceUnavailableException extends RuntimeException {
    public EventServiceUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    public EventServiceUnavailableException(String message) {
        super(message);
    }
}
