package com.example.imgfetch;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "fetcher")
public record FetcherProperties(
        String baseUrl,
        List<String> classes,
        int perClass,
        int maxPages,
        Duration pacing,
        String dataDir) {
}
