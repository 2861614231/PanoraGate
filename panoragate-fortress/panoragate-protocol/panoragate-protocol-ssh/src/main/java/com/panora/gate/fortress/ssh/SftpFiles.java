package com.panora.gate.fortress.ssh;

import java.io.*;
import java.util.*;
import java.util.function.Predicate;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.SftpClient.*;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;
import org.apache.sshd.sftp.client.extensions.openssh.OpenSSHPosixRenameExtension;

/** Short-lived channel per operation. Never resolves remote paths via the gateway filesystem. */
public final class SftpFiles implements AutoCloseable {
    private final SftpClient client;
    SftpFiles(SftpClient client) { this.client = client; }
    public record Entry(String name, String type, long size, String permissions, long modified, String owner, String group) { }
    public static final class Conflict extends IOException { }
    public static final class UnsafePath extends IOException { }
    private static String parent(String name) { return name.substring(0, Math.max(1,name.lastIndexOf('/'))); }
    private static String child(String directory,String name) { return (directory.equals("/") ? "" : directory) + "/" + name; }

    // Check each ancestor, not just the last component. Strong isolation requires a server-side jail.
    private Attributes existing(String path) throws IOException {
        if (!path.startsWith("/") || path.contains("\\")) throw new UnsafePath();
        Attributes attrs = client.lstat("/");
        String prefix = "";
        if (!path.equals("/")) for (String segment : path.substring(1).split("/",-1)) {
            if (!attrs.isDirectory() || segment.isBlank() || segment.equals(".") || segment.equals("..")) throw new UnsafePath();
            prefix += "/" + segment;
            attrs = client.lstat(prefix);
            if (attrs.isSymbolicLink() || !(attrs.isDirectory() || attrs.isRegularFile())) throw new UnsafePath();
        }
        if (!path.equals(client.canonicalPath(path))) throw new UnsafePath();
        return attrs;
    }
    private void destination(String path,boolean replace) throws IOException {
        if (!existing(parent(path)).isDirectory()) throw new UnsafePath();
        try {
            var attr = client.lstat(path);
            if (!replace || !attr.isRegularFile() || attr.isSymbolicLink()) throw new Conflict();
        } catch (SftpException e) {
            if (e.getStatus()!=SftpConstants.SSH_FX_NO_SUCH_FILE) throw e;
        }
    }
    public List<Entry> list(String directory,Predicate<String> visible) throws IOException {
        if (!existing(directory).isDirectory()) throw new UnsafePath();
        var result = new ArrayList<Entry>();
        try (var handle = client.openDir(directory)) {
            List<DirEntry> batch;
            while ((batch=client.readDir(handle)) != null) {
                for (var entry : batch) {
                    var name = entry.getFilename();
                    if (name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\")
                            || name.startsWith(".panoragate-") || name.chars().anyMatch(Character::isISOControl)
                            || !visible.test(child(directory,name))) continue;
                    if(result.size() >= 10000) throw new IOException("Directory too large");
                    var a = entry.getAttributes();
                    String type = a.isDirectory() ? "DIRECTORY" : a.isRegularFile() ? "FILE" : "OTHER";
                    result.add(new Entry(name,type,a.getSize(),Integer.toOctalString(a.getPermissions() & 07777),
                            a.getModifyTime()==null ? 0 : a.getModifyTime().toMillis(),
                            Objects.toString(a.getOwner(),""+a.getUserId()),Objects.toString(a.getGroup(),""+a.getGroupId())));
                }
                if(batch.isEmpty()) break;
            }
        }
        return result;
    }
    public void mkdir(String path) throws IOException { destination(path,false); client.mkdir(path); }
    public void rename(String from,String to) throws IOException {
        existing(from); destination(to,false); client.rename(from,to);
    }
    public void delete(String path) throws IOException {
        if(existing(path).isDirectory()) client.rmdir(path); else client.remove(path);
    }
    public long size(String path) throws IOException {
        var a=existing(path);
        if (!a.isRegularFile()) throw new UnsafePath();
        return a.getSize();
    }
    public InputStream download(String name) throws IOException {
        if (!existing(name).isRegularFile()) throw new UnsafePath();
        return client.read(name);
    }
    @FunctionalInterface public interface Writer { void write(OutputStream stream) throws IOException; }
    public void upload(String path,boolean overwrite,Writer writer,Runnable beforeCommit) throws IOException {
        destination(path,overwrite);
        String temp = child(parent(path),".panoragate-"+UUID.randomUUID()+".part");
        boolean created=false;
        try {
            try (var out=client.write(temp,OpenMode.Write,OpenMode.Create,OpenMode.Exclusive)) {
                created=true;
                writer.write(out);
            }
            destination(path,overwrite);
            beforeCommit.run();
            if (!overwrite) client.rename(temp,path);
            else {
                var extension=client.getExtension(OpenSSHPosixRenameExtension.class);
                if (extension!=null && extension.isSupported()) extension.posixRename(temp,path);
                else if (client.getVersion()>=5) client.rename(temp,path,CopyMode.Atomic,CopyMode.Overwrite);
                else throw new IOException("Atomic replacement unavailable");
            }
            created=false;
        } finally {
            if(created) try { client.remove(temp); } catch(IOException ignored) { /* peer may be offline */ }
        }
    }
    @Override public void close() throws IOException { client.close(); }
}
