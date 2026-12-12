package com.panora.gate.fortress.protocol.vnc;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.panora.gate.fortress.audit.process.NativeVncRecorder;
import com.monitoring.fortress.audit.nativevideo.VncJournalRecovery;
import com.panora.gate.fortress.spi.desktop.VideoRecordingSink;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.stream.Stream;

/** Durable task manifests make an encoder failure retryable without retaining raw frames in Java. */
@Slf4j
@Component
public final class VncNativeRecordingService {
    private static final String PART = "session.smvj.part", SEALED = "session.smvj";
    public record Job(Path directory, Path source, FileChannel lease, FileLock lock) { }
    private final VncProperties properties;
    private final VideoRecordingSink sink;
    private final Set<Path> active = ConcurrentHashMap.newKeySet();
    private final Set<Path> running = ConcurrentHashMap.newKeySet();
    private final ConcurrentMap<Path, NativeVncRecorder> encoders = new ConcurrentHashMap<>();
    private ThreadPoolExecutor executor;
    private volatile boolean stopping;

    public VncNativeRecordingService(VncProperties properties, VideoRecordingSink sink) { this.properties=properties;this.sink=sink; }
    @PostConstruct public void initialize() {
        int concurrency=Math.max(1,Math.min(32,properties.getNativeRecordingConcurrency()));
        executor=new ThreadPoolExecutor(concurrency,concurrency,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(64),
                Thread.ofPlatform().daemon(true).name("vnc-audit-recorder-",0).factory(),new ThreadPoolExecutor.AbortPolicy());
    }
    public String readinessError() {
        try { NativeVncRecorder.load(); return null; }
        catch(IOException error){return error.getMessage();}
    }
    public long maximumSourceBytes(String id) { return sink.nativeSourceMaxBytes("vnc",id); }
    public void check(String id) { sink.checkNative("vnc",id); }
    private Path root(){return sink.nativeRoot("vnc");}
    public Job begin(String sessionId,Long userId) throws IOException {
        UUID.fromString(sessionId);
        Path directory=sink.beginNative("vnc",sessionId,userId);
        FileChannel lease=FileChannel.open(directory.resolve("job.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
        FileLock lock;
        try { lock=lease.tryLock(); if(lock==null)throw new IOException("VNC recording job is owned by another process"); }
        catch(Exception error){lease.close();throw error;}
        active.add(directory);
        try {
            JSONObject job=new JSONObject();job.put("version",1);job.put("sessionId",sessionId);job.put("userId",userId);
            job.put("startTime",LocalDateTime.now().toString());job.put("state","RECORDING");job.put("integrity","COMPLETE");job.put("attempts",0);
            job.put("fps",VncRuntimeConstants.RECORDING_FRAMES_PER_SECOND);job.put("bitrateKbps",VncRuntimeConstants.RECORDING_BITRATE_KBPS);job.put("encoder",VncRuntimeConstants.RECORDING_ENCODER);
            if(Files.exists(directory.resolve("job.json")))throw new IOException("VNC recording job already exists");
            write(directory,job);return new Job(directory,directory.resolve(PART),lease,lock);
        } catch(Exception error){active.remove(directory);lock.release();lease.close();throw error;}
    }
    public void finish(Job job,boolean auditFailed) {
        Path directory=job.directory();
        try {
            JSONObject manifest=read(directory);manifest.put("endTime",LocalDateTime.now().toString());
            if (!auditFailed) {
                try { Files.move(job.source(), directory.resolve(SEALED), StandardCopyOption.ATOMIC_MOVE); }
                catch (IOException error) { log.warn("VNC audit sealing delayed; source retained for verification: {}", directory, error); }
            }
            manifest.put("state","PENDING");manifest.put("auditError",auditFailed);
            if(auditFailed){manifest.put("integrity","RECOVERED_PREFIX");manifest.put("auditErrorMessage","实时审计写入失败；仅可恢复已完整提交的片段");}
            write(directory,manifest);
        } catch(Exception error){log.error("VNC 录像任务状态保存失败，保留源记录: {}",directory,error);}
        finally{try{job.lock().release();job.lease().close();}catch(IOException error){log.error("释放 VNC 录像租约失败",error);}active.remove(directory);}
        try { sink.nativePending("vnc",directory.getFileName().toString(),auditFailed); }
        finally { submit(directory); }
    }

    @Scheduled(fixedDelay=15_000, initialDelay=15_000)
    public void recover() {
        if(executor==null||executor.isShutdown()||!Files.isDirectory(root()))return;
        try(Stream<Path> directories=Files.list(root())) {
            directories.filter(Files::isDirectory).filter(path->Files.isRegularFile(path.resolve("job.json")))
                    .forEach(this::submit);
        }catch(Exception error){log.error("扫描 VNC 后台录像任务失败",error);}
    }
    private void submit(Path directory) {
        if(stopping||executor==null||executor.isShutdown()||active.contains(directory)||!running.add(directory))return;
        try {
            JSONObject manifest=read(directory);String state=manifest.getString("state");
            if("READY".equals(state)||"AUDIT_ERROR".equals(state)||"FAILED".equals(state)){running.remove(directory);return;}
            long retryAt=manifest.getLongValue("retryAt");if(retryAt>System.currentTimeMillis()){running.remove(directory);return;}
            executor.execute(()->process(directory));
        }catch(RejectedExecutionException error){running.remove(directory);}
        catch(Exception error){running.remove(directory);log.error("读取 VNC 录像任务失败: {}",directory,error);}
    }
    private void process(Path directory) {
        boolean claimed=false;
        try (FileChannel lease=FileChannel.open(directory.resolve("job.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
             FileLock lock=lease.tryLock()) {
            if(lock!=null){sink.claimNative("vnc",directory.getFileName().toString());claimed=true;processLocked(directory);}
        }catch(OverlappingFileLockException ignored){ /* A live session or worker owns this job. */ }
        catch(Exception error){log.error("获取 VNC 录像任务锁失败: {}",directory,error);}
        finally{if(claimed)sink.releaseNative("vnc",directory.getFileName().toString());running.remove(directory);}
    }
    private void processLocked(Path directory) {
        if(stopping)return;
        JSONObject manifest=null;
        try {
            manifest=read(directory);
            if("READY".equals(manifest.getString("state"))||"AUDIT_ERROR".equals(manifest.getString("state")))return;
            String sessionId=manifest.getString("sessionId");
            if(!directory.getFileName().toString().equals(UUID.fromString(sessionId).toString()))throw new IOException("VNC job identity mismatch");
            Path sealed=directory.resolve(SEALED),part=directory.resolve(PART);
            Path source=Files.exists(sealed,LinkOption.NOFOLLOW_LINKS)?sealed:part;
            Path video=directory.resolve("session.mp4"),temporary=directory.resolve("session.mp4.part");
            VncJournalRecovery.Result result=VncJournalRecovery.inspect(source);
            if(result.complete() && !manifest.getBooleanValue("auditError") && source.equals(part)) {
                // There may have been a crash between writing END and sealing the source file.
                try(FileChannel output=FileChannel.open(part,StandardOpenOption.WRITE)){output.force(true);}
                Files.move(part,sealed,StandardCopyOption.ATOMIC_MOVE);
                source=sealed;
            }
            if(!result.complete() || manifest.getBooleanValue("auditError")) {
                Path recovered=directory.resolve("session.recovered.smvj");
                result=VncJournalRecovery.recover(source,recovered);
                source=recovered;
                manifest.put("recovered",true);
            } else manifest.remove("recovered");
            long sourceEnd=result.lastTimestampMicros();
            manifest.put("integrity",result.complete()&&!manifest.getBooleanValue("auditError")&&!manifest.getBooleanValue("recovered")?"COMPLETE":"RECOVERED_PREFIX");
            manifest.put("discardedBytes",result.discardedBytes());manifest.put("retainedBytes",result.retainedBytes());
            manifest.put("endTime",LocalDateTime.parse(manifest.getString("startTime")).plusNanos(sourceEnd*1000).toString());
            String sourceFingerprint=sourceFingerprint(source);
            manifest.put("attempts",manifest.getIntValue("attempts")+1);manifest.put("state","ENCODING");manifest.remove("error");write(directory,manifest);
            if(Files.isRegularFile(video)) {
                try { manifest.put("verification",verifyVideo(video,manifest,sourceFingerprint,sourceEnd)); }
                catch(IOException invalid) {
                    Path rejected=directory.resolve("session.rejected-"+UUID.randomUUID()+".mp4");
                    Files.move(video,rejected,StandardCopyOption.ATOMIC_MOVE);
                    manifest.put("rejectedVideo",rejected.getFileName().toString());manifest.remove("verification");
                    log.warn("VNC 已有录像校验失败，保留旧输出并根据源日志重建: {}",rejected,invalid);
                }
            }
            if(!Files.isRegularFile(video)) {
                try(NativeVncRecorder encoder=new NativeVncRecorder(source,temporary,manifest.getIntValue("fps"),manifest.getIntValue("bitrateKbps"),manifest.getString("encoder"), () -> sink.checkNative("vnc",directory.getFileName().toString()))) {
                    encoders.put(directory,encoder);
                    // Covers registration after stop() took its cancellation snapshot.
                    if(stopping)encoder.cancel();
                    try{encoder.run();}finally{encoders.remove(directory);}
                    manifest.put("progress",encoder.getProgress());
                    manifest.put("encodedSourceSha256",sourceFingerprint);
                }
                manifest.put("state","VERIFYING");write(directory,manifest);
                manifest.put("verification",verifyVideo(temporary,manifest,sourceFingerprint,sourceEnd));
                try(FileChannel output=FileChannel.open(temporary,StandardOpenOption.WRITE)){output.force(true);}
                Files.move(temporary,video,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }
            manifest.put("state","ARCHIVING");write(directory,manifest);
            boolean archived=sink.archiveFinalized("vnc",sessionId,manifest.getLong("userId"),video,
                    LocalDateTime.parse(manifest.getString("startTime")),LocalDateTime.parse(manifest.getString("endTime")),
                    "RECOVERED_PREFIX".equals(manifest.getString("integrity"))?List.of("{\"t\":0,\"type\":\"audit-recovery\",\"detail\":\"异常退出后恢复的已提交片段；未包含未知尾部\"}"):List.of(),sessionId);
            if(!archived)throw new IOException("VNC MP4 归档或索引失败，保留源记录和录像重试");
            manifest.put("state","READY");manifest.remove("retryAt");write(directory,manifest);
        }catch(Exception error){
            log.error("VNC 原生录像任务失败，保留记录以便重试: {}",directory,error);
            if(manifest!=null)try{
                boolean invalid=error instanceof VncJournalRecovery.InvalidJournalException||error instanceof NoSuchFileException;
                manifest.put("state",invalid?"AUDIT_ERROR":"RETRYING");manifest.put("error",error.getMessage());
                if(!invalid)manifest.put("retryAt",System.currentTimeMillis()+VncRuntimeConstants.RECORDING_RETRY_SECONDS*1000L);
                write(directory,manifest);
            }catch(IOException writeError){log.error("保存录像失败状态出错: {}",directory,writeError);}
        }
    }
    public JSONObject status(String sessionId) throws IOException {
        UUID.fromString(sessionId);Path directory=sink.nativeDirectory("vnc",sessionId);
        if(!Files.isRegularFile(directory.resolve("job.json")))return null;
        JSONObject manifest=read(directory);
        NativeVncRecorder encoder=encoders.get(directory);
        if(encoder!=null)try{manifest.put("progress",encoder.getProgress());}catch(IllegalStateException ignored){}
        return manifest;
    }
    private long[] verifyVideo(Path video,JSONObject manifest,String sourceFingerprint,Long recoveredSourceEnd) throws IOException {
        var progress=manifest.getJSONArray("progress");
        if(!sourceFingerprint.equals(manifest.getString("encodedSourceSha256")) || progress==null || progress.size()!=4
                || progress.getLongValue(0)<1 || progress.getLongValue(1)<0 || progress.getLongValue(2)<1 || progress.getIntValue(3)!=2)
            throw new IOException("VNC MP4 is not bound to the selected source audit journal");
        long sourceEnd=recoveredSourceEnd==null?progress.getLongValue(1):recoveredSourceEnd;
        if(progress.getLongValue(1)!=sourceEnd)throw new IOException("VNC MP4 progress belongs to a different recovered timeline");
        long[] verification=NativeVncRecorder.verify(video,progress.getLongValue(2));
        long allowance=Math.max(1,progress.getLongValue(0));
        // Equal-time source commits need distinct PTS; each record can add at most one microsecond.
        if(verification.length<5 || verification[4]<sourceEnd || verification[4]-sourceEnd>allowance)
            throw new IOException("VNC MP4 duration does not cover the source audit timeline");
        return verification;
    }
    private static String sourceFingerprint(Path source) throws IOException {
        MessageDigest digest;
        try { digest=MessageDigest.getInstance("SHA-256"); }
        catch(NoSuchAlgorithmException error){throw new IOException("SHA-256 is unavailable",error);}
        try(InputStream input=Files.newInputStream(source)) {
            byte[] buffer=new byte[64*1024];
            for(int count;(count=input.read(buffer))!=-1;)digest.update(buffer,0,count);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
    private synchronized JSONObject read(Path directory) throws IOException {
        sink.checkNative("vnc",directory.getFileName().toString());
        return JSON.parseObject(Files.readString(directory.resolve("job.json"),StandardCharsets.UTF_8));
    }
    private synchronized void write(Path directory,JSONObject manifest) throws IOException {
        sink.checkNative("vnc",directory.getFileName().toString());
        byte[] bytes=manifest.toJSONString().getBytes(StandardCharsets.UTF_8);Path temporary=directory.resolve("job.json.tmp");
        try(FileChannel output=FileChannel.open(temporary,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE)) {
            ByteBuffer buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())output.write(buffer);output.force(true);
        }
        // Windows readers in another JVM or an antivirus scanner may briefly deny replacement.
        for(int attempt=0;;attempt++) {
            try{Files.move(temporary,directory.resolve("job.json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);break;}
            catch(AccessDeniedException error){
                if(attempt>=10)throw error;
                try{Thread.sleep(20);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IOException("Interrupted committing VNC manifest",interrupted);}
            }
        }
    }
    @PreDestroy public void stop() {
        stopping=true;
        if(executor==null)return;
        executor.shutdownNow();encoders.values().forEach(NativeVncRecorder::cancel);
        try{if(!executor.awaitTermination(10,TimeUnit.SECONDS))executor.shutdownNow();}catch(InterruptedException error){Thread.currentThread().interrupt();executor.shutdownNow();}
    }
}
