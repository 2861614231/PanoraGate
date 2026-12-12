package com.panora.gate.fortress.ssh;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.KeyPair;
import java.util.*;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.keyprovider.FileKeyPairProvider;

/** Loads exactly one existing OpenSSH private key; never creates or replaces an identity. */
public final class NativeHostKey {
    private NativeHostKey() { }
    public static KeyPair load(Path configured) throws Exception {
        Path file=configured.toAbsolutePath().normalize();
        for(Path probe=file;probe!=null;probe=probe.getParent()) {
            var attrs=Files.readAttributes(probe,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(attrs.isSymbolicLink() || attrs.isOther())throw new IOException("Linked native SSH host-key path rejected");
        }
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || Files.size(file)>65536)throw new IOException("Native SSH host key unavailable");
        requirePrivatePermissions(file);
        var iterator=new FileKeyPairProvider(file).loadKeys(null).iterator();
        if(!iterator.hasNext())throw new IOException("Native SSH host key cannot be loaded");
        var key=iterator.next();if(iterator.hasNext() || key.getPrivate()==null)throw new IOException("Exactly one native SSH host key is required");
        int bits=KeyUtils.getKeySize(key.getPublic());
        if(!("EC".equals(key.getPublic().getAlgorithm()) && bits>=256 || "RSA".equals(key.getPublic().getAlgorithm()) && bits>=3072))
            throw new IOException("Native SSH host key must be ECDSA >=256 bits or RSA >=3072 bits");
        return key;
    }
    private static void requirePrivatePermissions(Path file) throws IOException {
        var posix=Files.getFileAttributeView(file,PosixFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(posix!=null) {
            for(var permission:posix.readAttributes().permissions())
                if(permission.name().startsWith("GROUP_") || permission.name().startsWith("OTHERS_"))throw new IOException("Native SSH host key must be owner-only (0600)");
            return;
        }
        var acl=Files.getFileAttributeView(file,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(acl==null)throw new IOException("Native SSH host-key permissions cannot be verified");
        var allowed=new HashSet<UserPrincipal>();allowed.add(acl.getOwner());
        var lookup=file.getFileSystem().getUserPrincipalLookupService();
        for(String principal:List.of("NT AUTHORITY\\SYSTEM","BUILTIN\\Administrators")) {
            try {allowed.add(lookup.lookupPrincipalByName(principal));}catch(UserPrincipalNotFoundException ignored) { }
        }
        for(var entry:acl.getAcl()) {
            var sensitive=EnumSet.of(AclEntryPermission.READ_DATA,AclEntryPermission.WRITE_DATA,AclEntryPermission.APPEND_DATA,
                AclEntryPermission.WRITE_ACL,AclEntryPermission.WRITE_OWNER,AclEntryPermission.DELETE);
            if(entry.type()==AclEntryType.ALLOW && !Collections.disjoint(entry.permissions(),sensitive) && !allowed.contains(entry.principal()))
                throw new IOException("Native SSH host-key ACL grants read or modification access beyond owner, SYSTEM and Administrators");
        }
    }
}
