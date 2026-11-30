package com.dms.document.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import com.dms.document.application.StorageService.Unavailable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalStorageServiceTest {
    @TempDir Path temporary;

    @Test
    void encryptedPathNamesAreNotNeededForStreamingRoundTrip() throws Exception {
        Path root = temporary.resolve("mounted");
        var storage = new LocalStorageService(root);
        var key = UUID.randomUUID();
        Path source = Files.writeString(temporary.resolve("staged"), "same bytes");
        storage.store(key, source, "text/plain");
        assertThat(Files.isRegularFile(root.resolve(key.toString()))).isTrue();
        try (var object = storage.open(key)) {
            assertThat(object.length()).isEqualTo(Files.size(source));
            assertThat(object.stream().readAllBytes()).isEqualTo(Files.readAllBytes(source));
        }
        assertThatThrownBy(() -> storage.store(key, source, "text/plain")).isInstanceOf(Unavailable.class);
        storage.delete(key);
        storage.delete(key);
        assertThat(storage.exists(key)).isFalse();
    }

    @Test
    void rejectsSymlinkObjectsAndRootsWithoutTouchingTarget() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("mounted"));
        Path outside = Files.writeString(temporary.resolve("outside"), "private");
        var storage = new LocalStorageService(root);
        UUID key = UUID.randomUUID();
        try {
            Files.createSymbolicLink(root.resolve(key.toString()), outside);
            Files.createSymbolicLink(temporary.resolve("linked-directory"), root);
        } catch (IOException | UnsupportedOperationException ex) {
            assumeTrue(false, "Symbolic links need OS support and privilege");
        }
        assertThatThrownBy(() -> storage.open(key)).isInstanceOf(Unavailable.class);
        assertThatThrownBy(() -> storage.store(key, outside, "text/plain")).isInstanceOf(Unavailable.class);
        assertThatThrownBy(() -> storage.delete(key)).isInstanceOf(Unavailable.class);
        assertThatThrownBy(() -> new LocalStorageService(temporary.resolve("linked-directory").resolve("nested")))
                .isInstanceOf(Unavailable.class);
        assertThat(Files.readString(outside)).isEqualTo("private");
    }
}
