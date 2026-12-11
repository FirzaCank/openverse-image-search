package com.example.imgfetch;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class FetchJob {

    public enum Status { RUNNING, DONE, RATE_LIMITED, FAILED }

    private final String id;
    private final List<String> classes;
    private final int perClass;
    // Results are immutable records that the job thread replaces. The status endpoint reads a copy.
    private final Map<String, ClassResult> results = Collections.synchronizedMap(new LinkedHashMap<>());
    private volatile Status status = Status.RUNNING;
    private volatile String message;

    public FetchJob(String id, List<String> classes, int perClass) {
        this.id = id;
        this.classes = List.copyOf(classes);
        this.perClass = perClass;
        this.classes.forEach(c -> results.put(c, new ClassResult(0, 0, 0, null)));
    }

    public String id() {
        return id;
    }

    public List<String> classes() {
        return classes;
    }

    public int perClass() {
        return perClass;
    }

    void update(String imageClass, ClassResult result) {
        results.put(imageClass, result);
    }

    void finish(Status finalStatus, String finalMessage) {
        this.message = finalMessage;
        this.status = finalStatus;
    }

    public JobSnapshot snapshot() {
        Map<String, ClassResult> copy;
        synchronized (results) {
            copy = new LinkedHashMap<>(results);
        }
        int saved = copy.values().stream().mapToInt(ClassResult::saved).sum();
        int existing = copy.values().stream().mapToInt(ClassResult::existing).sum();
        int failed = copy.values().stream().mapToInt(ClassResult::failed).sum();
        return new JobSnapshot(id, status, perClass, saved, existing, failed, copy, message);
    }
}
