package com.panora.gate.fortress.protocol.rdp;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.panora.gate.fortress.audit.process.NativeRdpRecorder;
import com.panora.gate.fortress.audit.process.NativeAuditProcess;
import com.monitoring.fortress.audit.nativevideo.RdpJournalRecovery;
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
public final class RdpNativeRecordingService {
    public record Job(Path directory, Path source, FileChannel lease, FileLock lock) { }
    private final RdpProperties properties;
    private final VideoRecordingSink sink;
    private final Set<Path> active = ConcurrentHashMap.newKeySet();
    private final Set<Path> running = ConcurrentHashMap.newKeySet();
    private final ConcurrentMap<Path, NativeRdpRecorder> encoders = new ConcurrentHashMap<>();
    private final ConcurrentMap<Path, NativeAuditProcess> replayWorkers = new ConcurrentHashMap<>();
    private long readyAt;
    private ThreadPoolExecutor executor;
    private volatile boolean stopping;

    public RdpNativeRecordingService(RdpProperties properties, VideoRecordingSink sink) { this.properties=properties;this.sink=sink; }
    @PostConstruct public void initialize() {
        int concurrency=Math.max(1,Math.min(32,properties.getNativeRecordingConcurrency()));
        executor=new ThreadPoolExecutor(concurrency,concurrency,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(64),
                Thread.ofPlatform().daemon(true).name("rdp-audit-recorder-",0).factory(),new ThreadPoolExecutor.AbortPolicy());
    }
    public synchronized String readinessError() {
        if (readyAt != 0 && System.nanoTime() - readyAt < TimeUnit.MINUTES.toNanos(5)) return null;
        try (var worker = RdpReplayWorker.process()) {
            var request = new JSONObject();
            request.put("action", "check");
            request.put("executable", properties.getReplayExecutable());
            worker.execute(request, () -> { }, 30);
            readyAt = System.nanoTime();
            return null;
        } catch (IOException error) { return error.getMessage(); }
    }
    public long maximumSourceBytes(String id) { return sink.nativeSourceMaxBytes("rdp",id); }
    public void check(String id) { sink.checkNative("rdp",id); }
    private Path root(){return sink.nativeRoot("rdp");}
    Job beginProtocol(String sessionId, Long userId) throws IOException {
        UUID.fromString(sessionId);
        Path directory=sink.beginNative("rdp",sessionId,userId);
        FileChannel lease=FileChannel.open(directory.resolve("job.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
        FileLock lock;
        try { lock=lease.tryLock(); if(lock==null)throw new IOException("RDP recording job is owned by another process"); }
        catch(Exception error){lease.close();throw error;}
        active.add(directory);
        try {
            JSONObject job=new JSONObject();job.put("version",1);job.put("sessionId",sessionId);job.put("userId",userId);
            job.put("startTime",LocalDateTime.now().toString());job.put("state","RECORDING");job.put("integrity","COMPLETE");job.put("attempts",0);
            job.put("fps", com.monitoring.fortress.audit.nativevideo.NativeRdpRecorder.FIXED_FRAME_RATE);
            if(Files.exists(directory.resolve("job.json")))throw new IOException("RDP recording job already exists");
            job.put("sourceFormat", RdpProtocolRecording.FORMAT);
            write(directory, job);
            return new Job(directory, directory.resolve(RdpProtocolRecording.PART), lease, lock);
        } catch(Exception error){active.remove(directory);lock.release();lease.close();throw error;}
    }
    public void finish(Job job,boolean auditFailed) {
        Path directory=job.directory();
        try {
            JSONObject manifest=read(directory);manifest.put("endTime",LocalDateTime.now().toString());
            if (!auditFailed && isProtocol(manifest)) {
                try {
                    Files.move(job.source(), directory.resolve(RdpProtocolRecording.SEALED), StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException error) {
                    log.warn("RDP SMRP sealing delayed; the source is retained for recovery: {}", directory, error);
                }
            }
            manifest.put("state","PENDING");manifest.put("auditError",auditFailed);
            if(auditFailed){manifest.put("integrity","RECOVERED_PREFIX");manifest.put("auditErrorMessage","实时审计写入失败；仅可恢复已完整提交的片段");}
            write(directory,manifest);
        } catch(Exception error){log.error("RDP 录像任务状态保存失败，保留源记录: {}",directory,error);}
        finally{try{job.lock().release();job.lease().close();}catch(IOException error){log.error("释放 RDP 录像租约失败",error);}active.remove(directory);}
        sink.nativePending("rdp",directory.getFileName().toString(),auditFailed);
        submit(directory);
    }

    @Scheduled(fixedDelay=15_000, initialDelay=15_000)
    public void recover() {
        if(executor==null||executor.isShutdown()||!Files.isDirectory(root()))return;
        try(Stream<Path> directories=Files.list(root())) {
            directories.filter(Files::isDirectory).filter(path->Files.isRegularFile(path.resolve("job.json")))
                    .forEach(this::submit);
        }catch(Exception error){log.error("扫描 RDP 后台录像任务失败",error);}
    }
    private void submit(Path directory) {
        if(stopping||executor==null||executor.isShutdown()||active.contains(directory)||!running.add(directory))return;
        try {
            JSONObject manifest=read(directory);String state=manifest.getString("state");
            if("READY".equals(state)||"AUDIT_ERROR".equals(state)||"FAILED".equals(state)){running.remove(directory);return;}
            long retryAt=manifest.getLongValue("retryAt");if(retryAt>System.currentTimeMillis()){running.remove(directory);return;}
            executor.execute(()->process(directory));
        }catch(RejectedExecutionException error){running.remove(directory);}
        catch(Exception error){running.remove(directory);log.error("读取 RDP 录像任务失败: {}",directory,error);}
    }
    private void process(Path directory) {
        boolean claimed=false;
        try (FileChannel lease=FileChannel.open(directory.resolve("job.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
             FileLock lock=lease.tryLock()) {
            if(lock!=null){sink.claimNative("rdp",directory.getFileName().toString());claimed=true;processLocked(directory);}
        }catch(OverlappingFileLockException ignored){ /* A live session or worker owns this job. */ }
        catch(Exception error){log.error("获取 RDP 录像任务锁失败: {}",directory,error);}
        finally{if(claimed)sink.releaseNative("rdp",directory.getFileName().toString());running.remove(directory);}
    }
    private void processLocked(Path directory) {
        if(stopping)return;
        JSONObject manifest=null;
        try {
            manifest=read(directory);
            if("READY".equals(manifest.getString("state"))||"AUDIT_ERROR".equals(manifest.getString("state")))return;
            String sessionId=manifest.getString("sessionId");
            if(!directory.getFileName().toString().equals(UUID.fromString(sessionId).toString()))throw new IOException("RDP job identity mismatch");
            if (isProtocol(manifest)) {
                processProtocol(directory, sessionId, manifest);
                return;
            }
            Path source=directory.resolve("session.smrg"),video=directory.resolve("session.mp4"),temporary=directory.resolve("session.mp4.part");
            Long recoveredSourceEnd=null;
            if("RECORDING".equals(manifest.getString("state")) || manifest.getBooleanValue("recovered") || manifest.getBooleanValue("auditError")) {
                Path recovered=directory.resolve("session.recovered.smrg");
                RdpJournalRecovery.Result result=RdpJournalRecovery.recover(source,recovered);
                source=recovered;
                recoveredSourceEnd=result.lastTimestampMicros();
                manifest.put("recovered",true);manifest.put("integrity",result.complete()&&!manifest.getBooleanValue("auditError")?"COMPLETE":"RECOVERED_PREFIX");
                manifest.put("discardedBytes",result.discardedBytes());manifest.put("retainedBytes",result.retainedBytes());
                manifest.put("endTime",LocalDateTime.parse(manifest.getString("startTime")).plusNanos(result.lastTimestampMicros()*1000).toString());
                write(directory,manifest);
            }
            String sourceFingerprint=sourceFingerprint(source);
            manifest.put("attempts",manifest.getIntValue("attempts")+1);manifest.put("state","ENCODING");manifest.remove("error");write(directory,manifest);
            if(Files.isRegularFile(video)) {
                try { manifest.put("verification",verifyVideo(video,manifest,sourceFingerprint,recoveredSourceEnd)); }
                catch(IOException invalid) {
                    Path rejected=directory.resolve("session.rejected-"+UUID.randomUUID()+".mp4");
                    Files.move(video,rejected,StandardCopyOption.ATOMIC_MOVE);
                    manifest.put("rejectedVideo",rejected.getFileName().toString());manifest.remove("verification");
                    log.warn("RDP 已有录像校验失败，保留旧输出并根据源日志重建: {}",rejected,invalid);
                }
            }
            if(!Files.isRegularFile(video)) {
                try(NativeRdpRecorder encoder=new NativeRdpRecorder(source,temporary,manifest.getIntValue("fps"),manifest.getIntValue("bitrateKbps"),manifest.getString("encoder"), () -> sink.checkNative("rdp",directory.getFileName().toString()))) {
                    encoders.put(directory,encoder);
                    // Covers registration after stop() took its cancellation snapshot.
                    if(stopping)encoder.cancel();
                    try{encoder.run();}finally{encoders.remove(directory);}
                    manifest.put("progress",encoder.getProgress());
                    manifest.put("encodedSourceSha256",sourceFingerprint);
                }
                manifest.put("state","VERIFYING");write(directory,manifest);
                manifest.put("verification",verifyVideo(temporary,manifest,sourceFingerprint,recoveredSourceEnd));
                try(FileChannel output=FileChannel.open(temporary,StandardOpenOption.WRITE)){output.force(true);}
                Files.move(temporary,video,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }
            manifest.put("state","ARCHIVING");write(directory,manifest);
            boolean archived=sink.archiveFinalized("rdp",sessionId,manifest.getLong("userId"),video,
                    LocalDateTime.parse(manifest.getString("startTime")),LocalDateTime.parse(manifest.getString("endTime")),
                    "RECOVERED_PREFIX".equals(manifest.getString("integrity"))?List.of("{\"t\":0,\"type\":\"audit-recovery\",\"detail\":\"异常退出后恢复的已提交片段；未包含未知尾部\"}"):List.of(),sessionId);
            if(!archived)throw new IOException("RDP MP4 归档或索引失败，保留源记录和录像重试");
            manifest.put("state","READY");manifest.remove("retryAt");write(directory,manifest);
        }catch(Exception error){
            log.error("RDP 原生录像任务失败，保留记录以便重试: {}",directory,error);
            if(manifest!=null)try{
                boolean invalid=error instanceof RdpJournalRecovery.InvalidJournalException
                        || error instanceof RdpProtocolRecording.InvalidProtocolException || error instanceof NoSuchFileException;
                manifest.put("state",invalid?"AUDIT_ERROR":"RETRYING");manifest.put("error",error.getMessage());
                if(!invalid)manifest.put("retryAt",System.currentTimeMillis()+RdpRuntimeConstants.NATIVE_RECORDING_RETRY_SECONDS*1000L);
                write(directory,manifest);
            }catch(IOException writeError){log.error("保存录像失败状态出错: {}",directory,writeError);}
        }
    }
    private static boolean isProtocol(JSONObject manifest) {
        return RdpProtocolRecording.FORMAT.equals(manifest.getString("sourceFormat"));
    }

    private void processProtocol(Path directory, String sessionId, JSONObject manifest) throws IOException {
        Path sealed = directory.resolve(RdpProtocolRecording.SEALED);
        Path part = directory.resolve(RdpProtocolRecording.PART);
        Path source = Files.exists(sealed, LinkOption.NOFOLLOW_LINKS) ? sealed : part;
        var audit = RdpProtocolRecording.inspect(source);
        if (audit.graphicsChannel() == 0 || audit.width() == 0 || audit.height() == 0)
            throw new RdpProtocolRecording.InvalidProtocolException("Missing SMRP graphics channel metadata");
        if (source.equals(part) && audit.complete()) {
            Files.move(part, sealed, StandardCopyOption.ATOMIC_MOVE);
            source = sealed;
        }
        var start = LocalDateTime.parse(manifest.getString("startTime"));
        var end = start.plusNanos(audit.durationNanos());
        manifest.put("endTime", end.toString());
        manifest.put("sourceVerification", audit.status());
        manifest.put("integrity", audit.complete() && !manifest.getBooleanValue("auditError") ? "COMPLETE" : "RECOVERED_PREFIX");
        manifest.put("state", "ENCODING");
        manifest.put("attempts", manifest.getIntValue("attempts") + 1);
        manifest.remove("error");
        write(directory, manifest);

        Path video = directory.resolve("session.mp4"), temporary = directory.resolve("session.mp4.part");
        long micros = audit.durationNanos() / 1000;
        long frames = expectedProtocolFrames(micros);
        String fingerprint = audit.contentSha256() + ":" + audit.retainedBytes() + ":" + audit.durationNanos();
        Runnable quota = () -> sink.checkNative("rdp", sessionId);
        if (Files.isRegularFile(video, LinkOption.NOFOLLOW_LINKS)) {
            try {
                if (!fingerprint.equals(manifest.getString("encodedProtocolSource")))
                    throw new IOException("RDP MP4 is not bound to the verified SMRP source");
                var request = new JSONObject();
                request.put("action", "verify");
                request.put("video", video.toString());
                request.put("frames", frames);
                manifest.put("verification", checkProtocolVideo(runReplay(directory, request, quota), frames, micros));
            } catch (IOException invalid) {
                if (stopping || Thread.currentThread().isInterrupted()) throw invalid;
                Path rejected = directory.resolve("session.rejected-" + UUID.randomUUID() + ".mp4");
                Files.move(video, rejected, StandardCopyOption.ATOMIC_MOVE);
                manifest.put("rejectedVideo", rejected.getFileName().toString());
                manifest.remove("verification");
            }
        }
        if (!Files.isRegularFile(video, LinkOption.NOFOLLOW_LINKS)) {
            quota.run();
            Files.deleteIfExists(temporary); // Only discard the unpublished derivative from an interrupted attempt.
            var request = new JSONObject();
            request.put("action", "encode");
            request.put("source", source.toString());
            request.put("video", temporary.toString());
            request.put("sha256", audit.contentSha256());
            request.put("retainedBytes", audit.retainedBytes());
            request.put("durationNanos", audit.durationNanos());
            request.put("complete", audit.complete());
            request.put("executable", properties.getReplayExecutable());
            JSONObject response = runReplay(directory, request, quota);
            manifest.put("verification", checkProtocolVideo(response, frames, micros));
            manifest.put("incompleteGraphicsTail", response.getBooleanValue("incompleteGraphicsTail"));
            manifest.put("encodedProtocolSource", fingerprint);
            write(directory, manifest);
            try (FileChannel output = FileChannel.open(temporary, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                output.force(true);
            }
            Files.move(temporary, video, StandardCopyOption.ATOMIC_MOVE);
        }
        manifest.put("state", "ARCHIVING");
        write(directory, manifest);
        boolean recovered = "RECOVERED_PREFIX".equals(manifest.getString("integrity")) || manifest.getBooleanValue("incompleteGraphicsTail");
        var events = recovered ? List.of("{\"t\":0,\"type\":\"audit-recovery\",\"detail\":\"仅回放可验证的完整图形帧\"}") : List.<String>of();
        if (!sink.archiveFinalized("rdp", sessionId, manifest.getLong("userId"), video, start, end, events, sessionId))
            throw new IOException("RDP MP4 归档或索引失败，保留源记录和录像重试");
        manifest.put("state", "READY");
        manifest.remove("retryAt");
        write(directory, manifest);
    }

    private JSONObject runReplay(Path directory, JSONObject request, Runnable quota) throws IOException {
        try (var worker = RdpReplayWorker.process()) {
            replayWorkers.put(directory, worker);
            if (stopping) worker.cancel();
            try { return worker.execute(request, quota, TimeUnit.HOURS.toSeconds(12)); }
            finally { replayWorkers.remove(directory, worker); }
        }
    }

    static long expectedProtocolFrames(long micros) {
        int fps = com.monitoring.fortress.audit.nativevideo.NativeRdpRecorder.FIXED_FRAME_RATE;
        return Math.max(1, micros / 1_000_000 * fps + (micros % 1_000_000 * fps + 999_999) / 1_000_000);
    }

    private static long[] checkProtocolVideo(JSONObject response, long frames, long micros) throws IOException {
        var array = response.getJSONArray("verification");
        if (array == null || array.size() < 5 || array.getLongValue(0) != frames
                || array.getLongValue(4) < micros || array.getLongValue(4) - micros > 33_334)
            throw new IOException("RDP MP4 duration does not cover the verified SMRP timeline");
        return array.toJavaObject(long[].class);
    }

    public JSONObject status(String sessionId) throws IOException {
        UUID.fromString(sessionId);Path directory=sink.nativeDirectory("rdp",sessionId);
        if(!Files.isRegularFile(directory.resolve("job.json")))return null;
        JSONObject manifest=read(directory);
        NativeRdpRecorder encoder=encoders.get(directory);
        if(encoder!=null)try{manifest.put("progress",encoder.getProgress());}catch(IllegalStateException ignored){}
        return manifest;
    }
    private long[] verifyVideo(Path video,JSONObject manifest,String sourceFingerprint,Long recoveredSourceEnd) throws IOException {
        var progress=manifest.getJSONArray("progress");
        if(!sourceFingerprint.equals(manifest.getString("encodedSourceSha256")) || progress==null || progress.size()!=4
                || progress.getLongValue(0)<1 || progress.getLongValue(1)<0 || progress.getLongValue(2)<1 || progress.getIntValue(3)!=2)
            throw new IOException("RDP MP4 is not bound to the selected source audit journal");
        long sourceEnd=recoveredSourceEnd==null?progress.getLongValue(1):recoveredSourceEnd;
        if(progress.getLongValue(1)!=sourceEnd)throw new IOException("RDP MP4 progress belongs to a different recovered timeline");
        long[] verification=NativeRdpRecorder.verify(video,progress.getLongValue(2));
        long allowance=Math.max(1,progress.getLongValue(0));
        // Equal-time source commits need distinct PTS; each record can add at most one microsecond.
        if(verification.length<5 || verification[4]<sourceEnd || verification[4]-sourceEnd>allowance)
            throw new IOException("RDP MP4 duration does not cover the source audit timeline");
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
        sink.checkNative("rdp",directory.getFileName().toString());
        return JSON.parseObject(Files.readString(directory.resolve("job.json"),StandardCharsets.UTF_8));
    }
    private synchronized void write(Path directory,JSONObject manifest) throws IOException {
        sink.checkNative("rdp",directory.getFileName().toString());
        byte[] bytes=manifest.toJSONString().getBytes(StandardCharsets.UTF_8);Path temporary=directory.resolve("job.json.tmp");
        try(FileChannel output=FileChannel.open(temporary,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE)) {
            ByteBuffer buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())output.write(buffer);output.force(true);
        }
        // Windows readers in another JVM or an antivirus scanner may briefly deny replacement.
        for(int attempt=0;;attempt++) {
            try{Files.move(temporary,directory.resolve("job.json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);break;}
            catch(AccessDeniedException error){
                if(attempt>=10)throw error;
                try{Thread.sleep(20);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IOException("Interrupted committing RDP manifest",interrupted);}
            }
        }
    }
    @PreDestroy public void stop() {
        stopping=true;
        if(executor==null)return;
        executor.shutdownNow();encoders.values().forEach(NativeRdpRecorder::cancel);
        replayWorkers.values().forEach(NativeAuditProcess::cancel);
        try{if(!executor.awaitTermination(10,TimeUnit.SECONDS))executor.shutdownNow();}catch(InterruptedException error){Thread.currentThread().interrupt();executor.shutdownNow();}
    }
}
