package com.example.imgfetch;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;

@Service
public class FetchJobService {

    private static final Logger LOG = LoggerFactory.getLogger(FetchJobService.class);

    private final OpenverseClient client;
    private final ImageStore store;
    private final MetadataWriter metadata;
    private final Sleeper sleeper;
    private final FetcherProperties properties;
    private final TaskExecutor executor;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final Map<String, FetchJob> jobs = new ConcurrentHashMap<>();

    public FetchJobService(OpenverseClient client, ImageStore store, MetadataWriter metadata, Sleeper sleeper,
            FetcherProperties properties, TaskExecutor applicationTaskExecutor) {
        this.client = client;
        this.store = store;
        this.metadata = metadata;
        this.sleeper = sleeper;
        this.properties = properties;
        this.executor = applicationTaskExecutor;
    }

    public FetchJob start(List<String> classes, Integer perClass) {
        // compareAndSet is atomic, so two requests cannot both start a job.
        if (!running.compareAndSet(false, true)) {
            throw new JobAlreadyRunningException();
        }
        try {
            List<String> chosen = classes == null || classes.isEmpty() ? properties.classes() : classes;
            FetchJob job = new FetchJob(UUID.randomUUID().toString(), chosen,
                    perClass == null ? properties.perClass() : perClass);
            jobs.put(job.id(), job);
            executor.execute(() -> runAndRelease(job));
            return job;
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
    }

    public Optional<FetchJob> find(String id) {
        return Optional.ofNullable(jobs.get(id));
    }

    private void runAndRelease(FetchJob job) {
        try {
            run(job);
        } finally {
            running.set(false);
        }
    }

    private void run(FetchJob job) {
        boolean classFailed = false;
        try {
            for (String imageClass : job.classes()) {
                classFailed |= runClass(job, imageClass);
            }
            job.finish(classFailed ? FetchJob.Status.FAILED : FetchJob.Status.DONE,
                    classFailed ? "At least one class failed. See class errors." : null);
        } catch (RateLimitedException e) {
            LOG.warn("Job {} stopped: {}", job.id(), e.getMessage());
            job.finish(FetchJob.Status.RATE_LIMITED, e.getMessage());
        } catch (RuntimeException e) {
            LOG.error("Job {} failed", job.id(), e);
            job.finish(FetchJob.Status.FAILED, e.toString());
        }
    }

    // Returns true when the search for this class failed.
    private boolean runClass(FetchJob job, String imageClass) {
        int saved = 0;
        int existing = 0;
        int failed = 0;
        String error = null;
        Set<String> seen = new HashSet<>();
        for (int page = 1; page <= properties.maxPages() && saved + existing < job.perClass(); page++) {
            SearchPage result;
            try {
                sleeper.sleep(properties.pacing());
                result = client.search(imageClass, page);
            } catch (RestClientException e) {
                error = "Search page " + page + " failed: " + e.getMessage();
                break;
            }
            if (result.results().isEmpty()) {
                break;
            }
            for (ImageHit hit : result.results()) {
                if (saved + existing >= job.perClass()) {
                    break;
                }
                if (!seen.add(String.valueOf(hit.id()))) {
                    continue;
                }
                if (!ImageStore.isSafeId(hit.id())) {
                    failed++;
                } else if (store.exists(hit.id())) {
                    existing++;
                    metadata.record(hit, imageClass);
                } else if (download(hit)) {
                    saved++;
                    metadata.record(hit, imageClass);
                } else {
                    failed++;
                }
                job.update(imageClass, new ClassResult(saved, existing, failed, error));
            }
            if (page >= result.pageCount()) {
                break;
            }
        }
        job.update(imageClass, new ClassResult(saved, existing, failed, error));
        return error != null;
    }

    private boolean download(ImageHit hit) {
        try {
            sleeper.sleep(properties.pacing());
            Thumbnail thumbnail = client.downloadThumbnail(hit.id());
            store.save(hit.id(), thumbnail.extension(), thumbnail.bytes());
            return true;
        } catch (RestClientException | UnsupportedImageTypeException e) {
            LOG.info("Skip image {}: {}", hit.id(), e.getMessage());
            return false;
        }
    }
}
