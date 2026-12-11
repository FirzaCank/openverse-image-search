package com.example.imgfetch;

import java.time.Duration;

import org.springframework.stereotype.Component;

@Component
class ThreadSleeper implements Sleeper {

    @Override
    public void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            // Keep the interrupt flag so the job thread can stop.
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting", e);
        }
    }
}
