package com.example.imgfetch;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class MetadataWriter {

    private static final Logger LOG = LoggerFactory.getLogger(MetadataWriter.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    record ManifestRow(String id, @JsonProperty("class") String imageClass, String title, List<String> tags) {
    }

    record AttributionRow(
            String id,
            String creator,
            String license,
            @JsonProperty("license_url") String licenseUrl,
            @JsonProperty("landing_url") String landingUrl) {
    }

    private final Path manifest;
    private final Path attribution;
    private final Set<String> manifestKeys = new HashSet<>();
    private final Set<String> attributionIds = new HashSet<>();

    public MetadataWriter(FetcherProperties properties) {
        Path dir = Path.of(properties.dataDir()).resolve("metadata");
        this.manifest = dir.resolve("manifest.jsonl");
        this.attribution = dir.resolve("attribution.jsonl");
        for (JsonNode row : readRows(manifest, "id", "class")) {
            manifestKeys.add(key(row.get("id").asString(), row.get("class").asString()));
        }
        for (JsonNode row : readRows(attribution, "id")) {
            attributionIds.add(row.get("id").asString());
        }
    }

    // One job runs at a time, so a simple lock is enough.
    public synchronized void record(ImageHit hit, String imageClass) {
        if (manifestKeys.add(key(hit.id(), imageClass))) {
            List<String> tags = hit.tags() == null ? List.of() : hit.tags().stream().map(ImageHit.Tag::name).toList();
            append(manifest, new ManifestRow(hit.id(), imageClass, hit.title(), tags));
        }
        if (attributionIds.add(hit.id())) {
            append(attribution,
                    new AttributionRow(hit.id(), hit.creator(), hit.license(), hit.licenseUrl(), hit.landingUrl()));
        }
    }

    private static String key(String id, String imageClass) {
        return id + "\t" + imageClass;
    }

    // A line cut by a crash is skipped. The next fetch writes its row again.
    private static List<JsonNode> readRows(Path file, String... requiredFields) {
        if (!Files.exists(file)) {
            return List.of();
        }
        List<JsonNode> rows = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    JsonNode row = JSON.readTree(line);
                    if (hasFields(row, requiredFields)) {
                        rows.add(row);
                        continue;
                    }
                } catch (RuntimeException e) {
                    // falls through to the warning below
                }
                LOG.warn("Skip unreadable line in {}", file.getFileName());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return rows;
    }

    private static boolean hasFields(JsonNode row, String... fields) {
        for (String field : fields) {
            if (!row.hasNonNull(field)) {
                return false;
            }
        }
        return true;
    }

    // After a crash the file can end without a newline. The next row must start on its own line.
    private static boolean endsWithoutNewline(Path file) throws IOException {
        if (!Files.exists(file) || Files.size(file) == 0) {
            return false;
        }
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            ByteBuffer last = ByteBuffer.allocate(1);
            channel.read(last, channel.size() - 1);
            return last.get(0) != '\n';
        }
    }

    private static void append(Path file, Object row) {
        try {
            Files.createDirectories(file.getParent());
            String prefix = endsWithoutNewline(file) ? "\n" : "";
            Files.writeString(file, prefix + JSON.writeValueAsString(row) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
