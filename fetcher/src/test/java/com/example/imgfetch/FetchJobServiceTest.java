package com.example.imgfetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

class FetchJobServiceTest {

    @TempDir
    Path dataDir;

    private final OpenverseClient client = mock(OpenverseClient.class);
    private final RecordingSleeper sleeper = new RecordingSleeper();
    private final List<Runnable> queued = new ArrayList<>();
    private FetcherProperties props;
    private ImageStore store;
    private MetadataWriter metadata;

    @BeforeEach
    void setUp() {
        props = new FetcherProperties("u", List.of("dog", "cat"), 3, 5, Duration.ofSeconds(1), dataDir.toString());
        store = new ImageStore(props);
        metadata = new MetadataWriter(props);
        when(client.downloadThumbnail(anyString())).thenReturn(new Thumbnail(new byte[] {1, 2}, "jpg"));
    }

    private FetchJobService service(TaskExecutor executor) {
        return new FetchJobService(client, store, metadata, sleeper, props, executor);
    }

    private FetchJobService syncService() {
        return service(Runnable::run);
    }

    private static ImageHit hit(String id) {
        return new ImageHit(id, "t" + id, "c", "by", "lic", "land", List.of(new ImageHit.Tag("x")));
    }

    private static SearchPage page(int pageCount, String... ids) {
        return new SearchPage(pageCount, java.util.Arrays.stream(ids).map(FetchJobServiceTest::hit).toList());
    }

    private static HttpClientErrorException http(HttpStatus status) {
        return HttpClientErrorException.create(status, "", new HttpHeaders(), new byte[0], null);
    }

    private long lines(String file) throws IOException {
        Path path = dataDir.resolve("metadata").resolve(file);
        return Files.exists(path) ? Files.readAllLines(path).size() : 0;
    }

    @Test
    void savesUpToPerClassAndStopsAtTarget() throws IOException {
        when(client.search("dog", 1)).thenReturn(page(12, "a1", "a2", "a3", "a4", "a5"));

        FetchJob job = syncService().start(List.of("dog"), 3);

        JobSnapshot s = job.snapshot();
        assertThat(s.status()).isEqualTo(FetchJob.Status.DONE);
        assertThat(s.classes().get("dog")).isEqualTo(new ClassResult(3, 0, 0, null));
        assertThat(s.saved()).isEqualTo(3);
        verify(client, times(1)).search(anyString(), anyInt());
        verify(client, times(3)).downloadThumbnail(anyString());
        assertThat(store.exists("a3")).isTrue();
        assertThat(store.exists("a4")).isFalse();
        assertThat(lines("manifest.jsonl")).isEqualTo(3);
        assertThat(lines("attribution.jsonl")).isEqualTo(3);
        // 1 search + 3 downloads, each paced by 1 s.
        assertThat(sleeper.sleeps).hasSize(4).containsOnly(Duration.ofSeconds(1));
    }

    @Test
    void rerunSavesNothingAndDoesNotDownloadOrDuplicateMetadata() throws IOException {
        when(client.search("dog", 1)).thenReturn(page(12, "a1", "a2", "a3", "a4"));
        syncService().start(List.of("dog"), 3);

        // New service and new writer simulate a restart.
        MetadataWriter restarted = new MetadataWriter(props);
        FetchJob second = new FetchJobService(client, store, restarted, sleeper, props, Runnable::run)
                .start(List.of("dog"), 3);

        assertThat(second.snapshot().classes().get("dog")).isEqualTo(new ClassResult(0, 3, 0, null));
        assertThat(second.snapshot().status()).isEqualTo(FetchJob.Status.DONE);
        verify(client, times(3)).downloadThumbnail(anyString());
        assertThat(lines("manifest.jsonl")).isEqualTo(3);
    }

    @Test
    void walksPagesUntilTargetOrMaxPages() {
        when(client.search(eq("dog"), anyInt())).thenAnswer(i -> {
            int p = i.getArgument(1);
            return page(12, "p" + p + "a", "p" + p + "b");
        });

        FetchJob job = syncService().start(List.of("dog"), 5);
        assertThat(job.snapshot().classes().get("dog").saved()).isEqualTo(5);
        verify(client, times(3)).search(anyString(), anyInt());

        // Target 100 cannot be reached: the loop stops at maxPages = 5.
        props = new FetcherProperties("u", List.of("cat"), 3, 5, Duration.ZERO, dataDir.resolve("other").toString());
        store = new ImageStore(props);
        metadata = new MetadataWriter(props);
        when(client.search(eq("cat"), anyInt())).thenAnswer(i -> {
            int p = i.getArgument(1);
            return page(12, "c" + p + "a", "c" + p + "b");
        });
        FetchJob capped = syncService().start(List.of("cat"), 100);
        assertThat(capped.snapshot().classes().get("cat").saved()).isEqualTo(10);
        verify(client, times(5)).search(eq("cat"), anyInt());
        verify(client, never()).search("cat", 6);
    }

