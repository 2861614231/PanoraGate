package com.panora.gate.fortress.desktop;

import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.spi.AuditPersistenceException;
import com.panora.gate.fortress.spi.desktop.*;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Component;

/** Protected local files. Reserve the full per-session budget before connecting a target. */
@Component
public class LocalDesktopRecordings implements DesktopRecordingSink,VideoRecordingSink {
    private record Lease(Path file,Object fileKey,String protocol,boolean nativeJob) { }
    private final Path root;
    private final long maximum,total,minimumFree;
    private final DesktopAuditService audit;
    private final Map<String,Lease> active=new HashMap<>();
    private final Map<String,FileChannel> writers=new HashMap<>();
    private FileChannel lockChannel;
    private FileLock directoryLock;
    @Autowired public LocalDesktopRecordings(
            @Value("${panoragate.desktop.recording-directory:./recordings/desktop}") String directory,
            @Value("${panoragate.desktop.recording-max-bytes:536870912}") long maximum,
            @Value("${panoragate.desktop.recording-total-max-bytes:10737418240}") long total,
            @Value("${panoragate.desktop.recording-min-free-bytes:268435456}") long minimumFree,
            @Value("${ruoyi.profile:./data}") String publicProfile,DesktopAuditService audit) {
        this.root=Path.of(directory).toAbsolutePath().normalize();this.maximum=maximum;this.total=total;
        this.minimumFree=minimumFree;this.audit=audit;
        if(maximum<1048576 || total<maximum || minimumFree<0 || root.startsWith(Path.of(publicProfile).toAbsolutePath().normalize()))
            throw new IllegalArgumentException("Invalid desktop recording location or quota");
    }
    private void secureDirectory() throws IOException {
        for(Path p=root;p!=null;p=p.getParent())if(Files.exists(p,LinkOption.NOFOLLOW_LINKS)) {
            var a=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(a.isSymbolicLink() || a.isOther() || !a.isDirectory())throw new IOException("Unsafe recording directory");
        }
        Files.createDirectories(root);protect(root,true);
        if(directoryLock==null) {
            lockChannel=FileChannel.open(root.resolve(".panoragate.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            try{directoryLock=lockChannel.tryLock();if(directoryLock==null)throw new IOException("Recording directory in use");}
            catch(Exception ex){lockChannel.close();lockChannel=null;throw new IOException("Recording directory in use",ex);}
        }
    }
    private static void protect(Path path,boolean directory) throws IOException {
        var posix=Files.getFileAttributeView(path,PosixFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(posix!=null)posix.setPermissions(PosixFilePermissions.fromString(directory?"rwx------":"rw-------"));
        var acl=Files.getFileAttributeView(path,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(acl!=null) {
            var owner=Files.getOwner(path,LinkOption.NOFOLLOW_LINKS);
            var entry=AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner).setPermissions(EnumSet.allOf(AclEntryPermission.class));
            if(directory)entry.setFlags(AclEntryFlag.DIRECTORY_INHERIT,AclEntryFlag.FILE_INHERIT);
            acl.setAcl(List.of(entry.build()));
        }
    }
    private static void id(String id){if(id==null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw failure();}
    private static String extension(String protocol){return switch(protocol){case "rdp"->".smrd";case "vnc"->".mp4";default->throw failure();};}
    private BasicFileAttributes attributes(Path p) throws IOException {
        var a=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!a.isRegularFile() || a.isSymbolicLink() || a.isOther())throw new IOException("Unsafe recording file");return a;
    }
    private long treeBytes(Path p) throws IOException {
        var a=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(a.isSymbolicLink()||a.isOther())throw new IOException("Unsafe recording entry");
        if(a.isRegularFile()){
            try{if(((Number)Files.getAttribute(p,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue()!=1)throw new IOException("Recording hard links prohibited");}
            catch(UnsupportedOperationException ignored){}
            return a.size();
        }
        if(!a.isDirectory())throw new IOException("Unsafe recording entry");
        long bytes=0;try(var entries=Files.newDirectoryStream(p)){for(Path child:entries)bytes=Math.addExact(bytes,treeBytes(child));}return bytes;
    }
    private long used() throws IOException {
        long bytes=treeBytes(root);
        for(var lease:active.values())bytes=Math.addExact(bytes,Math.max(0,maximum-treeBytes(lease.file)));
        return bytes;
    }
    public synchronized void reserve(String sessionId,String protocol) {
        id(sessionId);if(active.containsKey(sessionId))throw failure();
        try {
            secureDirectory();long available=Files.getFileStore(root).getUsableSpace();
            // Reserve disk capacity for all active external encoders too.
            if(used()>total-maximum || available<minimumFree || maximum>available-minimumFree-active.size()*maximum)throw new IOException("Recording capacity exhausted");
            Path p=root.resolve(sessionId+extension(protocol));
            try(var channel=FileChannel.open(p,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){channel.force(true);}
            protect(p,false);active.put(sessionId,new Lease(p,attributes(p).fileKey(),protocol,false));
            audit.recording(sessionId,"RECORDING",0);
        }catch(Exception ex){active.remove(sessionId);throw failure();}
    }
    @Override public synchronized Path allocate(String protocol,String sessionId,Long userId) {
        var lease=require(sessionId,protocol);
        try{verify(lease);return lease.file;}catch(IOException ex){throw failure();}
    }
    private Lease require(String sessionId,String protocol){var lease=active.get(sessionId);if(lease==null || !lease.protocol.equals(protocol))throw failure();return lease;}
    private void verify(Lease lease) throws IOException {
        secureDirectory();
        if(lease.nativeJob){
            var a=Files.readAttributes(lease.file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(!a.isDirectory()||a.isSymbolicLink()||a.isOther()||!Objects.equals(a.fileKey(),lease.fileKey)
                ||treeBytes(lease.file)>maximum||used()>total||Files.getFileStore(root).getUsableSpace()<minimumFree)throw new IOException("Native recording unavailable");
            return;
        }
        var a=attributes(lease.file);
        if(!Objects.equals(a.fileKey(),lease.fileKey) || a.size()>maximum || Files.getFileStore(root).getUsableSpace()<minimumFree)throw new IOException("Recording unavailable");
    }
    public synchronized void check(String sessionId) {
        var lease=active.get(sessionId);if(lease==null)throw failure();
        try{verify(lease);}catch(IOException ex){throw failure();}
    }
    @Override public synchronized Recording open(DesktopRecordingRequest request) throws IOException {
        var lease=require(request.sessionId(),"rdp");verify(lease);
        if(writers.containsKey(request.sessionId()))throw new IOException("Recording already opened");
        var channel=FileChannel.open(lease.file,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
        writers.put(request.sessionId(),channel);
        ByteBuffer header=ByteBuffer.allocate(24).putInt(0x534D5252).putInt(1).putInt(request.width()).putInt(request.height()).putLong(System.currentTimeMillis());
        header.flip();write(channel,header);channel.force(false);
        return new Recording() {
            private boolean closed;
            @Override public boolean recordFrame(long elapsed,boolean keyframe,byte[] packet) {
                synchronized(LocalDesktopRecordings.this) {
                    if(closed || packet==null || packet.length==0 || packet.length>8*1024*1024)return false;
                    try {
                        verify(lease);if(channel.size()>maximum-16-packet.length)return false;
                        ByteBuffer frame=ByteBuffer.allocate(16).putLong(Math.max(0,elapsed)).putInt(keyframe?1:0).putInt(packet.length);
                        frame.flip();write(channel,frame);write(channel,ByteBuffer.wrap(packet));channel.force(false);return true;
                    }catch(IOException ex){return false;}
                }
            }
            @Override public void close() {synchronized(LocalDesktopRecordings.this) {
                if(closed)return;closed=true;
                try{channel.force(true);channel.close();writers.remove(request.sessionId());}
                catch(IOException ex){throw failure();}
            }}
        };
    }
    private static void write(FileChannel channel,ByteBuffer data) throws IOException {while(data.hasRemaining())channel.write(data);}
    @Override public synchronized void archive(String protocol,String sessionId,Long userId,Path video,LocalDateTime start,List<String> events) {
        var lease=require(sessionId,protocol);
        try {
            if(!lease.file.equals(video.toAbsolutePath().normalize()))throw new IOException("Unexpected video path");
            verify(lease);try(var channel=FileChannel.open(lease.file,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){channel.force(true);}
        }catch(IOException ex){throw failure();}
    }
    /** Called only once the protocol and encoder have stopped writing. */
    public synchronized void finish(String sessionId,boolean failed) {
        var lease=active.get(sessionId);if(lease==null)return;
        try {
            if(lease.nativeJob){
                verify(lease);
                if(!Files.exists(lease.file.resolve("job.json"),LinkOption.NOFOLLOW_LINKS)){audit.recording(sessionId,"INCOMPLETE",treeBytes(lease.file));active.remove(sessionId);}
                return;
            }
            var writer=writers.remove(sessionId);if(writer!=null){writer.force(true);writer.close();}
            verify(lease);long size=attributes(lease.file).size();
            audit.recording(sessionId,failed || size<=(lease.protocol.equals("rdp")?24:0)?"INCOMPLETE":"READY",size);
            active.remove(sessionId);
        }catch(Exception ex){throw failure();}
    }
    public synchronized FileChannel openRead(String sessionId,String protocol) {
        id(sessionId);if(active.containsKey(sessionId))throw new FortressException(409,"录像正在写入，请在会话结束后回放");
        try {
            secureDirectory();Path job=nativeDirectory(protocol,sessionId);Path p=job.resolve("session.mp4");
            if(!Files.exists(p,LinkOption.NOFOLLOW_LINKS))p=root.resolve(sessionId+extension(protocol));
            var a=attributes(p);if(a.size()>maximum)throw failure();
            return FileChannel.open(p,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS);
        }catch(IOException ex){throw failure();}
    }
    @Override public synchronized Path nativeRoot(String protocol) {
        extension(protocol);
        try{secureDirectory();Path directory=root.resolve(protocol+"-native");
            if(Files.exists(directory,LinkOption.NOFOLLOW_LINKS))safeDirectory(directory);
            else Files.createDirectory(directory);
            protect(directory,true);return directory;
        }catch(IOException ex){throw failure();}
    }
    private static void safeDirectory(Path p) throws IOException {
        var a=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!a.isDirectory()||a.isSymbolicLink()||a.isOther())throw new IOException("Unsafe job directory");
    }
    @Override public synchronized Path nativeDirectory(String protocol,String id) {
        id(id);Path p=nativeRoot(protocol).resolve(id);
        try{if(Files.exists(p,LinkOption.NOFOLLOW_LINKS)){safeDirectory(p);treeBytes(p);}return p;}
        catch(IOException ex){throw failure();}
    }
    public synchronized void reserveNative(String id,String protocol) {
        id(id);if(active.containsKey(id))throw failure();
        try{
            Path p=nativeDirectory(protocol,id);long available=Files.getFileStore(root).getUsableSpace();
            if(used()>total-maximum||available<minimumFree||maximum>available-minimumFree-active.size()*maximum)throw new IOException("Recording capacity exhausted");
            Files.createDirectory(p);protect(p,true);
            var a=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            active.put(id,new Lease(p,a.fileKey(),protocol,true));audit.recording(id,"RECORDING",0);
        }catch(Exception ex){active.remove(id);throw failure();}
    }
    @Override public synchronized Path beginNative(String protocol,String id,Long userId) {
        var lease=require(id,protocol);if(!lease.nativeJob)throw failure();
        checkNative(protocol,id);return lease.file;
    }
    @Override public synchronized void claimNative(String protocol,String id) {
        if(active.containsKey(id)){checkNative(protocol,id);return;}
        try{
            Path p=nativeDirectory(protocol,id);safeDirectory(p);long size=treeBytes(p),available=Files.getFileStore(root).getUsableSpace();
            long reserved=active.size()*maximum;
            if(size>maximum||used()>total-(maximum-size)||available<minimumFree||maximum-size>available-minimumFree-reserved)throw new IOException("Recording recovery capacity exhausted");
            var a=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            active.put(id,new Lease(p,a.fileKey(),protocol,true));
        }catch(Exception ex){throw failure();}
    }
    @Override public synchronized long nativeSourceMaxBytes(String protocol,String id){checkNative(protocol,id);return maximum/4-65536;}
    @Override public synchronized void releaseNative(String protocol,String id){var lease=active.get(id);if(lease!=null&&lease.nativeJob&&lease.protocol.equals(protocol))active.remove(id);}
    @Override public synchronized void checkNative(String protocol,String id) {
        try{var lease=active.get(id);
            if(lease!=null){if(!lease.nativeJob||!lease.protocol.equals(protocol))throw failure();verify(lease);}
            else{Path p=nativeDirectory(protocol,id);safeDirectory(p);if(treeBytes(p)>maximum||used()>total||Files.getFileStore(root).getUsableSpace()<minimumFree)throw failure();}
        }catch(IOException ex){throw failure();}
    }
    @Override public synchronized void nativePending(String protocol,String id,boolean failed){checkNative(protocol,id);audit.recording(id,"ENCODING",0);}
    @Override public synchronized boolean archiveFinalized(String protocol,String id,Long userId,Path video,LocalDateTime start,
                                                          LocalDateTime end,List<String> events,String recordingId) {
        if(!id.equals(recordingId))throw failure();
        var session=audit.requireSession(id,userId,false);
        if(!protocol.equals(session.getProtocol()))throw failure();
        if("ACTIVE".equals(session.getState())||"CONNECTING".equals(session.getState()))return false;
        checkNative(protocol,id);Path expected=nativeDirectory(protocol,id).resolve("session.mp4");
        try{
            if(!expected.equals(video.toAbsolutePath().normalize()))throw failure();
            long size=attributes(expected).size();if(size==0)throw failure();
            try(var channel=FileChannel.open(expected,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){channel.force(true);}
            audit.recording(id,!events.isEmpty()||"FAILED".equals(session.getState())?"RECOVERED":"READY",size);
            active.remove(id);return true;
        }catch(IOException ex){throw failure();}
    }
    private static AuditPersistenceException failure(){return new AuditPersistenceException("Desktop recording persistence unavailable");}
    @PreDestroy public synchronized void close() {
        for(var channel:writers.values())try{channel.close();}catch(IOException ignored){}writers.clear();
        try{if(directoryLock!=null)directoryLock.release();}catch(IOException ignored){}
        try{if(lockChannel!=null)lockChannel.close();}catch(IOException ignored){}
    }
}
