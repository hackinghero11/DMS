package com.dms.document.application;

import static com.dms.document.application.DocumentModels.Failure.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

import com.dms.document.application.DocumentModels.Rejected;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

record UploadPayload(Path path, String filename, String contentType, long size, String sha256) implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(UploadPayload.class);
    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};

    static UploadPayload stage(InputStream source, String rawName, long maxBytes) {
        String filename = safeName(rawName);
        String type = typeOf(filename);
        Path path = null;
        try {
            path = Files.createTempFile("dms-upload-", ".tmp");
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            long size = 0;
            try (var target = Files.newOutputStream(path)) {
                int count;
                while ((count = source.read(buffer)) != -1) {
                    size += count;
                    if (size > maxBytes) throw new Rejected(TOO_LARGE);
                    target.write(buffer, 0, count);
                    digest.update(buffer, 0, count);
                }
            }
            if (size == 0) throw new Rejected(INVALID);
            checkType(path, type);
            return new UploadPayload(path, filename, type, size, HexFormat.of().formatHex(digest.digest()));
        } catch (CharacterCodingException ex) {
            discard(path);
            throw new Rejected(UNSUPPORTED);
        } catch (IOException | NoSuchAlgorithmException ex) {
            discard(path);
            throw new StorageService.Unavailable(ex);
        } catch (RuntimeException ex) {
            discard(path);
            throw ex;
        }
    }

    static String safeName(String value) {
        if (value == null || value.codePoints().anyMatch(Character::isISOControl)) throw new Rejected(INVALID);
        String name = value.strip();
        if (name.isEmpty() || name.length() > 200 || name.endsWith(".")
                || name.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                        || Character.getType(c) == Character.SURROGATE || "/\\:*?\"<>|".indexOf(c) >= 0)) {
            throw new Rejected(INVALID);
        }
        return name;
    }

    static String typeOf(String name) {
        int separator = name.lastIndexOf('.');
        if (separator <= 0) throw new Rejected(UNSUPPORTED);
        return switch (name.substring(separator + 1).toLowerCase(Locale.ROOT)) {
            case "pdf" -> "application/pdf";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "txt" -> "text/plain";
            default -> throw new Rejected(UNSUPPORTED);
        };
    }

    private static void checkType(Path path, String type) throws IOException {
        try (var input = Files.newInputStream(path)) {
            if (type.equals("text/plain")) {
                try (var reader = new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder())) {
                    char[] chars = new char[8192];
                    int count;
                    while ((count = reader.read(chars)) != -1) {
                        for (int index = 0; index < count; index++) {
                            char c = chars[index];
                            if (Character.isISOControl(c) && c != 9 && c != 10 && c != 13) throw new Rejected(UNSUPPORTED);
                        }
                    }
                }
                return;
            }
            byte[] prefix = input.readNBytes(8);
            boolean valid = switch (type) {
                case "application/pdf" -> new String(prefix, StandardCharsets.US_ASCII).matches("%PDF-[12]\\.[0-9]");
                case "image/png" -> java.util.Arrays.equals(prefix, PNG);
                case "image/jpeg" -> prefix.length >= 3 && prefix[0] == (byte) 0xff
                        && prefix[1] == (byte) 0xd8 && prefix[2] == (byte) 0xff;
                default -> false;
            };
            if (!valid) throw new Rejected(UNSUPPORTED);
        }
    }

    @Override public void close() { discard(path); }

    private static void discard(Path path) {
        if (path == null) return;
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            LOG.warn("Document staging cleanup failed ({})", ex.getClass().getSimpleName());
        }
    }
}
