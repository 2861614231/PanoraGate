package com.panora.gate.fortress.spi;

import java.util.Objects;

public record AuditMetadata(AuditCommandSource commandSource, AuditContentType contentType,
                            boolean contentTruncated) {
    public AuditMetadata {
        Objects.requireNonNull(commandSource);
        Objects.requireNonNull(contentType);
    }

    public AuditMetadata(AuditCommandSource commandSource, AuditContentType contentType) {
        this(commandSource, contentType, false);
    }
}