    @Test
    void stopsAtLastPageAndAtEmptyPage() {
        when(client.search("dog", 1)).thenReturn(page(1, "a1"));
        when(client.search("cat", 1)).thenReturn(page(9));

        FetchJob job = syncService().start(List.of("dog", "cat"), 3);

        assertThat(job.snapshot().classes().get("dog").saved()).isEqualTo(1);
        assertThat(job.snapshot().classes().get("cat")).isEqualTo(new ClassResult(0, 0, 0, null));
        verify(client, times(2)).search(anyString(), anyInt());
        assertThat(job.snapshot().status()).isEqualTo(FetchJob.Status.DONE);
    }

    @Test
    void sameIdOnTwoPagesCountsOnce() {
        when(client.search("dog", 1)).thenReturn(page(12, "a1", "a2"));
        when(client.search("dog", 2)).thenReturn(page(12, "a2", "a3"));

        FetchJob job = syncService().start(List.of("dog"), 3);

        assertThat(job.snapshot().classes().get("dog")).isEqualTo(new ClassResult(3, 0, 0, null));
        verify(client, times(3)).downloadThumbnail(anyString());
    }

    @Test
    void failedDownloadsAreCountedAndDoNotCountTowardTarget() throws IOException {
        when(client.search("dog", 1)).thenReturn(page(12, "bad424", "badtype", "ok1", "ok2", "ok3", "ok4"));
        when(client.downloadThumbnail("bad424")).thenThrow(http(HttpStatus.FAILED_DEPENDENCY));
        when(client.downloadThumbnail("badtype")).thenThrow(new UnsupportedImageTypeException("svg"));

        FetchJob job = syncService().start(List.of("dog"), 3);

        assertThat(job.snapshot().classes().get("dog")).isEqualTo(new ClassResult(3, 0, 2, null));
        assertThat(job.snapshot().status()).isEqualTo(FetchJob.Status.DONE);
        assertThat(store.exists("bad424")).isFalse();
        assertThat(lines("manifest.jsonl")).isEqualTo(3);
    }

    @Test
    void downloadServerErrorAfterRetriesIsCountedAsFailed() {
        when(client.search("dog", 1)).thenReturn(page(12, "x1", "x2"));
        when(client.downloadThumbnail("x1")).thenThrow(
                HttpServerErrorException.create(HttpStatus.BAD_GATEWAY, "", new HttpHeaders(), new byte[0], null));

        FetchJob job = syncService().start(List.of("dog"), 1);

        assertThat(job.snapshot().classes().get("dog")).isEqualTo(new ClassResult(1, 0, 1, null));
    }

    @Test
    void unsafeIdIsCountedAsFailedAndNeverDownloaded() {
        when(client.search("dog", 1)).thenReturn(page(12, "../evil", "ok1"));

        FetchJob job = syncService().start(List.of("dog"), 1);

        assertThat(job.snapshot().classes().get("dog")).isEqualTo(new ClassResult(1, 0, 1, null));
        verify(client, never()).downloadThumbnail("../evil");
    }

    @Test
    void rateLimitStopsJobWithStatusAndKeepsProgress() {
        when(client.search("dog", 1)).thenReturn(page(12, "a1", "a2", "a3"));
        when(client.downloadThumbnail("a2")).thenThrow(new RateLimitedException("quota", null));

        FetchJob job = syncService().start(List.of("dog", "cat"), 3);

        JobSnapshot s = job.snapshot();
        assertThat(s.status()).isEqualTo(FetchJob.Status.RATE_LIMITED);
        assertThat(s.message()).isEqualTo("quota");
        assertThat(s.classes().get("dog").saved()).isEqualTo(1);
        verify(client, never()).search(eq("cat"), anyInt());
        assertThat(store.exists("a1")).isTrue();
    }

    @Test
    void rateLimitOnSearchAlsoStopsJob() {
        when(client.search("dog", 1)).thenThrow(new RateLimitedException("quota", null));

        FetchJob job = syncService().start(List.of("dog"), 3);

        assertThat(job.snapshot().status()).isEqualTo(FetchJob.Status.RATE_LIMITED);
    }

