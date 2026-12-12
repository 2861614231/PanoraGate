package com.panora.gate.web.fortress.ssh;

import com.panora.gate.fortress.mapper.SftpAuditMapper;
import com.panora.gate.fortress.mapper.SftpAuditMapper.Event;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.ssh.*;
import com.panora.gate.fortress.ssh.SftpPolicy.Action;
import com.panora.gate.web.fortress.ssh.SshSessions.FileSession;
import jakarta.servlet.http.HttpServletResponse;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.sshd.sftp.common.*;
import org.springframework.beans.factory.annotation.Value;
import jakarta.annotation.PostConstruct;
import org.springframework.http.ContentDisposition;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class SftpOperations {
    record Request(long grantId, Action operation, String path, String target, Long size, Boolean overwrite) {
        Request { if(size==null) size=0L; if(overwrite==null) overwrite=false; }
    }
    record Ticket(String id, long size) { }
    private final SshAccessService access;
    private final SftpAuditMapper audit;
    private final Map<String,Task> tasks=new ConcurrentHashMap<>();
    private final Map<String,Integer> browsing=new HashMap<>();
    @Value("${panoragate.sftp.max-bytes:1073741824}") long maxBytes;
    @Value("${panoragate.sftp.per-session:2}") int perSession;
    @Value("${panoragate.sftp.per-user:5}") int perUser;
    @Value("${panoragate.sftp.global-limit:30}") int globalLimit;
    @Value("${panoragate.sftp.idle-seconds:120}") long idleSeconds;

    SftpOperations(SshAccessService access,SftpAuditMapper audit) { this.access=access; this.audit=audit; }
    @PostConstruct public void recover() { audit.recover(); }

    List<SftpPolicy> policies(FileSession session) {
        return access.fileGrants(session.grant()).stream().map(SftpPolicy::from).toList();
    }
    private SftpPolicy authorize(FileSession session,Request r) {
        var policy=policies(session).stream().filter(p->p.id()==r.grantId()).findFirst().orElseThrow(FortressException::denied);
        policy.check(r.operation(),r.path());
        if(r.operation()==Action.RENAME) {
            policy.check(Action.RENAME,r.target());
            if(!r.path().substring(0,r.path().lastIndexOf('/')).equals(r.target().substring(0,r.target().lastIndexOf('/'))))
                throw FortressException.invalid("仅支持同目录重命名");
        }
        if(r.overwrite()) policy.check(Action.OVERWRITE,r.path());
        return policy;
    }
    private Event begin(String id,Request r) {
        if(r.operation()==null || r.path()==null || r.path().length()>1024 || r.target()!=null && r.target().length()>1024)
            throw FortressException.invalid("文件操作参数无效");
        var e=new Event(); e.setSessionId(id); e.setGrantId(r.grantId()); e.setOperation(r.operation().name());
        e.setSourcePath(r.path()); e.setTargetPath(r.target()); e.setTransferredBytes(0L);
        if(audit.start(e)!=1 || e.getId()==null) throw new FortressException(503,"文件审计不可用");
        return e;
    }
    private void finish(Event e,String status) {
        e.setStatus(status);
        if(audit.finish(e)!=1) throw new FortressException(503,"文件审计写入失败");
    }
    private static FortressException error(Exception ex) {
        if(ex instanceof FortressException f) return f;
        if(ex instanceof SftpFiles.UnsafePath) return new FortressException(403,"禁止访问符号链接、特殊文件或非规范路径");
        if(ex instanceof SftpFiles.Conflict) return new FortressException(409,"同名文件已存在或目标不可替换");
        if(ex instanceof SftpException s) {
            if(s.getStatus()==SftpConstants.SSH_FX_PERMISSION_DENIED) return new FortressException(403,"目标服务器拒绝文件操作");
            if(s.getStatus()==SftpConstants.SSH_FX_NO_SUCH_FILE) return new FortressException(404,"远程路径不存在");
        }
        return new FortressException(502,"远程文件操作失败，请检查 SFTP 子系统、目录和权限");
    }
    private static String failure(Exception ex) { return error(ex).status()==403 ? "DENIED" : "FAILED"; }

    Object action(String id,FileSession session,Request r) {
        synchronized(browsing) {
            if(browsing.getOrDefault(id,0)>=2) throw busy();
            browsing.merge(id,1,Integer::sum);
        }
        try {
            Event e=begin(id,r);
            String result="FAILED";
            try {
                SftpPolicy p=authorize(session,r);
                Object value;
                try(var files=session.connection().files()) {
                    value=switch (r.operation()) {
                        case LIST -> files.list(r.path(),p::visible);
                        case MKDIR -> { files.mkdir(r.path()); yield true; }
                        case DELETE -> { files.delete(r.path()); yield true; }
                        case RENAME -> { files.rename(r.path(),r.target()); yield true; }
                        default -> throw FortressException.invalid("不支持此文件操作");
                    };
                }
                result="SUCCESS";
                return value;
            } catch(Exception ex) { result=failure(ex); throw error(ex); }
            finally { finish(e,result); }
        } finally { synchronized(browsing) { browsing.computeIfPresent(id,(k,v)->v==1 ? null : v-1); } }
    }

    private static final class Task {
        final String id=UUID.randomUUID().toString();
        final FileSession session;
        final Event event;
        final Request request;
        long size;
        volatile long bytes,lastProgress=System.nanoTime();
        long lastCheck;
        volatile String cancellation;
        volatile boolean committing;
        volatile Thread worker;
        Task(FileSession s,Event e,Request r) { session=s; event=e; request=r; size=r.size(); }
    }
    private static FortressException busy() { return new FortressException(429,"文件任务过多，请稍后重试"); }
    private synchronized void reserve(Task t) {
        if(tasks.size()>=globalLimit || tasks.values().stream().filter(x->x.session.grant().userId().equals(t.session.grant().userId())).count()>=perUser
                || tasks.values().stream().filter(x->x.event.getSessionId().equals(t.event.getSessionId())).count()>=perSession) throw busy();
        t.worker=Thread.currentThread();
        tasks.put(t.id,t);
    }
    Ticket prepare(String id,FileSession session,Request r) {
        var task=new Task(session,begin(id,r),r);
        try {
            if(r.operation()!=Action.UPLOAD && r.operation()!=Action.DOWNLOAD) throw FortressException.invalid("请选择上传或下载");
            authorize(session,r);
            reserve(task);
            if(r.operation()==Action.DOWNLOAD) try(var files=session.connection().files()) { task.size=files.size(r.path()); }
            if(task.size<0 || task.size>maxBytes) throw new FortressException(413,"文件超出传输大小限制");
            task.lastProgress=System.nanoTime();
            task.worker=null;
            return new Ticket(task.id,task.size);
        } catch(Exception ex) {
            tasks.remove(task.id,task); finish(task.event,failure(ex)); throw error(ex);
        }
    }
    private Task find(String id,String ticket) {
        Task t=tasks.get(ticket);
        if(t==null || !t.event.getSessionId().equals(id)) throw FortressException.missing();
        return t;
    }
    void cancel(String id,String ticket) { cancel(find(id,ticket),"CANCELLED"); }
    private void cancel(Task t,String reason) {
        synchronized(t) {
            if(t.committing || tasks.get(t.id)!=t) return;
            if(t.cancellation==null) t.cancellation=reason;
            if(t.worker==null && tasks.remove(t.id,t)) finish(t.event,reason);
        }
    }
    @Scheduled(fixedDelay=2000) public void expire() {
        long now=System.nanoTime();
        for(var t:tasks.values()) {
            long elapsed=(now-t.lastProgress)/1_000_000_000L;
            if(!t.session.connection().isOpen() || elapsed>=(t.worker==null ? 30 : idleSeconds)) cancel(t,"INTERRUPTED");
            synchronized(t) {
                if(t.cancellation!=null && t.worker!=null && elapsed>=5 && tasks.get(t.id)==t) t.worker.interrupt();
            }
        }
    }
    private void check(Task t,boolean force) {
        if(t.cancellation!=null) throw new FortressException(409,"传输已取消");
        long now=System.nanoTime();
        if(force || now-t.lastCheck>=2_000_000_000L) {
            t.session.validate().run();
            authorize(t.session,t.request);
            t.lastCheck=now;
        }
    }
    private void copy(Task t,InputStream input,OutputStream output,MessageDigest hash) throws IOException {
        byte[] buffer=new byte[128*1024];
        while(t.bytes<t.size) {
            int count=input.read(buffer,0,(int)Math.min(buffer.length,t.size-t.bytes));
            if(count<0) throw new EOFException();
            check(t,false);
            output.write(buffer,0,count);
            hash.update(buffer,0,count);
            t.bytes+=count;
            t.lastProgress=System.nanoTime();
        }
        if(input.read()!=-1) throw FortressException.invalid("传输期间文件大小已变更");
        output.flush();
    }
    private void commit(Task t) {
        check(t,true);
        synchronized(t) {
            if(t.cancellation!=null) throw new FortressException(409,"传输已取消");
            t.committing=true;
        }
    }
    void stream(String id,String ticket,InputStream upload,HttpServletResponse download) {
        var t=find(id,ticket);
        synchronized(t) {
            if(t.worker!=null || t.cancellation!=null || tasks.get(ticket)!=t || (upload!=null)!=(t.request.operation()==Action.UPLOAD))
                throw FortressException.denied();
            t.worker=Thread.currentThread();
        }
        String state="FAILED";
        try {
            check(t,true);
            String path=t.request.path();
            var hash=MessageDigest.getInstance("SHA-256");
            try(var files=t.session.connection().files()) {
                if(upload!=null) files.upload(path,t.request.overwrite(),out->copy(t,upload,out,hash),()->commit(t));
                else {
                    if(files.size(path)!=t.size) throw FortressException.invalid("文件大小已变更，请重新下载");
                    try(var in=files.download(path)) {
                        download.setContentType("application/octet-stream");
                        download.setHeader("Cache-Control","no-store");
                        download.setHeader("X-Content-Type-Options","nosniff");
                        download.setHeader("Content-Disposition",ContentDisposition.attachment()
                            .filename(path.substring(path.lastIndexOf('/')+1), StandardCharsets.UTF_8).build().toString());
                        download.setContentLengthLong(t.size);
                        copy(t,in,download.getOutputStream(),hash);
                        commit(t);
                    }
                }
            }
            t.event.setSha256(HexFormat.of().formatHex(hash.digest()));
            state="SUCCESS";
        } catch(Exception ex) {
            state=t.cancellation!=null ? t.cancellation : failure(ex);
            if(download!=null && download.isCommitted()) return; // Do not append a JSON error to a partial binary response.
            if(download!=null) download.reset();
            throw error(ex);
        } finally {
            synchronized(t) { tasks.remove(ticket,t); t.worker=null; }
            t.event.setTransferredBytes(t.bytes);
            finish(t.event,state);
        }
    }
}
