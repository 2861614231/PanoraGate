package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.mapper.SshMapper;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Bounded, opt-in recording retention. SQL session and command history is never removed here. */
@Component
public class SshStorageMaintenance {
    public record Status(LocalSessionRecorder.StorageStatus storage,int retentionDays,boolean cleanupEnabled,
                         List<String> candidateSessionIds,int batchLimit) { }
    private static final Logger log=LoggerFactory.getLogger(SshStorageMaintenance.class);
    private final SshMapper mapper;
    private final LocalSessionRecorder recorder;
    private final int days,batchLimit;
    private final boolean cleanupEnabled;
    private final AtomicBoolean running=new AtomicBoolean();
    private String lastStatus;
    public SshStorageMaintenance(SshMapper mapper,LocalSessionRecorder recorder,
            @Value("${panoragate.ssh.recording-retention-days:0}") int days,
            @Value("${panoragate.ssh.recording-cleanup-enabled:false}") boolean cleanupEnabled,
            @Value("${panoragate.ssh.recording-cleanup-batch:100}") int batchLimit) {
        if(days<0 || days>36500 || batchLimit<1 || batchLimit>1000 || cleanupEnabled && days==0)
            throw new IllegalArgumentException("Invalid SSH recording retention policy");
        this.mapper=mapper;this.recorder=recorder;this.days=days;this.cleanupEnabled=cleanupEnabled;this.batchLimit=batchLimit;
    }
    public Status status() {
        return new Status(recorder.storageStatus(),days,cleanupEnabled,days==0?List.of():mapper.expiredRecordings(days,batchLimit),batchLimit);
    }
    @Scheduled(fixedDelayString="${panoragate.ssh.storage-monitor-interval-ms:60000}")
    public synchronized void monitor() {
        var status=recorder.storageStatus();
        if(!"NORMAL".equals(status.status()))
            log.warn("SSH recording storage status={}, usedBytes={}, usableBytes={}, totalLimitBytes={}, minimumFreeBytes={}",
                status.status(),status.usedBytes(),status.usableBytes(),status.totalLimitBytes(),status.minimumFreeBytes());
        else if(lastStatus!=null && !"NORMAL".equals(lastStatus))log.info("SSH recording storage recovered");
        lastStatus=status.status();
    }
    @Scheduled(fixedDelayString="${panoragate.ssh.recording-cleanup-interval-ms:3600000}")
    public void cleanup() {
        if(!cleanupEnabled || !running.compareAndSet(false,true))return;
        try {
            for(String id:mapper.expiredRecordings(days,batchLimit)) {
                try {
                    if(mapper.claimExpiredRecording(id,days)!=1)continue;
                    if(recorder.deleteClosedRecording(id)) {
                        if(mapper.finishExpiredRecording(id)!=1)throw new IllegalStateException("Recording expiration receipt unavailable");
                        log.info("SSH recording expired: sessionId={}, retentionDays={}",id,days);
                    }
                }catch(RuntimeException ex) {
                    log.warn("SSH recording expiration pending retry: sessionId={}, exception={}",id,ex.getClass().getSimpleName());
                }
            }
        }catch(RuntimeException ex) {log.warn("SSH recording cleanup unavailable: exception={}",ex.getClass().getSimpleName());}
        finally {running.set(false);}
    }
}
