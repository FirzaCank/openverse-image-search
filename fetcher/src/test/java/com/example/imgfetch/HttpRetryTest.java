package com.example.imgfetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

class HttpRetryTest {

    private final RecordingSleeper sleeper = new RecordingSleeper();
    // Fixed jitter of 100 ms keeps the sleep values exact.
    private final HttpRetry retry = new HttpRetry(sleeper, () -> 100);

    // Replays the given outcomes in order: an exception is thrown, anything else is returned.
    private static final class Script implements Supplier<String> {
        private final Deque<Object> outcomes;
        int calls;

        Script(Object... outcomes) {
            this.outcomes = new ArrayDeque<>(List.of(outcomes));
        }

        @Override
        public String get() {
            calls++;
            Object next = outcomes.removeFirst();
            if (next instanceof RuntimeException e) {
                throw e;
            }
            return (String) next;
        }
    }

    private static RestClientResponseException status(HttpStatus status, String retryAfter) {
        HttpHeaders headers = new HttpHeaders();
        if (retryAfter != null) {
            headers.set("Retry-After", retryAfter);
        }
        return status.is4xxClientError()
                ? HttpClientErrorException.create(status, status.getReasonPhrase(), headers, new byte[0], null)
                : HttpServerErrorException.create(status, status.getReasonPhrase(), headers, new byte[0], null);
    }

    private static RestClientResponseException status(HttpStatus status) {
        return status(status, null);
    }

    @Test
    void successOnFirstCallDoesNotSleep() {
        Script script = new Script("ok");
        assertThat(retry.call(script)).isEqualTo("ok");
        assertThat(script.calls).isEqualTo(1);
        assertThat(sleeper.sleeps).isEmpty();
    }

    @Test
    void retriesOn429ThenSucceeds() {
        Script script = new Script(status(HttpStatus.TOO_MANY_REQUESTS), "ok");
        assertThat(retry.call(script)).isEqualTo("ok");
        assertThat(script.calls).isEqualTo(2);
        assertThat(sleeper.sleeps).containsExactly(Duration.ofMillis(2100));
    }

    @Test
    void usesRetryAfterSecondsWithoutJitter() {
        Script script = new Script(status(HttpStatus.TOO_MANY_REQUESTS, "3"), "ok");
        retry.call(script);
        assertThat(sleeper.sleeps).containsExactly(Duration.ofSeconds(3));
    }

    @Test
    void retryAfterOf30SecondsIsStillAccepted() {
        Script script = new Script(status(HttpStatus.TOO_MANY_REQUESTS, "30"), "ok");
        retry.call(script);
        assertThat(sleeper.sleeps).containsExactly(Duration.ofSeconds(30));
    }

    @Test
    void retryAfterAbove30SecondsStopsWithoutSleeping() {
        Script script = new Script(status(HttpStatus.TOO_MANY_REQUESTS, "120"));
        assertThatThrownBy(() -> retry.call(script)).isInstanceOf(RateLimitedException.class);
        assertThat(script.calls).isEqualTo(1);
        assertThat(sleeper.sleeps).isEmpty();
    }

    @Test
    void invalidRetryAfterFallsBackToBackoff() {
        Script script = new Script(status(HttpStatus.TOO_MANY_REQUESTS, "Wed, 21 Oct 2026 07:28:00 GMT"), "ok");
        retry.call(script);
        assertThat(sleeper.sleeps).containsExactly(Duration.ofMillis(2100));
    }

    @Test
    void negativeRetryAfterFallsBackToBackoff() {
        Script script = new Script(status(HttpStatus.TOO_MANY_REQUESTS, "-5"), "ok");
        retry.call(script);
        assertThat(sleeper.sleeps).containsExactly(Duration.ofMillis(2100));
    }

