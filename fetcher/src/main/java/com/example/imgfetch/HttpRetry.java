package com.example.imgfetch;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class HttpRetry {

    static final int MAX_CALLS = 4;
    static final Duration MAX_WAIT = Duration.ofSeconds(30);
    private static final int TOO_MANY_REQUESTS = 429;

    private final Sleeper sleeper;
    private final LongSupplier jitterMillis;

    @Autowired
    public HttpRetry(Sleeper sleeper) {
        this(sleeper, () -> ThreadLocalRandom.current().nextLong(501));
    }

    HttpRetry(Sleeper sleeper, LongSupplier jitterMillis) {
        this.sleeper = sleeper;
        this.jitterMillis = jitterMillis;
    }

    public <T> T call(Supplier<T> action) {
        for (int attempt = 1; ; attempt++) {
            try {
                return action.get();
            } catch (RestClientResponseException e) {
                int status = e.getStatusCode().value();
                if (status != TOO_MANY_REQUESTS && !e.getStatusCode().is5xxServerError()) {
                    throw e;
                }
                if (attempt == MAX_CALLS) {
                    if (status == TOO_MANY_REQUESTS) {
                        throw new RateLimitedException("Still rate limited after " + MAX_CALLS + " calls", e);
                    }
                    throw e;
                }
                Duration wait = retryAfter(e).orElse(backoff(attempt));
                if (wait.compareTo(MAX_WAIT) > 0) {
                    throw new RateLimitedException("Server asks to wait " + wait.toSeconds() + " s", e);
                }
                sleeper.sleep(wait);
            } catch (ResourceAccessException e) {
                if (attempt == MAX_CALLS) {
                    throw e;
                }
                sleeper.sleep(backoff(attempt));
            }
        }
    }

    // 2 s, 4 s, 8 s plus jitter.
    private Duration backoff(int attempt) {
        Duration base = Duration.ofSeconds(1L << attempt);
        if (base.compareTo(MAX_WAIT) > 0) {
            base = MAX_WAIT;
        }
        return base.plusMillis(jitterMillis.getAsLong());
    }

    // Only the seconds form is read. A date form falls back to the backoff.
    private Optional<Duration> retryAfter(RestClientResponseException e) {
        if (e.getResponseHeaders() == null) {
            return Optional.empty();
        }
        String value = e.getResponseHeaders().getFirst("Retry-After");
        if (value == null) {
            return Optional.empty();
        }
        try {
            long seconds = Long.parseLong(value.trim());
            return seconds < 0 ? Optional.empty() : Optional.of(Duration.ofSeconds(seconds));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }
}
