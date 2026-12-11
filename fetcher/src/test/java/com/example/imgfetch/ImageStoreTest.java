package com.example.imgfetch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ImageStoreTest {

    @TempDir
    Path dataDir;

    private ImageStore store() {
        return new ImageStore(new FetcherProperties("u", List.of(), 1, 1, Duration.ZERO, dataDir.toString()));
    }

    @Test
    void saveWritesFileAndLeavesNoPartFile() throws IOException {
        ImageStore store = store();
        assertThat(store.exists("abc-1")).isFalse();

        store.save("abc-1", "jpg", new byte[] {1, 2, 3});

        assertThat(store.exists("abc-1")).isTrue();
        assertThat(Files.readAllBytes(dataDir.resolve("images/abc-1.jpg"))).containsExactly(1, 2, 3);
        try (Stream<Path> files = Files.list(dataDir.resolve("images"))) {
            assertThat(files.map(p -> p.getFileName().toString())).containsExactly("abc-1.jpg");
        }
    }

    @Test
    void existsSeesEveryAllowedExtension() {
        ImageStore store = store();
        for (String ext : ImageStore.EXTENSIONS) {
            String id = "id-" + ext;
            store.save(id, ext, new byte[] {1});
            assertThat(store.exists(id)).as(ext).isTrue();
        }
    }

    @Test
    void partFileDoesNotCountAsExisting() throws IOException {
        Files.createDirectories(dataDir.resolve("images"));
        Files.write(dataDir.resolve("images/abc-1.jpg.part"), new byte[] {1});
        assertThat(store().exists("abc-1")).isFalse();
    }

    @Test
    void saveRejectsUnknownExtension() {
        assertThatThrownBy(() -> store().save("abc-1", "svg", new byte[] {1}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unsafeIdsAreRejected() {
        ImageStore store = store();
        for (String id : new String[] {"../x", "a/b", "a.b", "", null, "a".repeat(65), "a b"}) {
            assertThat(ImageStore.isSafeId(id)).as("id %s", id).isFalse();
        }
        assertThatThrownBy(() -> store.exists("../x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.save("../x", "jpg", new byte[] {1}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(ImageStore.isSafeId("a3565050-50dc-4a57-8986-dc6bc3d8af48")).isTrue();
    }
}
