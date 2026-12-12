package com.panora.gate.fortress.spi.desktop;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

/** Archive a finalized video; historical rectangle recordings use DesktopRecordingSink. */
public interface VideoRecordingSink {
    /** Reserve and return a server-owned private file before the encoder starts. */
    Path allocate(String protocol, String sessionId, Long userId);
    void archive(String protocol, String sessionId, Long userId, Path videoFile,
                 LocalDateTime startTime, List<String> eventLines);

    /** Native jobs must stay inside the same protected, quota managed local store. */
    default Path nativeRoot(String protocol) { throw new UnsupportedOperationException("Native audit storage unavailable"); }
    default Path nativeDirectory(String protocol,String id) { throw new UnsupportedOperationException("Native audit storage unavailable"); }
    default Path beginNative(String protocol,String id,Long userId) { throw new UnsupportedOperationException("Native audit storage unavailable"); }
    default void claimNative(String protocol,String id) { throw new UnsupportedOperationException("Native audit storage unavailable"); }
    default void releaseNative(String protocol,String id) { }
    default long nativeSourceMaxBytes(String protocol,String id) { throw new UnsupportedOperationException("Native audit storage unavailable"); }
    default void checkNative(String protocol,String id) { throw new UnsupportedOperationException("Native audit storage unavailable"); }
    default void nativePending(String protocol,String id,boolean failed) { throw new UnsupportedOperationException("Native audit storage unavailable"); }
    default boolean archiveFinalized(String protocol,String id,Long userId,Path video,LocalDateTime start,
                                     LocalDateTime end,List<String> events,String recordingId) { return false; }
}
