package com.example.imgfetch;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ImageHit(
        String id,
        String title,
        String creator,
        String license,
        @JsonProperty("license_url") String licenseUrl,
        @JsonProperty("foreign_landing_url") String landingUrl,
        List<Tag> tags) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Tag(String name) {
    }
}
