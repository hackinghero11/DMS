package com.dms.document.application;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class UploadPayloadTest {
    @Test
    void exactLimitIsAcceptedAndStagingIsRemovedOnClose() {
        Path path;
        try (var payload=UploadPayload.stage(new ByteArrayInputStream("abc".getBytes()),"safe.txt",3)) {
            path=payload.path();
            assertThat(Files.exists(path)).isTrue();
            assertThat(payload.size()).isEqualTo(3);
            assertThat(payload.sha256()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        }
        assertThat(path).doesNotExist();
    }

    @Test
    void rejectsControlsEvenAtFilenameBoundaries() {
        for (String name : new String[]{"a.txt\r\n","\tb.txt","a\u202E.txt","../x.txt","x\\y.txt"}) {
            assertThatThrownBy(()->UploadPayload.safeName(name)).isInstanceOf(DocumentModels.Rejected.class);
        }
    }
}