    @Test
    void backoffIsTwoFourEightSeconds() {
        Script script = new Script(status(HttpStatus.INTERNAL_SERVER_ERROR), status(HttpStatus.BAD_GATEWAY),
                status(HttpStatus.SERVICE_UNAVAILABLE), "ok");
        assertThat(retry.call(script)).isEqualTo("ok");
        assertThat(script.calls).isEqualTo(4);
        assertThat(sleeper.sleeps)
                .containsExactly(Duration.ofMillis(2100), Duration.ofMillis(4100), Duration.ofMillis(8100));
    }

    @Test
    void serverErrorFourTimesGivesUpWithOriginalException() {
        Script script = new Script(status(HttpStatus.INTERNAL_SERVER_ERROR), status(HttpStatus.INTERNAL_SERVER_ERROR),
                status(HttpStatus.INTERNAL_SERVER_ERROR), status(HttpStatus.INTERNAL_SERVER_ERROR));
        assertThatThrownBy(() -> retry.call(script)).isInstanceOf(HttpServerErrorException.class);
        assertThat(script.calls).isEqualTo(4);
        assertThat(sleeper.sleeps).hasSize(3);
    }

    @Test
    void tooManyRequestsFourTimesIsRateLimited() {
        Script script = new Script(status(HttpStatus.TOO_MANY_REQUESTS), status(HttpStatus.TOO_MANY_REQUESTS),
                status(HttpStatus.TOO_MANY_REQUESTS), status(HttpStatus.TOO_MANY_REQUESTS));
        assertThatThrownBy(() -> retry.call(script)).isInstanceOf(RateLimitedException.class);
        assertThat(script.calls).isEqualTo(4);
        assertThat(sleeper.sleeps).hasSize(3);
    }

    @Test
    void serverErrorWithLongRetryAfterIsRateLimited() {
        Script script = new Script(status(HttpStatus.SERVICE_UNAVAILABLE, "600"));
        assertThatThrownBy(() -> retry.call(script)).isInstanceOf(RateLimitedException.class);
        assertThat(script.calls).isEqualTo(1);
    }

    @Test
    void clientErrorsAreNotRetried() {
        for (HttpStatus s : List.of(HttpStatus.BAD_REQUEST, HttpStatus.UNAUTHORIZED, HttpStatus.FORBIDDEN,
                HttpStatus.NOT_FOUND, HttpStatus.FAILED_DEPENDENCY)) {
            Script script = new Script(status(s));
            assertThatThrownBy(() -> retry.call(script))
                    .as("status %s", s.value())
                    .isInstanceOf(HttpClientErrorException.class);
            assertThat(script.calls).as("calls for %s", s.value()).isEqualTo(1);
        }
        assertThat(sleeper.sleeps).isEmpty();
    }

    @Test
    void timeoutIsRetried() {
        Script script = new Script(new ResourceAccessException("timeout", new IOException("timed out")), "ok");
        assertThat(retry.call(script)).isEqualTo("ok");
        assertThat(script.calls).isEqualTo(2);
        assertThat(sleeper.sleeps).containsExactly(Duration.ofMillis(2100));
    }

    @Test
    void timeoutFourTimesGivesUp() {
        ResourceAccessException timeout = new ResourceAccessException("timeout", new IOException("timed out"));
        Script script = new Script(timeout, timeout, timeout, timeout);
        assertThatThrownBy(() -> retry.call(script)).isInstanceOf(ResourceAccessException.class);
        assertThat(script.calls).isEqualTo(4);
        assertThat(sleeper.sleeps).hasSize(3);
    }

    @Test
    void otherExceptionsPassThrough() {
        Script script = new Script(new IllegalStateException("bug"));
        assertThatThrownBy(() -> retry.call(script)).isInstanceOf(IllegalStateException.class);
        assertThat(script.calls).isEqualTo(1);
    }

    @Test
    void defaultConstructorJitterStaysUnder500Ms() {
        RecordingSleeper own = new RecordingSleeper();
        HttpRetry real = new HttpRetry(own);
        real.call(new Script(status(HttpStatus.INTERNAL_SERVER_ERROR), "ok"));
        assertThat(own.sleeps.get(0)).isBetween(Duration.ofSeconds(2), Duration.ofMillis(2500));
    }
}
