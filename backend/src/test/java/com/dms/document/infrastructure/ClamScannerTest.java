package com.dms.document.infrastructure;

import java.io.DataInputStream;
import java.net.*;
import java.nio.file.*;
import java.util.concurrent.Executors;

import com.dms.document.application.DocumentModels.*;
import com.dms.document.application.StorageService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

class ClamScannerTest {
    @Test
    void completeCleanVerdictRequired(@TempDir Path dir) throws Exception {
        var file = Files.writeString(dir.resolve("quarantine"), "sample");
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            listener.setSoTimeout(5000);
            var scanner = new ClamScanner("127.0.0.1",listener.getLocalPort());
            for (String reply : new String[]{"stream: OK\0","stream: test FOUND\0","stream: OK","stream: error ERROR\0"}) {
                var server = pool.submit(() -> {
                    try (var peer = listener.accept()) {
                        peer.setSoTimeout(3000);
                        var in = new DataInputStream(peer.getInputStream());
                        assertThat(in.readNBytes(10)).isEqualTo("zINSTREAM\0".getBytes());
                        assertThat(in.readInt()).isEqualTo(6);
                        assertThat(in.readNBytes(6)).isEqualTo("sample".getBytes());
                        assertThat(in.readInt()).isZero();
                        peer.getOutputStream().write(reply.getBytes());
                    }
                    return true;
                });
                if (reply.equals("stream: OK\0")) scanner.requireClean(file);
                else if (reply.contains("FOUND")) assertThatThrownBy(() -> scanner.requireClean(file)).isInstanceOf(Rejected.class);
                else assertThatThrownBy(() -> scanner.requireClean(file)).isInstanceOf(StorageService.Unavailable.class);
                assertThat(server.get()).isTrue();
            }
        }
    }
}
