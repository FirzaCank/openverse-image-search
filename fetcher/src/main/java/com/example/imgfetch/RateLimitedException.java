package com.example.imgfetch;

// Signals that the job must stop because the API asks for a long wait or the quota is gone.
public class RateLimitedException extends RuntimeException {

    public RateLimitedException(String message, Throwable cause) {
        super(message, cause);
    }
}
