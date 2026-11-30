package com.dms.document.infrastructure;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;

import com.dms.document.application.StorageService;

public final class LocalStorageService implements StorageService {
    private final Path root;
    private final Object rootIdentity;

    public LocalStorageService(Path directory) {
        root = directory.toAbsolutePath().normalize();
        try {
            Path existing = root;
            while (!Files.exists(existing, NOFOLLOW_LINKS)) existing = existing.getParent();
            if (!existing.equals(existing.toRealPath())) throw new IOException("Storage ancestors contain links");
            Files.createDirectories(root);
            rootIdentity = validateRoot().fileKey();
        } catch (IOException ex) {
            throw new Unavailable(ex);
        }
    }

    @Override public Provider provider() { return Provider.LOCAL; }

    @Override
    public void store(UUID key, Path source, String contentType) {
        try {
            Path target = object(key);
            try (var input = Files.newInputStream(source, NOFOLLOW_LINKS);
                 var output = FileChannel.open(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS)) {
                input.transferTo(Channels.newOutputStream(output));
                output.force(true);
            }
        } catch (IOException ex) {
            // The reserved database row lets reconciliation remove a partial file.
            throw new Unavailable(ex);
        }
    }

    @Override
    public Content open(UUID key) {
        try {
            Path file = object(key);
            regularFile(file);
            var channel = FileChannel.open(file, READ, NOFOLLOW_LINKS);
            try {
                long size = channel.size();
                return new Content() {
                    private final InputStream input = Channels.newInputStream(channel);
                    @Override public InputStream stream() { return input; }
                    @Override public long length() { return size; }
                    @Override public void close() throws IOException { input.close(); }
                };
            } catch (IOException | RuntimeException ex) {
                channel.close();
                throw ex;
            }
        } catch (IOException ex) {
            throw new Unavailable(ex);
        }
    }

    @Override
    public boolean exists(UUID key) {
        try {
            regularFile(object(key));
            return true;
        } catch (NoSuchFileException ex) {
            return false;
        } catch (IOException ex) {
            throw new Unavailable(ex);
        }
    }

    @Override
    public void delete(UUID key) {
        try {
            Path file = object(key);
            regularFile(file);
            Files.deleteIfExists(file);
        } catch (NoSuchFileException ex) {
            // Deletion is idempotent.
        } catch (IOException ex) {
            throw new Unavailable(ex);
        }
    }

    private Path object(UUID key) throws IOException {
        BasicFileAttributes attributes = validateRoot();
        if (rootIdentity != null && !rootIdentity.equals(attributes.fileKey())) {
            throw new IOException("Storage root was replaced");
        }
        return root.resolve(key.toString());
    }

    private BasicFileAttributes validateRoot() throws IOException {
        var attributes = Files.readAttributes(root, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attributes.isDirectory() || !root.equals(root.toRealPath())) {
            throw new IOException("Storage root must be a real directory");
        }
        return attributes;
    }

    private static void regularFile(Path path) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.isSymbolicLink() || !path.equals(path.toRealPath())) {
            throw new IOException("Storage object must be a regular file");
        }
    }
}
