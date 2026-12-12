package com.panora.gate.fortress.service;

/** Messages are safe to return to clients; causes containing credentials are deliberately omitted. */
public final class FortressException extends RuntimeException {
    private final int status;
    public FortressException(int status, String message) { super(message); this.status = status; }
    public int status() { return status; }
    public static FortressException missing() { return new FortressException(404, "资源不存在"); }
    public static FortressException denied() { return new FortressException(403, "没有此连接目标或账号的使用授权"); }
    public static FortressException invalid(String message) { return new FortressException(400, message); }
}
