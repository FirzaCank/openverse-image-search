package com.example.imgfetch;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

@Component
public class ImageStore {

    static final List<String> EXTENSIONS = List.of("jpg", "png", "webp", "gif");
    // The id becomes a file name, so only plain characters pass.
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9-]{1,64}");

    private final Path dir;

    public ImageStore(FetcherProperties properties) {
        this.dir = Path.of(properties.dataDir()).resolve("images");
    }

    public static boolean isSafeId(String id) {
        return id != null && SAFE_ID.matcher(id).matches();
    }

    public boolean exists(String id) {
        requireSafe(id);
        return EXTENSIONS.stream().anyMatch(ext -> Files.exists(dir.resolve(id + "." + ext)));
    }

    public void save(String id, String extension, byte[] bytes) {
        requireSafe(id);
        if (!EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("Unsupported extension: " + extension);
        }
        Path target = dir.resolve(id + "." + extension);
        Path part = dir.resolve(id + "." + extension + ".part");
        try {
            Files.createDirectories(dir);
            Files.write(part, bytes);
            // Rename is atomic, so a crash never leaves a half file under the final name.
            Files.move(part, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void requireSafe(String id) {
        if (!isSafeId(id)) {
            throw new IllegalArgumentException("Unsafe image id: " + id);
        }
    }
}
