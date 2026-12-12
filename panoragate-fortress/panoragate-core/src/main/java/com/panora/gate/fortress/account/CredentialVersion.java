package com.panora.gate.fortress.account;
import com.panora.gate.fortress.domain.BusFortressAccount;
import java.util.*;
/** Ciphertext snapshot; never hashes a plain password for storage. */
public final class CredentialVersion {
 private CredentialVersion() { }
 public static String of(BusFortressAccount a) {
  try {var digest=java.security.MessageDigest.getInstance("SHA-256");
   for(String v:Arrays.asList(a.getSecretKey(),a.getPassword(),a.getParamJson())) {
    byte[] b=Objects.toString(v,"").getBytes(java.nio.charset.StandardCharsets.UTF_8);
    digest.update(java.nio.ByteBuffer.allocate(4).putInt(b.length).array());digest.update(b);
   }return HexFormat.of().formatHex(digest.digest());
  }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
 }
}
