package com.panora.gate.web.fortress.desktop;

import com.panora.gate.fortress.desktop.DesktopAuditService;
import com.panora.gate.fortress.protocol.rdp.RdpProperties;
import com.panora.gate.fortress.service.FortressException;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Only the private drive subdirectory is mapped. Partial uploads stay outside the remote namespace. */
final class RdpExchange implements AutoCloseable {
    record Entry(String name,long size,long modified) { }
    @FunctionalInterface interface Response { OutputStream open(Entry entry) throws IOException; }
    private final String session;
    private final RdpProperties config;
    private final DesktopAuditService audit;
    private final Path workspace,drive;
    private final AtomicBoolean transferring=new AtomicBoolean();
    private volatile boolean closed;

    RdpExchange(String session,RdpProperties config,DesktopAuditService audit) throws IOException {
        this.session=session; this.config=config; this.audit=audit;
        Path base=Path.of(config.getFileTransferDirectory()).toAbsolutePath().normalize();
        Files.createDirectories(base);
        if(!base.equals(base.toRealPath()) || !Files.isDirectory(base,NOFOLLOW_LINKS)
                || !config.getFileTransferDriveName().matches("[A-Za-z0-9_-]{1,16}"))
            throw FortressException.invalid("请检查 RDP 交换盘目录或盘符名称");
        workspace=Files.createTempDirectory(base,"pg-rdp-");
        try { drive=Files.createDirectory(workspace.resolve("drive")); }
        catch(IOException ex) { Files.deleteIfExists(workspace); throw ex; }
    }
    String directory() { return drive.toString(); }
    private void requireOpen() {
        if(closed || !Files.isDirectory(drive,NOFOLLOW_LINKS)) throw FortressException.denied();
    }
    private Path file(String name) {
        requireOpen();
        if(name==null || name.isBlank() || name.length()>200 || name.endsWith(".") || name.endsWith(" ")
                || name.chars().anyMatch(c->Character.isISOControl(c) || "/\\:*?\"<>|".indexOf(c)>=0)
                || name.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?"))
            throw FortressException.invalid("仅支持交换盘根目录下的普通文件");
        String ext=name.contains(".") ? name.substring(name.lastIndexOf('.')+1) : "";
        if(config.getFileTransferDeniedExtensions().stream().anyMatch(ext::equalsIgnoreCase)
                || !config.getFileTransferAllowedExtensions().isEmpty() && config.getFileTransferAllowedExtensions().stream().noneMatch(ext::equalsIgnoreCase))
            throw new FortressException(403,"该文件类型未获允许");
        return drive.resolve(name);
    }
    private BasicFileAttributes regular(Path path) throws IOException {
        var attrs=Files.readAttributes(path,BasicFileAttributes.class,NOFOLLOW_LINKS);
        if(!attrs.isRegularFile() || attrs.isSymbolicLink()) throw FortressException.denied();
        if(path.getFileSystem().supportedFileAttributeViews().contains("unix") &&
                ((Number)Files.getAttribute(path,"unix:nlink",NOFOLLOW_LINKS)).intValue()!=1)throw FortressException.denied();
        return attrs;
    }
    void checkQuota() throws IOException { checkQuota(0,0); }
    private void checkQuota(int extraFiles,long extraBytes) throws IOException {
        requireOpen();
        long remaining=config.getFileTransferMaxSessionBytes()-extraBytes;
        int count=config.getFileTransferMaxFiles()-extraFiles;
        if(remaining<0 || count<0) throw tooLarge();
        // Never follow a symlink; stop early even if the remote created a large tree.
        try(var tree=Files.walk(drive)) {
            var paths=tree.iterator();
            while(paths.hasNext()) {
                Path path=paths.next(); if(path.equals(drive)) continue;
                if(--count<0) throw tooLarge();
                var attr=Files.readAttributes(path,BasicFileAttributes.class,NOFOLLOW_LINKS);
                if(attr.isDirectory()) continue;
                if(!attr.isRegularFile()) throw FortressException.denied();
                if(attr.size()>config.getFileTransferMaxFileBytes() || (remaining-=attr.size())<0)throw tooLarge();
            }
        } catch(NoSuchFileException e) {
            // A remote move can race enumeration. The next sweep rechecks the complete directory.
            requireOpen();
        } catch(UncheckedIOException e) {
            if(!(e.getCause() instanceof NoSuchFileException))throw e;
            requireOpen();
        }
    }
    List<Entry> list() throws IOException {
        if(!config.isFileTransferDownloadEnabled()) throw FortressException.denied();
        checkQuota();
        var entries=new ArrayList<Entry>();
        try(var stream=Files.newDirectoryStream(drive)) {
            for(Path p:stream) {
                String name=p.getFileName().toString();
                try {
                    var attr=regular(file(name));
                    entries.add(new Entry(name,attr.size(),attr.lastModifiedTime().toMillis()));
                } catch(FortressException | NoSuchFileException ignored) { /* unsupported or no longer present */ }
                if(entries.size()>config.getFileTransferMaxFiles())throw tooLarge();
            }
        }
        entries.sort(Comparator.comparing(Entry::name));
        return entries;
    }
    void upload(String name,long size,InputStream input,Runnable validate) throws IOException {
        if(!config.isFileTransferUploadEnabled()) throw FortressException.denied();
        transfer(name,size,input,null,validate);
    }
    void download(String name,Response response,Runnable validate) throws IOException {
        if(!config.isFileTransferDownloadEnabled()) throw FortressException.denied();
        transfer(name,0,null,response,validate);
    }
    private static FortressException tooLarge() {return new FortressException(413,"超出交换盘文件大小、数量或总容量限制");}
    private void transfer(String name,long length,InputStream input,Response response,Runnable validate) throws IOException {
        Path path=file(name);
        if(!transferring.compareAndSet(false,true)) throw new FortressException(429,"当前交换盘已有传输任务");
        String operation=(input!=null ? "FILE_UPLOAD " : "FILE_DOWNLOAD ")+name;
        long bytes=0, attempt=0; boolean complete=false;
        try {
            validate.run();
            attempt=audit.attempt(session,"rdp",operation);
            if(attempt<=0)throw new FortressException(503,"无法记录交换盘审计");
            if(input!=null) {
                if(length<0 || length>config.getFileTransferMaxFileBytes())throw tooLarge();
                checkQuota(1,length);
                Path stage=Files.createTempFile(workspace,"upload-",".part");
                try {
                    try(var out=Files.newOutputStream(stage,StandardOpenOption.WRITE,NOFOLLOW_LINKS)) {
                        bytes=copy(input,out,length,validate);
                    }
                    validate.run(); checkQuota(1,length);
                    Files.move(stage,path); // No replacement of remote files.
                } finally { Files.deleteIfExists(stage); }
            } else {
                checkQuota();
                var attr=regular(path);
                if(attr.size()>config.getFileTransferMaxFileBytes())throw tooLarge();
                try(var in=Files.newInputStream(path,NOFOLLOW_LINKS)) {
                    var out=response.open(new Entry(name,attr.size(),attr.lastModifiedTime().toMillis()));
                    bytes=copy(in,out,attr.size(),validate);
                }
            }
            complete=true;
        } catch(FileAlreadyExistsException ex) {throw new FortressException(409,"交换盘已有同名文件，请先移走或重命名");}
        catch(NoSuchFileException ex) {throw FortressException.missing();}
        finally {
            transferring.set(false);
            if(attempt>0)audit.result(session,"rdp",operation,attempt,complete ? "SUCCEEDED" : "FAILED",complete ? "bytes="+bytes : "传输未完成",false);
        }
    }
    private long copy(InputStream in,OutputStream out,long size,Runnable validate) throws IOException {
        byte[] buffer=new byte[64*1024]; long sent=0,next=System.nanoTime()+2_000_000_000L;
        while(sent<size) {
            int n=in.read(buffer,0,(int)Math.min(buffer.length,size-sent));
            if(n<0)throw new EOFException();
            if(closed)throw FortressException.denied();
            if(System.nanoTime()>=next) { validate.run();next=System.nanoTime()+2_000_000_000L; }
            out.write(buffer,0,n);sent+=n;
        }
        if(in.read()!=-1)throw FortressException.invalid("传输过程中文件大小已变更");
        out.flush();return sent;
    }
    @Override public void close() {
        closed=true;
        if(!Files.exists(workspace,NOFOLLOW_LINKS))return;
        try {
            Files.walkFileTree(workspace,new SimpleFileVisitor<>() {
                @Override public FileVisitResult visitFile(Path p,BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(p);return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path p,IOException error) throws IOException {
                    if(error!=null)throw error;
                    Files.deleteIfExists(p);return FileVisitResult.CONTINUE;
                }
            });
        } catch(IOException ex) {throw new UncheckedIOException(ex);}
    }
}
