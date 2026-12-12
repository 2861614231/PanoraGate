package com.panora.gate.fortress.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

public final class ApprovalWindow {
    public static final String ANY_ACCOUNT = "*";
    public static String targetVersion(com.panora.gate.fortress.vo.AuthorizedConnectionTarget target) {
        String value=target.getProtocol()+"|"+target.getIpAddress()+"|"+target.getPort();
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch(java.security.NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
    public record Value(String usageMode, Instant start, Instant end) { }
    private ApprovalWindow() { }
    public static Value resolve(String usageMode, Instant start, Instant end, Instant now) {
        if (usageMode == null && start == null && end == null) return new Value("once", null, null);
        String mode = usageMode == null ? "once" : usageMode.trim().toLowerCase(Locale.ROOT);
        if (!mode.equals("once") && !mode.equals("window")) throw FortressException.invalid("使用方式必须是单次审批或时间段审批");
        if (start == null || end == null || !end.isAfter(start) || !end.isAfter(now)) throw FortressException.invalid("请选择有效的授权起止时间");
        if (start.isBefore(now.minus(Duration.ofMinutes(5)))) throw FortressException.invalid("使用时间段不能早于当前时间 5 分钟");
        if (Duration.between(start, end).compareTo(Duration.ofDays(7)) > 0) throw FortressException.invalid("使用时间段不能超过 7 天");
        return new Value(mode, start, end);
    }
    public static boolean usable(Instant start, Instant end, Instant expiresAt, Instant now) {
        if (start == null && end == null) return expiresAt != null && now.isBefore(expiresAt);
        return start != null && end != null && !now.isBefore(start) && now.isBefore(end);
    }
    public static FortressException cancellationConflict(String status, boolean cancelled, Instant expiresAt, Instant end, Instant now) {
        if (cancelled) return new FortressException(409, "这条申请已撤销，无需重复操作");
        if (!"PENDING".equals(status)) return new FortressException(409, "这条申请已处理，不能撤销");
        if (!now.isBefore(expiresAt) || end != null && !now.isBefore(end))
            return new FortressException(409, "这条申请已超时，无需撤销；如需连接，请重新申请");
        return new FortressException(409, "申请状态已变化，请刷新后重试");
    }
}
