package com.eventflow.guest.web.error;

public class DuplicateGuestException extends RuntimeException {
    public DuplicateGuestException(String email) {
        super("Guest with email '" + email + "' already exists for this event");
    }
}
