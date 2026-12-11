package com.example.imgfetch;

import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record JobSnapshot(
        String jobId,
        FetchJob.Status status,
        int perClass,
        int saved,
        int existing,
        int failed,
        Map<String, ClassResult> classes,
        String message) {
}
