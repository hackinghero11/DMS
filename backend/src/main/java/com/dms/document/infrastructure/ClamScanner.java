package com.dms.document.infrastructure;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.*;
import com.dms.document.application.DocumentModels.*;
import com.dms.document.application.StorageService;
import com.dms.document.application.UploadScanner;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Only send staged bytes to a trusted, operator-configured private clamd. */
@Component
class ClamScanner implements UploadScanner {
    private final String host;
    private final int port;
    private final Semaphore slots = new Semaphore(4);

    ClamScanner(@Value("${DMS_CLAMAV_HOST:}") String host, @Value("${DMS_CLAMAV_PORT:3310}") int port) {
        this.host = host;
        this.port = port;
        if (port < 1 || port > 65535 || (!host.isEmpty() && host.isBlank())) throw new IllegalArgumentException("Scanner address");
    }

    public boolean requireClean(Path quarantine) {
        if (host.isEmpty()) return false;
        if (!slots.tryAcquire()) throw new StorageService.Unavailable(null);
        try (var socket = new Socket(); var file = Files.newInputStream(quarantine, LinkOption.NOFOLLOW_LINKS)) {
            // SO_TIMEOUT covers reads only. Close the socket on deadline to interrupt stalled writes too.
            CompletableFuture.delayedExecutor(30,TimeUnit.SECONDS).execute(() -> {
                try { socket.close(); } catch (IOException ignored) { }
            });
            socket.connect(new InetSocketAddress(host,port),3000);
            socket.setSoTimeout(15000);
            var out = new DataOutputStream(socket.getOutputStream());
            out.writeBytes("zINSTREAM\0");
            byte[] block = new byte[65536];
            for (int n; (n=file.read(block))!=-1;) {
                out.writeInt(n);
                out.write(block,0,n);
            }
            out.writeInt(0);
            out.flush();
            var in = socket.getInputStream();
            var result = new ByteArrayOutputStream();
            while (result.size()<1024) {
                int c = in.read();
                if (c<0) break;
                if (c==0) {
                    String verdict = result.toString(StandardCharsets.US_ASCII);
                    if (verdict.equals("stream: OK")) return true;
                    if (verdict.endsWith(" FOUND")) throw new Rejected(Failure.BLOCKED);
                    break;
                }
                result.write(c);
            }
            throw new StorageService.Unavailable(null);
        } catch (IOException ex) {
            throw new StorageService.Unavailable(ex);
        } finally { slots.release(); }
    }
}
