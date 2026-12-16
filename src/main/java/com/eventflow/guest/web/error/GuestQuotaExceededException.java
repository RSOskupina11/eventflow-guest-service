package com.eventflow.guest.web.error;

public class GuestQuotaExceededException extends RuntimeException {
    public GuestQuotaExceededException(int maxGuests) {
        super("Maximum guests per event reached (" + maxGuests + ")");
    }
}
