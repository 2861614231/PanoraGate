package com.panora.gate.fortress.ssh;

import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.util.*;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeHostKeyTest {
    Path directory;
    @BeforeEach void setup() throws Exception {Files.createDirectories(Path.of("target","test-native"));directory=Files.createTempDirectory(Path.of("target","test-native"),"key-");}
    static Path create(Path file) throws Exception {
        var generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp256r1"));var key=generator.generateKeyPair();
        try(var stream=Files.newOutputStream(file,StandardOpenOption.CREATE_NEW)) {OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(key,"synthetic-test",null,stream);}
        protect(file);return file;
    }
    static void protect(Path file) throws Exception {
        var posix=Files.getFileAttributeView(file,PosixFileAttributeView.class);
        if(posix!=null)posix.setPermissions(PosixFilePermissions.fromString("rw-------"));
        else {
            var acl=Files.getFileAttributeView(file,AclFileAttributeView.class);var owner=acl.getOwner();
            acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner).setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
        }
    }
    @Test void existingOpenSshKeyHasStableFingerprintAcrossLoadsAndIsNeverModified() throws Exception {
        var file=create(directory.resolve("key"));byte[] original=Files.readAllBytes(file);
        String fingerprint=KeyUtils.getFingerPrint(NativeHostKey.load(file).getPublic());
        assertEquals(fingerprint,KeyUtils.getFingerPrint(NativeHostKey.load(file).getPublic()));assertArrayEquals(original,Files.readAllBytes(file));
    }
    @Test void missingOrCorruptKeyFailsWithoutCreatingOrReplacingFiles() throws Exception {
        var missing=directory.resolve("missing");assertThrows(Exception.class,()->NativeHostKey.load(missing));assertFalse(Files.exists(missing));
        var broken=directory.resolve("broken");Files.writeString(broken,"broken synthetic key");protect(broken);
        assertThrows(Exception.class,()->NativeHostKey.load(broken));assertEquals("broken synthetic key",Files.readString(broken));
    }
    @Test void keyReadableByOtherUsersIsRejected() throws Exception {
        var file=create(directory.resolve("readable"));var posix=Files.getFileAttributeView(file,PosixFileAttributeView.class);
        if(posix!=null)posix.setPermissions(PosixFilePermissions.fromString("rw-r--r--"));
        else {
            var acl=Files.getFileAttributeView(file,AclFileAttributeView.class);var entries=new ArrayList<>(acl.getAcl());
            var everyone=file.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("Everyone");
            entries.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(everyone).setPermissions(AclEntryPermission.READ_DATA).build());acl.setAcl(entries);
        }
        assertThrows(Exception.class,()->NativeHostKey.load(file));
        protect(file);
        if(posix!=null)posix.setPermissions(PosixFilePermissions.fromString("rw--w----"));
        else {
            var acl=Files.getFileAttributeView(file,AclFileAttributeView.class);var entries=new ArrayList<>(acl.getAcl());
            var everyone=file.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("Everyone");
            entries.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(everyone).setPermissions(AclEntryPermission.WRITE_DATA).build());acl.setAcl(entries);
        }
        assertThrows(Exception.class,()->NativeHostKey.load(file));
    }
}
