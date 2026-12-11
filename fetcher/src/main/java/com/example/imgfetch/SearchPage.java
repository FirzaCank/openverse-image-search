package com.example.imgfetch;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SearchPage(
        @JsonProperty("page_count") int pageCount,
        List<ImageHit> results) {

    public SearchPage {
        results = results == null ? List.of() : results;
    }
}
