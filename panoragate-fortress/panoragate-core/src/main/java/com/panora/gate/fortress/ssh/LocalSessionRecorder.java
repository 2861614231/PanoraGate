package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.spi.*;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Output is forced to a protected local file before it is delivered to the client. */
@Component
public final class LocalSessionRecorder implements SessionRecorder {
    private static final Set<Path> DIRECTORY_OWNERS=ConcurrentHashMap.newKeySet();
    private static final class Recording {
        final FileChannel channel;
        final long start=System.nanoTime();
        long size,offset;
        Recording(FileChannel channel) {this.channel=channel;}
    }
    @FunctionalInterface public interface SpaceProbe {long usable(Path directory) throws IOException;}
    public record StorageStatus(String status,long usedBytes,long totalLimitBytes,long usableBytes,
                                long minimumFreeBytes,int fileCount,int activeRecordings) { }
    private final Path root;
    private final long maxBytes,totalLimit,minimumFree;
    private final int warningPercent;
    private final SpaceProbe space;
    private final Object diskLock=new Object();
    private long storedBytes;
    private int fileCount;
    private boolean scanned;
    private FileChannel directoryLockChannel;
    private FileLock directoryLock;
    private final Map<String,Recording> recordings=new ConcurrentHashMap<>();
    private final Map<String,Integer> readers=new HashMap<>();
    private final JsonMapper json=JsonMapper.builder().build();

