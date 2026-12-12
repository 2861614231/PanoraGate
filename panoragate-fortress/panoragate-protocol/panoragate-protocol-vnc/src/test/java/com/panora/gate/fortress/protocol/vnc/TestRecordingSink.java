package com.panora.gate.fortress.protocol.vnc;
import com.panora.gate.fortress.spi.desktop.VideoRecordingSink;
import java.nio.file.*;import java.time.*;import java.util.*;
abstract class TestRecordingSink implements VideoRecordingSink {
 final Path root; TestRecordingSink(Path root){this.root=root;}
 public Path allocate(String p,String id,Long u){throw new UnsupportedOperationException();}
 public void archive(String p,String id,Long u,Path v,LocalDateTime t,List<String> e){}
 public Path nativeRoot(String p){return root.resolve(p+"-native");}
 public Path nativeDirectory(String p,String id){return nativeRoot(p).resolve(id);}
 public Path beginNative(String p,String id,Long u){try{Path dir=nativeDirectory(p,id);Files.createDirectories(dir);return dir;}catch(java.io.IOException ex){throw new java.io.UncheckedIOException(ex);}}
 public void claimNative(String p,String id){}
 public void checkNative(String p,String id){}
 public long nativeSourceMaxBytes(String p,String id){return 16777216;}
 public void nativePending(String p,String id,boolean failed){}
}
