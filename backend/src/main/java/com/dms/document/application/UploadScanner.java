package com.dms.document.application;

import java.nio.file.Path;

public interface UploadScanner {
    /** Returns false only if scanning is disabled. Reject any other result except a clean verdict. */
    boolean requireClean(Path quarantine);
}