    @Test
    void searchErrorMarksClassAndJobFailedButOtherClassesRun() {
        when(client.search("dog", 1)).thenThrow(
                HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "", new HttpHeaders(),
                        new byte[0], null));
        when(client.search("cat", 1)).thenReturn(page(12, "c1"));

        FetchJob job = syncService().start(List.of("dog", "cat"), 1);

        JobSnapshot s = job.snapshot();
        assertThat(s.status()).isEqualTo(FetchJob.Status.FAILED);
        assertThat(s.classes().get("dog").error()).startsWith("Search page 1 failed");
        assertThat(s.classes().get("cat").saved()).isEqualTo(1);
    }

    @Test
    void unexpectedErrorMarksJobFailedAndReleasesTheLock() {
        when(client.search("dog", 1)).thenThrow(new IllegalStateException("boom"));
        FetchJobService service = syncService();

        FetchJob job = service.start(List.of("dog"), 1);

        assertThat(job.snapshot().status()).isEqualTo(FetchJob.Status.FAILED);
        assertThat(job.snapshot().message()).contains("boom");
        // The lock is free again.
        doReturn(page(1, "a1")).when(client).search("dog", 1);
        assertThat(service.start(List.of("dog"), 1).snapshot().status()).isEqualTo(FetchJob.Status.DONE);
    }

    @Test
    void sameImageInTwoClassesIsDownloadedOnce() throws IOException {
        when(client.search("dog", 1)).thenReturn(page(1, "shared"));
        when(client.search("cat", 1)).thenReturn(page(1, "shared"));

        FetchJob job = syncService().start(List.of("dog", "cat"), 3);

        assertThat(job.snapshot().classes().get("dog")).isEqualTo(new ClassResult(1, 0, 0, null));
        assertThat(job.snapshot().classes().get("cat")).isEqualTo(new ClassResult(0, 1, 0, null));
        verify(client, times(1)).downloadThumbnail("shared");
        assertThat(lines("manifest.jsonl")).isEqualTo(2);
        assertThat(lines("attribution.jsonl")).isEqualTo(1);
    }

    @Test
    void secondJobWhileFirstRunsIsRejected() {
        when(client.search(anyString(), anyInt())).thenReturn(page(1, "a1"));
        FetchJobService service = service(queued::add);

        FetchJob first = service.start(List.of("dog"), 1);
        assertThat(first.snapshot().status()).isEqualTo(FetchJob.Status.RUNNING);
        assertThatThrownBy(() -> service.start(List.of("dog"), 1)).isInstanceOf(JobAlreadyRunningException.class);

        queued.get(0).run();
        assertThat(first.snapshot().status()).isEqualTo(FetchJob.Status.DONE);
        assertThat(service.find(first.id())).containsSame(first);
        // After the first job ends, a new job is accepted.
        assertThat(service.start(List.of("dog"), 1)).isNotNull();
    }

    @Test
    void rejectedExecutorReleasesTheLock() {
        FetchJobService service = service(r -> {
            throw new IllegalStateException("pool full");
        });
        assertThatThrownBy(() -> service.start(List.of("dog"), 1)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.start(List.of("dog"), 1)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void nullOrEmptyRequestUsesConfiguredDefaults() {
        when(client.search(anyString(), anyInt())).thenReturn(page(1));
        FetchJobService service = syncService();

        FetchJob byNull = service.start(null, null);
        assertThat(byNull.classes()).containsExactly("dog", "cat");
        assertThat(byNull.perClass()).isEqualTo(3);

        FetchJob byEmpty = service.start(List.of(), 7);
        assertThat(byEmpty.classes()).containsExactly("dog", "cat");
        assertThat(byEmpty.perClass()).isEqualTo(7);
    }

    @Test
    void findUnknownIdGivesEmpty() {
        assertThat(syncService().find("nope")).isEmpty();
    }

    @Test
    void snapshotShowsEveryClassBeforeTheJobRuns() {
        FetchJob job = new FetchJob("j", List.of("dog", "cat"), 3);
        assertThat(job.snapshot().classes()).containsOnlyKeys("dog", "cat");
        assertThat(job.snapshot().status()).isEqualTo(FetchJob.Status.RUNNING);
        IntStream.range(0, 1).forEach(i -> job.update("dog", new ClassResult(2, 1, 1, null)));
        assertThat(job.snapshot().saved()).isEqualTo(2);
        assertThat(job.snapshot().existing()).isEqualTo(1);
        assertThat(job.snapshot().failed()).isEqualTo(1);
    }
}
