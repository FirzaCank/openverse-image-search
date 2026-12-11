package com.example.imgfetch;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MetadataWriterTest {

    @TempDir
    Path dataDir;

    private MetadataWriter writer() {
        return new MetadataWriter(new FetcherProperties("u", List.of(), 1, 1, Duration.ZERO, dataDir.toString()));
    }

    private static ImageHit hit(String id) {
        return new ImageHit(id, "A \"quoted\" title", "Jane", "by", "https://lic", "https://landing",
                List.of(new ImageHit.Tag("dog"), new ImageHit.Tag("pet")));
    }

    private List<String> lines(String file) throws IOException {
        return Files.readAllLines(dataDir.resolve("metadata").resolve(file));
    }

    @Test
    void writesManifestAndAttributionWithSeparateFields() throws IOException {
        writer().record(hit("id1"), "dog");

        assertThat(lines("manifest.jsonl")).containsExactly(
                "{\"id\":\"id1\",\"class\":\"dog\",\"title\":\"A \\\"quoted\\\" title\",\"tags\":[\"dog\",\"pet\"]}");
        assertThat(lines("attribution.jsonl")).containsExactly(
                "{\"id\":\"id1\",\"creator\":\"Jane\",\"license\":\"by\",\"license_url\":\"https://lic\","
                        + "\"landing_url\":\"https://landing\"}");
    }

    @Test
    void samePairTwiceWritesOneLine() throws IOException {
        MetadataWriter writer = writer();
        writer.record(hit("id1"), "dog");
        writer.record(hit("id1"), "dog");

        assertThat(lines("manifest.jsonl")).hasSize(1);
        assertThat(lines("attribution.jsonl")).hasSize(1);
    }

    @Test
    void sameImageInTwoClassesGivesTwoManifestRowsAndOneAttributionRow() throws IOException {
        MetadataWriter writer = writer();
        writer.record(hit("id1"), "dog");
        writer.record(hit("id1"), "pet");

        assertThat(lines("manifest.jsonl")).hasSize(2);
        assertThat(lines("attribution.jsonl")).hasSize(1);
    }

    @Test
    void dedupSurvivesRestart() throws IOException {
        writer().record(hit("id1"), "dog");

        MetadataWriter restarted = writer();
        restarted.record(hit("id1"), "dog");
        restarted.record(hit("id2"), "dog");

        assertThat(lines("manifest.jsonl")).hasSize(2);
        assertThat(lines("attribution.jsonl")).hasSize(2);
    }

    @Test
    void nullFieldsAndNullTagsAreWritten() throws IOException {
        writer().record(new ImageHit("id1", null, null, "cc0", null, null, null), "dog");

        assertThat(lines("manifest.jsonl")).containsExactly(
                "{\"id\":\"id1\",\"class\":\"dog\",\"title\":null,\"tags\":[]}");
        assertThat(lines("attribution.jsonl")).containsExactly(
                "{\"id\":\"id1\",\"creator\":null,\"license\":\"cc0\",\"license_url\":null,\"landing_url\":null}");
    }

    @Test
    void attributionHasNoTitleTagsOrClass() throws IOException {
        writer().record(hit("id1"), "dog");
        String line = lines("attribution.jsonl").get(0);
        assertThat(line).doesNotContain("title", "tags", "class", "dog");
    }

    @Test
    void lineCutByCrashIsSkippedAndNextRowStartsOnNewLine() throws IOException {
        Path dir = Files.createDirectories(dataDir.resolve("metadata"));
        Files.writeString(dir.resolve("manifest.jsonl"),
                "{\"id\":\"id1\",\"class\":\"dog\",\"title\":null,\"tags\":[]}\n{\"id\":\"b\",\"class\":\"do");
        Files.writeString(dir.resolve("attribution.jsonl"), "{\"id\":\"id1\"}\n{\"creator\":\"no id\"}\n{\"id\":");

        MetadataWriter restarted = writer();
        restarted.record(hit("id1"), "dog");
        restarted.record(hit("b"), "dog");

        // id1 is known, so it is not written again. The cut line stays and the new row follows it.
        assertThat(lines("manifest.jsonl")).hasSize(3);
        assertThat(lines("manifest.jsonl").get(1)).isEqualTo("{\"id\":\"b\",\"class\":\"do");
        assertThat(lines("manifest.jsonl").get(2)).startsWith("{\"id\":\"b\",\"class\":\"dog\"");
        assertThat(lines("attribution.jsonl").get(lines("attribution.jsonl").size() - 1)).startsWith("{\"id\":\"b\"");
    }
}