    @Autowired public LocalSessionRecorder(@Value("${panoragate.ssh.recording-directory:./recordings/ssh}") String directory,
            @Value("${panoragate.ssh.recording-max-bytes:104857600}") long maxBytes,
            @Value("${ruoyi.profile:./data}") String publicProfile,
            @Value("${panoragate.ssh.recording-total-max-bytes:10737418240}") long totalLimit,
            @Value("${panoragate.ssh.recording-min-free-bytes:268435456}") long minimumFree,
            @Value("${panoragate.ssh.recording-warning-percent:80}") int warningPercent) {
        this(directory,maxBytes,totalLimit,minimumFree,warningPercent,p->Files.getFileStore(p).getUsableSpace());
        if(root.startsWith(Path.of(publicProfile).toAbsolutePath().normalize()))
            throw new IllegalArgumentException("SSH recordings must be outside the platform file download root");
    }
    public LocalSessionRecorder(String directory,long maxBytes,String publicProfile) {
        this(directory,maxBytes,publicProfile,0,0,80);
    }
    public LocalSessionRecorder(String directory,long maxBytes) {
        this(directory,maxBytes,0,0,80,p->Files.getFileStore(p).getUsableSpace());
    }
    public LocalSessionRecorder(String directory,long maxBytes,long totalLimit,long minimumFree,int warningPercent,SpaceProbe space) {
        root=Path.of(directory).toAbsolutePath().normalize();this.maxBytes=maxBytes;this.totalLimit=totalLimit;
        this.minimumFree=minimumFree;this.warningPercent=warningPercent;this.space=Objects.requireNonNull(space);
        if(maxBytes<1048576 || totalLimit<0 || totalLimit>0 && totalLimit<maxBytes || minimumFree<0 || warningPercent<1 || warningPercent>99)
            throw new IllegalArgumentException("Invalid SSH recording storage limits");
    }
    @Override public boolean startRecording(String id,String protocol,Long userId) {return startRecording(id,protocol,userId,120,30);}
    @Override public boolean startRecording(String id,String protocol,Long userId,int columns,int rows) {
        validateId(id);
        synchronized(diskLock) {
            if(recordings.containsKey(id))throw failure();
            FileChannel channel=null;
            try {
                secureDirectory();scan();checkCapacity(1024);
                channel=FileChannel.open(root.resolve(id+".cast"),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
                if(Files.getFileStore(root).supportsFileAttributeView("posix"))Files.setPosixFilePermissions(root.resolve(id+".cast"),PosixFilePermissions.fromString("rw-------"));
                fileCount++;
                var recording=new Recording(channel);
                write(recording,json.writeValueAsString(Map.of("version",2,"width",columns,"height",rows,"timestamp",Instant.now().getEpochSecond(),"env",Map.of("TERM","xterm-256color"))));
                recordings.put(id,recording);return true;
            } catch(Exception ex) {
                scanned=false;
                if(channel!=null)try {channel.close();}catch(IOException ignored) { }
                throw failure();
            }
        }
    }
    private void secureDirectory() throws IOException {
        for(Path p=root;p!=null;p=p.getParent()) {
            if(Files.isSymbolicLink(p) || Files.exists(p,LinkOption.NOFOLLOW_LINKS)
                    && Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).isOther())
                throw new IOException("Linked recording directory");
        }
        Files.createDirectories(root);
        if(Files.getFileStore(root).supportsFileAttributeView("posix"))Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));
        if(directoryLock==null) {
            // Avoid opening/closing a second channel for an in-process owner:
            // POSIX process locks can be released when another descriptor closes.
            if(!DIRECTORY_OWNERS.add(root))throw new IOException("Recording directory already in use");
            Path lockPath=root.resolve(".panoragate.lock");
            FileChannel channel=null;
            try {
                if(Files.exists(lockPath,LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(lockPath,LinkOption.NOFOLLOW_LINKS))throw new IOException("Unsafe recording lock");
                channel=FileChannel.open(lockPath,StandardOpenOption.CREATE,StandardOpenOption.READ,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
                FileLock lock=channel.tryLock(0,1,false);
                if(lock==null)throw new IOException("Recording directory already in use");
                directoryLockChannel=channel;directoryLock=lock;
            }catch(Exception ex) {
                try {if(channel!=null)channel.close();}finally {DIRECTORY_OWNERS.remove(root);}
                throw new IOException("Recording directory already in use",ex);
            }
        }
    }
    /** Include every regular file in the dedicated directory, including files without a matching DB row. */
    private void scan() throws IOException {
        long bytes=0;int files=0;
        try(var entries=Files.newDirectoryStream(root)) {
            for(Path file:entries) {
                var attributes=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if(!attributes.isRegularFile() || attributes.isSymbolicLink() || attributes.isOther())throw new IOException("Unexpected recording directory entry");
                if(file.getFileName().toString().equals(".panoragate.lock"))continue;
                bytes=Math.addExact(bytes,attributes.size());files++;
            }
        }
        storedBytes=bytes;fileCount=files;scanned=true;
    }
    private void checkCapacity(long bytes) throws IOException {
        if(!scanned)scan();
        if(totalLimit>0 && (storedBytes>totalLimit || bytes>totalLimit-storedBytes))throw new IOException("Recording quota reached");
        long available=space.usable(root);
        if(available<minimumFree || bytes>available-minimumFree)throw new IOException("Recording disk reserve reached");
    }
    @Override public void recordOutput(String id,String text) {
        if(text==null || text.isEmpty())return;
        if(text.length()>32768)throw failure();frame(id,"o",text);
    }
    @Override public void recordResize(String id,int columns,int rows) {frame(id,"r",columns+"x"+rows);}
    private void frame(String id,String type,String data) {
        var recording=recordings.get(id);if(recording==null)throw failure();
        synchronized(recording) {
            recording.offset=Math.max(recording.offset,(System.nanoTime()-recording.start)/1_000_000L);
            try {write(recording,json.writeValueAsString(List.of(recording.offset/1000.0,type,data)));}
            catch(Exception ex) {throw failure();}
        }
    }
    private void write(Recording recording,String line) throws IOException {
        byte[] bytes=(line+"\n").getBytes(StandardCharsets.UTF_8);
        if(bytes.length>maxBytes-recording.size)throw new IOException("Recording size limit");
        synchronized(diskLock) {
            checkCapacity(bytes.length);
            try {
                var buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())recording.channel.write(buffer);
                recording.channel.force(false);recording.size+=bytes.length;storedBytes+=bytes.length;
            } catch(IOException ex) {scanned=false;throw ex;}
        }
    }
    @Override public void stopRecording(String id) {
        var recording=recordings.get(id);if(recording==null)return;
        synchronized(recording) {
            try {recording.channel.force(false);}
            catch(IOException ex) {throw failure();}
            finally {
                try {recording.channel.close();}catch(IOException ex) {throw failure();}
                finally {recordings.remove(id,recording);}
            }
        }
    }
    @Override public boolean isRecording(String id) {return recordings.containsKey(id);}
    @Override public long getLastFrameDelay(String id) {
        var recording=recordings.get(id);if(recording==null)throw failure();return (System.nanoTime()-recording.start)/1_000_000L;
    }
    @Override public void recordInput(String id,String data) {throw new UnsupportedOperationException("Use confirmed-command audit");}
    @Override public void recordRawInput(String id,byte[] data) {throw new UnsupportedOperationException("Use confirmed-command audit");}
    @Override public void recordRawOutput(String id,byte[] data) {throw new UnsupportedOperationException("Use decoded UTF-8 output");}
    public Path recordingFile(String id) {
        validateId(id);
        synchronized(diskLock) {
            Path file=root.resolve(id+".cast");
            try {
                secureDirectory();var attributes=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if(!attributes.isRegularFile() || attributes.isOther() || attributes.size()>maxBytes)throw failure();
            }catch(IOException ex) {throw failure();}
            return file;
        }
    }
    /** Hold a lease until Spring closes the response stream; retention skips leased files. */
    public InputStream openRecording(String id) {
        synchronized(diskLock) {
            Path file=recordingFile(id);
            try {
                InputStream input=Channels.newInputStream(FileChannel.open(file,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));
                readers.merge(id,1,Integer::sum);
                return new FilterInputStream(input) {
                    private final AtomicBoolean closed=new AtomicBoolean();
                    @Override public void close() throws IOException {
                        if(!closed.compareAndSet(false,true))return;
                        try {super.close();}finally {synchronized(diskLock) {readers.computeIfPresent(id,(key,count)->count==1?null:count-1);}}
                    }
                };
            }catch(IOException ex) {throw failure();}
        }
    }
    /** Idempotent deletion of a single server-owned UUID file; never walks or removes other paths. */
    public boolean deleteClosedRecording(String id) {
        validateId(id);
        synchronized(diskLock) {
            if(recordings.containsKey(id) || readers.containsKey(id))return false;
            try {
                secureDirectory();Path file=root.resolve(id+".cast");
                if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS))return true;
                var attributes=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if(!attributes.isRegularFile() || attributes.isOther())throw new IOException("Unsafe recording file");
                Files.delete(file);scanned=false;return true;
            }catch(IOException ex) {throw failure();}
        }
    }
    public StorageStatus storageStatus() {
        synchronized(diskLock) {
            try {
                secureDirectory();scan();long available=space.usable(root);
                boolean blocked=totalLimit>0 && storedBytes>=totalLimit || available<=minimumFree;
                boolean warning=totalLimit>0 && (double)storedBytes/totalLimit*100>=warningPercent || available-minimumFree<Math.max(1048576,minimumFree);
                return new StorageStatus(blocked?"BLOCKED":warning?"WARNING":"NORMAL",storedBytes,totalLimit,available,minimumFree,fileCount,recordings.size());
            }catch(Exception ex) {scanned=false;return new StorageStatus("UNAVAILABLE",0,totalLimit,0,minimumFree,0,recordings.size());}
        }
    }
    private static void validateId(String id) {if(id==null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw failure();}
    private static AuditPersistenceException failure() {return new AuditPersistenceException("SSH recording persistence unavailable");}
    @PreDestroy public void close() {
        for(String id:List.copyOf(recordings.keySet()))try {stopRecording(id);}catch(RuntimeException ignored) { }
        synchronized(diskLock) {
            boolean owned=directoryLock!=null;
            try {if(directoryLock!=null)directoryLock.release();}catch(IOException ignored) { }
            try {if(directoryLockChannel!=null)directoryLockChannel.close();}catch(IOException ignored) { }
            directoryLock=null;directoryLockChannel=null;
            if(owned)DIRECTORY_OWNERS.remove(root);
        }
    }
}
