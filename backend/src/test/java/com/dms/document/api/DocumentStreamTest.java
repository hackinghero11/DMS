package com.dms.document.api;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

import com.dms.document.application.DocumentModels.Failure;
import com.dms.document.application.DocumentModels.Rejected;
import com.dms.document.application.Documents;
import com.dms.document.application.StorageService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentStreamTest {
    @Test
    void revocationDuringFirstStorageReadPreventsHeadersAndBody() {
        var content = new StorageService.Content() {
            final ByteArrayInputStream bytes = new ByteArrayInputStream(new byte[64]);
            boolean closed;
            public InputStream stream() { return bytes; }
            public long length() { return 64; }
            public void close() { closed = true; }
        };
        var response = new MockHttpServletResponse();
        response.setHeader("X-Request-Id", "correlation");
        var file = new Documents.Download("private.txt", "text/plain", content.length(), content);
        assertThatThrownBy(() -> DocumentController.stream(file, response, () -> {
            if (content.bytes.available() == 0) throw new Rejected(Failure.HIDDEN);
        })).isInstanceOf(Rejected.class);
        assertThat(content.closed).isTrue();
        assertThat(response.getContentAsByteArray()).isEmpty();
        assertThat(response.getHeader("Content-Disposition")).isNull();
        assertThat(response.getHeader("X-Request-Id")).isEqualTo("correlation");
    }
}
