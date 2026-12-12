package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.spi.CommandRuleChecker;
import com.panora.gate.fortress.spi.CommandRuleDecision;
import com.panora.gate.fortress.spi.AuditEventOutcome;
import com.panora.gate.fortress.spi.AuditPersistenceException;
import com.panora.gate.fortress.spi.AuditReceipt;
import com.panora.gate.fortress.spi.AuditCommandSource;
import com.panora.gate.fortress.spi.AuditContentType;
import com.panora.gate.fortress.spi.AuditMetadata;
import com.panora.gate.fortress.spi.SessionRecorder;
import com.panora.gate.fortress.spi.ProtocolAuditSink;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * SSH 精确命令审计处理器。
 * <p>VT 是默认的观察/权威路径：它从屏幕和光标推导命令边界，不依赖目标 shell。
 * bash DEBUG trap + PS1 标记保留为 {@code off} 回滚路径与 {@code shadow} 对比增强，
 * authoritative 不注入也不消费这些标记；交互名单仍用于确认 TUI 启动，再由备用屏事件跟踪生命周期。
 * Web 终端与原生 SSH 入口共用同一套逻辑。
 * <p>命令拦截（第一层：入口行级；第二层：执行级熔断）：
 * <ul>
 *   <li>入口行级：黑白名单拦截用户输入行；交互程序按命令名名单放行（名单启动行 +
 *       输出序列双确认才进入交互模式，伪造转义序列无法再关闭拦截）</li>
 *   <li>执行级熔断：DEBUG trap 上报的 $BASH_COMMAND 实时过黑名单裁决，命中即断会话止损；
 *       钩子被清除（心跳丢失）同样断会话（fail-closed）</li>
 * </ul>
 */
@Slf4j
public class SshCommandAuditor {

    private volatile com.panora.gate.fortress.ssh.vt.TerminalAuditBridge terminalBridge;
    private volatile boolean terminalAuthoritative;
    private volatile boolean deviceCli;
    private final Object initializationLock = new Object();
    private volatile Consumer<String> initializationOutput;
    private boolean waitingForPrompt;
    private com.panora.gate.fortress.ssh.vt.VtEmulator startupScreen;
    private int terminalColumns = 120;
    private int terminalRows = 30;
    private final java.util.ArrayDeque<String> shadowVt = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<String> shadowLegacy = new java.util.ArrayDeque<>();
    private long shadowCompared, shadowMatched;

    public synchronized ShadowReport shadowReport() {
        return new ShadowReport(shadowCompared, shadowMatched, shadowVt.size(), shadowLegacy.size());
    }

    public record ShadowReport(long compared, long matched, int vtUnpaired, int legacyUnpaired) { }

    public void enableTerminalEmulation(com.panora.gate.fortress.ssh.vt.TerminalEmulationMode mode,
                                       OutputStream output, int columns, int rows) {
        terminalColumns = columns;
        terminalRows = rows;
        if (mode == com.panora.gate.fortress.ssh.vt.TerminalEmulationMode.OFF) return;
        terminalAuthoritative = mode == com.panora.gate.fortress.ssh.vt.TerminalEmulationMode.AUTHORITATIVE;
        var vt = new com.panora.gate.fortress.ssh.vt.VtEmulator(columns, rows,
                new com.panora.gate.fortress.ssh.vt.ChannelTerminalOutput(output, terminalAuthoritative));
        terminalBridge = new com.panora.gate.fortress.ssh.vt.TerminalAuditBridge(vt, event -> {
            if (!terminalAuthoritative) return;
            if (commandId != null) {
                for (var part : event.outputs()) {
                    auditService.auditCommandWithOffset(userId, sessionId, "SSH-OUT", event.command(), part.text(),
                            currentRecordingOffset(), commandId, new AuditMetadata(AuditCommandSource.TERMINAL_ECHO,
                                    part.type(), event.truncated()));
                }
                auditService.auditResultWithOffset(commandId, userId, sessionId, "SSH-OUT", event.command(),
                        AuditEventOutcome.UNKNOWN, "", currentRecordingOffset(),
                        new AuditMetadata(AuditCommandSource.TERMINAL_ECHO, AuditContentType.NONE, event.truncated()));
                commandId = null;
            }
        });
        if (terminalAuthoritative) isInitializing = false;
    }

    public boolean isTerminalAuthoritative() { return terminalAuthoritative; }

    public boolean isDeviceCli() { return deviceCli; }

    public boolean isReadyForInput() {
        synchronized (initializationLock) { return !isInitializing; }
    }

    /** Also permits the backend timer to report/recover initialization without more device output. */
    public void setInitializationOutput(Consumer<String> output) { initializationOutput = output; }

    public com.panora.gate.fortress.ssh.vt.TerminalAuditBridge terminalBridge() { return terminalBridge; }

    public void resizeTerminal(int columns, int rows) {
        if (terminalBridge != null) terminalBridge.resize(columns, rows);
    }

    /** Passive input observation never waits for echo or changes a legacy verdict. */
    public void observeForwardedInput(char ch) {
        if (terminalBridge == null || terminalAuthoritative) return;
        try {
            if (ch == '\r' || ch == '\n') {
                terminalBridge.observeSubmission(line -> compareShadow(line, true));
            }
            terminalBridge.input(ch);
        } catch (RuntimeException e) {
            log.warn("VT shadow input observation unavailable: sessionId={}", sessionId);
        }
    }

    private synchronized void compareShadow(String command, boolean vt) {
        String digest;
        try {
            byte[] bytes = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(command.getBytes(StandardCharsets.UTF_8));
            digest = java.util.HexFormat.of().formatHex(bytes);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        var queue = vt ? shadowVt : shadowLegacy;
        if (queue.size() == 128) queue.removeFirst();
        queue.addLast(digest);
        while (!shadowVt.isEmpty() && !shadowLegacy.isEmpty()) {
            String observed = shadowVt.removeFirst(), legacy = shadowLegacy.removeFirst();
            shadowCompared++;
            if (observed.equals(legacy)) shadowMatched++;
            else log.info("VT shadow difference: sessionId={}, vtHash={}, legacyHash={}",
                    sessionId, observed, legacy);
        }
    }

    public static final String AUDIT_TOKEN = "[AUDIT_EOF_9527]";
    // 注意：真实标记是 [AUDIT_CMD_9527:<命令>]，结尾的 ] 在命令内容之后，
    // 因此这里只能匹配前缀 "[AUDIT_CMD_9527:"，不能带结尾 ]，否则 indexOf 永远匹配不到。
    public static final String AUDIT_CMD_TOKEN = "[AUDIT_CMD_9527:";

    private static final long INIT_MIN_WAIT_MS = 30000;    // 有输出但无标记时至少等待 30 秒
    private static final long INIT_IDLE_TIMEOUT_MS = 20000; // 有输出后连续 20 秒无数据才放行
    private static final long INIT_MAX_WAIT_MS = 60000;    // 最长等待 60 秒，避免非 bash 环境无限黑屏
    private static final String INIT_DONE_TOKEN = "INIT_DONE_9527";
    private static final String HIJACK_ECHO_CMD = "echo \"INIT_\"\"DONE_9527\"";
    private static final int MAX_MARKER_PREFIX = 17; // "[AUDIT_CMD_9527:" 的长度，跨块保留窗口上限

    /** 旧钩子回滚/对比路径的交互程序名单；authoritative 由备用屏事件替代。 */
    private static final Set<String> INTERACTIVE_PROGRAMS = Set.of(
            "vim", "vi", "top", "htop", "less", "more", "man", "nano", "pico", "mcedit",
            "ranger", "screen", "tmux");
    /** 名单启动行放行后，输出序列确认进入交互模式的窗口（毫秒）；防止伪造序列冒充交互模式 */
    private static final long INTERACTIVE_CONFIRM_WINDOW_MS = 10000;
    /** 交互模式无活动超时（毫秒）：程序异常退出（kill -9 等）未发退出序列时强制复位 */
    private static final long INTERACTIVE_IDLE_RESET_MS = 30 * 60 * 1000L;
    /** 执行级心跳超时（毫秒）：回车执行命令后 N 秒未收到 DEBUG trap 上报 → 判定钩子丢失 → 断会话 */
    private static final long TRAP_HEARTBEAT_TIMEOUT_MS = 10000;

    /**
     * 嵌套会话/子 shell 命令（trap 天然失效的环境，需降级而非断连）：
     * ssh/telnet/rlogin/nc/socat/mosh 跳转、su/sudo -i、交互子 shell、docker/kubectl exec、script 等。
     * 命中后心跳熔断降级为输入行审计（SSH-CLI 仍记录），回到原 bash 后自动恢复。
     */
    private static final Pattern NESTED_SHELL_CMD = Pattern.compile(
            "^(?:sudo\\s+)?(?:(?:ssh|telnet|rlogin|nc|ncat|socat|mosh|su|bash|sh|zsh|fish|csh|ksh|script)\\b"
                    + "|(?:docker|podman|crictl|kubectl)\\s+exec\\b)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern ANSI_PATTERN = Pattern.compile(
            "\\x1B\\[[0-?]*[ -/]*[@-~]|\\x1B\\][0-9]+;.*?(?:\\x07|\\x1B\\\\)");

    /**
     * 审计组件自身语句的识别模式（用于剔除自上报假记录）。
     *
     * <p>为什么需要：退出码采集靠 PROMPT_COMMAND（内容形如
     * {@code __LS_RC=$?; __LS_GO=1}），而 DEBUG trap 会把这条赋值也当成一条
     * "待执行的简单命令"上报。结果是审计里出现 {@code cmd="__LS_RC=$?"} 的假记录，
     * 每次会话都会刷出若干条（实测）。
     *
     * <p>只匹配我们自己的初始化/钩子语句，不匹配用户命令 —— 用户不会以
     * {@code __LS_RC=} 或 {@code __LS_GO=} 作为命令开头。
     */
    private static final Pattern SELF_REPORT_PATTERN = Pattern.compile(
            "^\\s*(__LS_RC|__LS_GO|__ls_|unset PROMPT_COMMAND|export PS1=|trap )");

    private final ProtocolAuditSink auditService;
    private final SessionRecorder recordingManager;
    private final String sessionId;
    private final Long userId;
    /** 命令黑白名单执行端（SSH 通道行级拦截 + 执行级熔断裁决） */
    private final CommandRuleChecker commandRuleChecker;

    private volatile boolean interactiveMode = false;
    /** ESC 序列聚合缓冲（方向键等，防止 [A 等残留污染输入行审计；跨 submit 帧保留） */
    private final StringBuilder submitEscBuf = new StringBuilder();
    /** 交互程序名单启动行最近放行时间（双确认：名单行放行后窗口内收到输出序列才进入交互模式） */
    private volatile long lastInteractiveLaunchTime = 0;
    /** 交互模式最近活动时间（无活动超时强制复位，防 kill -9 未发退出序列导致永久放行） */
    private volatile long lastInteractiveActivity = System.currentTimeMillis();
    /** 执行级熔断回调（由宿主注入：断会话 + 终端提示） */
    private volatile Consumer<String> execBlockHandler;
    /** 心跳探针发送器（由宿主注入：向通道写入空命令 ":"，语法错误等无上报场景下确认钩子仍在） */
    private volatile Runnable heartbeatProbe;
    /** 回车放行后期待 DEBUG trap 上报的时间戳；0 = 无期待 */
    private volatile long expectReportTime = 0;
    private volatile boolean awaitingBashPrompt;
    /** 本次期待已发过探针（避免重复探测） */
    private volatile boolean probeSent = false;
    /** DEBUG trap 不可用（非 bash 环境/初始化超时）：跳过心跳熔断，避免误断 */
    private volatile boolean trapUnavailable = false;
    /** 嵌套会话/子 shell 模式（跳转后 trap 天然失效）：停用心跳熔断，降级为输入行审计 */
    private volatile boolean nestedSession = false;
    /** 最近一次 trap 上报的命令（心跳丢失时判断是否跳转类命令，区分"嵌套会话"与"钩子被删"） */
    private volatile String lastReportedCommand = "";
    private final StringBuilder interactiveBuf = new StringBuilder();
    private final StringBuilder pendingCommand = new StringBuilder();
    private boolean pendingReportBound;
    private int pendingSubmissions;
    private final StringBuilder outputBuffer = new StringBuilder();
    private final StringBuilder windowBuffer = new StringBuilder();
    private final StringBuilder initBuffer = new StringBuilder();
    private final StringBuilder displayBuffer = new StringBuilder();
    private volatile Long commandId = null;
    /** 最近一次提示符上报的退出码；null = 当前命令尚未拿到退出码（非 bash / 钩子不可用 / 会话关闭） */
    private Long lastExitCode = null;
    /** 当前命令是否已写过结果行：保证一个 command_id 只有一条结果事件 */
    private boolean resultWritten = false;

    /** shell 探测是否已完成 */
    private volatile boolean shellProbed = false;
    /** 目标登录 shell 是否为 bash（决定是否注入钩子） */
    private volatile boolean shellIsBash = false;
    /** 探测是否在途（用于初始化隔离阶段识别探测回显） */
    private volatile boolean shellProbePending = false;
    /** 探测标记之前的登录横幅（Last login / motd），作为初始化审计记录的内容 */
    private String shellProbeBanner = null;
    /** 注入用的输出流：探测是异步的，结果回来后需要拿它写钩子 */
    private volatile OutputStream deferredOutput = null;

    /**
     * 当前会话录像的写入偏移（毫秒），用于把审计记录锚定到回放时间轴。
     *
     * <p>录像偏移不可用即失败，不能在录像已停止时继续释放命令。
     */
    private long currentRecordingOffset() {
        if (recordingManager == null) throw new AuditPersistenceException("SSH recording context missing");
        try {
            return recordingManager.getLastFrameDelay(sessionId);
        } catch (RuntimeException e) {
            throw new AuditPersistenceException("SSH recording offset unavailable");
        }
    }

    /**
     * 兜底：从缓冲里截取探测标记之前的内容当登录横幅。
     *
     * <p>正常路径下 {@link #shellProbeBanner} 已在探测成功时保存；本方法只用于探测结果
     * 始终没解析出来的异常场景，避免把钩子注入的回显当成初始化记录写进审计。
     */
    private String bannerBeforeProbe(String buffer) {
        int begin = buffer.indexOf(SHELL_PROBE_BEGIN);
        int cut = begin >= 0 ? begin : buffer.length();
        return buffer.substring(0, cut).replace("\u001b", "");
    }


    /**
     * shell 探测标记：<b>必须是纯可打印字符</b>。
     *
     * <p>踩过的坑：最初用 {@code \u001f} 当哨兵，结果注入语句在交互式 bash 里被 readline
     * 当成控制键处理，整行被搅乱（引号不配对），bash 卡在续行提示符 {@code > }，
     * 探测永远等不到结果，会话对用户呈现为"连上没反应"。
     */
    static final String SHELL_PROBE_BEGIN = "LSPRB";
    static final String SHELL_PROBE_END = "LSPRE";

    /** 会话是否为 bash（供外部查询当前审计能力等级） */
    public boolean isShellBash() {
        return shellIsBash;
    }

    /** shell 探测是否已完成（未完成时不要断言审计是否可用） */
    public boolean isShellProbed() {
        return shellProbed;
    }

    private long lastFlushTime = System.currentTimeMillis();
    private final ReentrantLock flushLock = new ReentrantLock();

    private volatile boolean isInitializing = true;
    private volatile long initStartTime = System.currentTimeMillis();
    private volatile long lastInitDataTime = System.currentTimeMillis();
    private volatile boolean initReceivedData = false;

    public SshCommandAuditor(String sessionId, Long userId,
                             ProtocolAuditSink auditService,
                             SessionRecorder recordingManager,
                             CommandRuleChecker commandRuleChecker) {
        this.sessionId = sessionId;
        this.userId = userId;
        this.auditService = auditService;
        this.recordingManager = recordingManager;
        this.commandRuleChecker = commandRuleChecker;
    }

    /**
     * 当前是否处于交互程序模式（vim/top/less 等，由输出转义序列确认）。
     * 仅用于审计分类（交互内容合并记录）与输入行切分；【不再直接驱动拦截开关】——
     * 拦截放行只认命令名名单（{@link #isInteractiveProgramLine}），伪造转义序列无法关闭拦截。
     */
    public boolean isInteractiveMode() {
        if (terminalAuthoritative) return terminalBridge.interactive();
        return interactiveMode;
    }

    /**
     * 命令行检查（SSH 通道行级拦截）：空行放行；
     * 命中黑白名单返回阻断；命中命令审批规则返回挂起（等待审批）。
     */
    public LineVerdict checkCommandLine(String cmd) {
        if (terminalAuthoritative) {
            if (com.panora.gate.fortress.ssh.vt.TerminalAuditBridge.HIDDEN_INPUT.equals(cmd)) return LineVerdict.ALLOW;
            if (cmd == null) return LineVerdict.deny("无法从终端屏幕确认命令行");
            if (cmd.isBlank() || terminalBridge.interactive() || commandRuleChecker == null) return LineVerdict.ALLOW;
            CommandRuleDecision decision = commandRuleChecker.check(userId, "ssh", cmd);
            if (decision.isApprovalRequired()) return LineVerdict.approval(decision.getMessage(), decision.getRuleContent());
            return decision.isAllowed() ? LineVerdict.ALLOW : LineVerdict.deny(decision.getMessage());
        }
        if (cmd == null) {
            if (commandRuleChecker == null) return LineVerdict.ALLOW;
            CommandRuleDecision decision = commandRuleChecker.checkUnconfirmed(userId, "ssh");
            return decision.isAllowed() ? LineVerdict.ALLOW : LineVerdict.deny(decision.getMessage());
        }
        if (commandRuleChecker == null || cmd.trim().isEmpty()) {
            return LineVerdict.ALLOW;
        }
        String trimmed = cmd.trim();
        // 已确认进入交互模式（名单启动行放行 + 输出序列双确认）：程序内操作无法逐条检查，放行
        // （伪造转义序列无法进入该状态，拦截开关未被通道伪造；无活动超时自动复位）
        if (interactiveMode) {
            return LineVerdict.ALLOW;
        }
        CommandRuleDecision decision = commandRuleChecker.check(userId, "ssh", trimmed);
        if (decision.isApprovalRequired()) {
            return LineVerdict.approval(decision.getMessage(), decision.getRuleContent());
        }
        return decision.isAllowed() ? LineVerdict.ALLOW : LineVerdict.deny(decision.getMessage());
    }

    /** 行级检查结果：放行 / 阻断 / 挂起审批 */
    public static final class LineVerdict {
        public static final LineVerdict ALLOW = new LineVerdict(false, false, null, null);

        public final boolean approval;
        public final boolean denied;
        public final String message;
        public final String ruleContent;

        private LineVerdict(boolean approval, boolean denied, String message, String ruleContent) {
            this.approval = approval;
            this.denied = denied;
            this.message = message;
            this.ruleContent = ruleContent;
        }

        public static LineVerdict deny(String message) {
            return new LineVerdict(false, true, message, null);
        }

        public static LineVerdict approval(String message, String ruleContent) {
            return new LineVerdict(true, false, message, ruleContent);
        }
    }

    /** 整行命令是否为交互程序名单内的启动行（首命令匹配，容忍 sudo/env/command 前缀与路径） */
    public static boolean isInteractiveProgramLine(String cmd) {
        if (cmd == null || cmd.isEmpty()) {
            return false;
        }
        String[] tokens = cmd.trim().split("\\s+");
        if (tokens.length == 0) {
            return false;
        }
        int idx = 0;
        while (idx < tokens.length && (tokens[idx].equals("sudo") || tokens[idx].equals("env")
                || tokens[idx].equals("command"))) {
            idx++;
        }
        if (idx >= tokens.length) {
            return false;
        }
        String program = tokens[idx];
        int slash = program.lastIndexOf('/');
        if (slash >= 0) {
            program = program.substring(slash + 1);
        }
        return INTERACTIVE_PROGRAMS.contains(program);
    }

    /**
     * 输出流序列确认交互模式（仅当名单启动行在确认窗口内放行过才生效）：
     * 进入：备用屏幕序列；退出：对应释放序列。返回是否发生了模式切换。
     */
    private boolean updateInteractiveModeBySequence(String window) {
        long now = System.currentTimeMillis();
        if (!interactiveMode && (window.contains("\u001b[?1049h") || window.contains("\u001b[?1047h")
                || window.contains("\u001b[?47h"))) {
            // 双确认：必须最近放行过名单内交互程序启动行，否则视为伪造序列，不进入交互模式
            if (lastInteractiveLaunchTime > 0 && now - lastInteractiveLaunchTime <= INTERACTIVE_CONFIRM_WINDOW_MS) {
                interactiveMode = true;
                lastInteractiveActivity = now;
                return true;
            }
        } else if (interactiveMode && (window.contains("\u001b[?1049l") || window.contains("\u001b[?1047l")
                || window.contains("\u001b[?47l"))) {
            interactiveMode = false;
            lastInteractiveLaunchTime = 0;
            return true;
        }
        return false;
    }

    /**
     * 记录"已放行回车执行命令"（执行级心跳期待）：交互模式内（vim 内部回车不执行 shell 命令）、
     * trap 不可用环境（非 bash）、嵌套会话/子 shell 模式（跳转后 trap 天然失效）不记录，避免误断。
     */
    public void noteExpectReport() {
        if (terminalAuthoritative) return;
        if (interactiveMode || trapUnavailable || nestedSession) {
            return;
        }
        expectReportTime = System.currentTimeMillis();
        probeSent = false;
    }

    boolean isAwaitingBashPrompt() { return awaitingBashPrompt; }

    void expectBashPrompt() { awaitingBashPrompt = true; }

    /** DEBUG trap 上报确认（收到 $BASH_COMMAND 即清除心跳期待，并恢复心跳熔断能力） */
    private void ackReport() {
        expectReportTime = 0;
        probeSent = false;
        nestedSession = false;
    }

    /** 注入执行级熔断回调（宿主：断会话 + 终端提示） */
    public void setExecBlockHandler(Consumer<String> handler) {
        this.execBlockHandler = handler;
    }

    /** 注入心跳探针发送器（宿主：向通道写入 ":" 空命令确认钩子存活） */
    public void setHeartbeatProbe(Runnable probe) {
        this.heartbeatProbe = probe;
    }

    /** 执行级裁决：trap 上报的实际执行命令过黑名单（仅黑名单，白名单不参与，防误断） */
    private void checkExecBlock(String realCmd) {
        if (commandRuleChecker == null || realCmd == null || realCmd.trim().isEmpty()) {
            return;
        }
        try {
            CommandRuleDecision decision = commandRuleChecker.checkExec(userId, "ssh", realCmd.trim());
            if (!decision.isAllowed()) {
                log.warn("SSH 执行级熔断: sessionId={}, command={}, reason={}",
                        sessionId, realCmd, decision.getMessage());
                auditService.auditCommand(userId, sessionId, "SSH-EXEC-BLOCKED",
                        realCmd, decision.getMessage());
                Consumer<String> handler = execBlockHandler;
                if (handler != null) {
                    handler.accept(realCmd);
                }
            }
        } catch (AuditPersistenceException e) {
            throw e;
        } catch (Exception e) {
            log.warn("SSH 执行级裁决异常: sessionId={}, reason={}", sessionId, e.getMessage());
        }
    }

    /**
     * 审计一条被命令过滤拦截的命令（SSH-CLI-BLOCKED）。
     * <p>cmd 统一写分类串 "BLOCKED"，被拦命令原文与原因放进 reply，避免把
     * "(unknown line)" 这类行状态提示当成用户输入的命令内容展示。
     */
    public void auditBlocked(String command, String reason) {
        String detail = command == null || command.isBlank()
                ? reason
                : "被拦截命令：" + command + "；原因：" + reason;
        auditService.auditCommand(userId, sessionId, "SSH-CLI-BLOCKED",
                "BLOCKED", detail);
    }

    /** 在回车发送到目标 shell 前持久化尝试事件。 */
    public void beginCommandAttempt(String command) {
        if (terminalAuthoritative) {
            if (command == null || command.isBlank()
                    || com.panora.gate.fortress.ssh.vt.TerminalAuditBridge.HIDDEN_INPUT.equals(command)) return;
            terminalBridge.beforeSubmission(command);
            if (commandId == null) {
                AuditReceipt receipt = auditService.auditAttemptWithOffset(
                        userId, sessionId, "SSH-CLI", command, currentRecordingOffset(),
                        new AuditMetadata(AuditCommandSource.TERMINAL_ECHO, AuditContentType.NONE));
                commandId = receipt.eventId();
            }
            if (isInteractiveProgramLine(command)) terminalBridge.authorizeInteractiveLaunch();
            return;
        }
        if (interactiveMode || command == null || command.trim().isEmpty()) {
            return;
        }
        String normalized = command.trim();
        if (commandId == null) {
            // 时间偏移必须带真实值：前端把 SSH-CLI 这一行当作回放定位锚点
            // （mergeCmdRows 里 "timeOffset = log.timeOffset // 回放定位以提交时刻为准"）。
            // 早先这里走的是 auditAttempt 重载，而 FortressAuditService.auditAttempt
            // 把偏移硬编码成 0L —— 于是每条命令的记录都落在 0 秒，点任何一条命令回放都
            // 跳到开头。实测该会话 6 条 SSH-CLI 的 time_offset 全是 0。
            Long attemptOffset = currentRecordingOffset();
            AuditReceipt receipt = auditService.auditAttemptWithOffset(
                    userId, sessionId, "SSH-CLI", normalized, attemptOffset,
                    new AuditMetadata(AuditCommandSource.INPUT_BUFFER, AuditContentType.NONE));
            commandId = receipt.eventId();
            lastExitCode = null;   // 新命令开始：清掉上一条的退出码，避免误判本条成败
            resultWritten = false;
        }
        if (pendingCommand.length() > 0) {
            pendingCommand.append(" ; ");
        }
        pendingCommand.append(normalized);
        pendingSubmissions++;
        awaitingBashPrompt = true;
        if (isInteractiveProgramLine(normalized)) lastInteractiveLaunchTime = System.currentTimeMillis();
        lastFlushTime = System.currentTimeMillis();
    }

    /**
     * 受控 Shell 入口（方案 A）：钩子已由引导 rcfile 在 shell 启动时装好，无需注入。
     * <p>与 {@link #installAuditHijack} 的区别：
     * <ul>
     *   <li>不进入初始化隔离 —— 没有注入命令的回显需要清理，用户第一个提示符就是干净可用的；</li>
     *   <li>不依赖 {@code INIT_DONE_9527} 标记判定环境 —— 该标记是注入方案的产物，引导方案不产生它，
     *       若沿用原初始化流程会白等最长 60 秒并把 {@code trapUnavailable} 误置为 true，
     *       从而错误关掉执行级心跳熔断；</li>
     *   <li>非 bash 目标（rcfile 被忽略）由心跳探针兜底判定，而不是靠启动超时。</li>
     * </ul>
     */
    public void markHooksPreinstalled() {
        this.isInitializing = false;
        this.initReceivedData = true;
        this.trapUnavailable = false;
    }

    /**
     * 建立 shell 通道后启动被动提示符识别；只有 POSIX shell 才发送 Bash 探测。
     *
     * <p><b>这是传统路径</b>（受控 Shell 入口 {@code fortress.ssh.use-bootstrap-shell=true}
     * 未启用时使用）。开启受控入口后钩子由 rcfile 预装，本方法不会被调用。
     *
     * <p>两处钩子必须保持同一口径，否则会出现"开了开关才正常"的隐蔽缺陷 ——
     * 实际踩过：修好 rcfile 里的 PS1 引号后，本方法仍用单引号，
     * 导致提示符显示成 {@code rc=#__LS_RC}（未展开）、退出码全部解析失败记成 UNKNOWN。
     */
    public void installAuditHijack(OutputStream os) throws IOException {
        if (terminalAuthoritative) return;
        synchronized (initializationLock) {
            this.initStartTime = System.currentTimeMillis();
            this.isInitializing = true;
            this.lastInitDataTime = System.currentTimeMillis();
            this.initReceivedData = false;
            this.shellProbed = false;
            this.shellIsBash = false;
            this.shellProbePending = false;
            this.waitingForPrompt = true;
            this.deferredOutput = os;
            this.startupScreen = new com.panora.gate.fortress.ssh.vt.VtEmulator(terminalColumns, terminalRows,
                    new com.panora.gate.fortress.ssh.vt.ChannelTerminalOutput(os, false));
        }
    }

    private void sendShellProbe() throws IOException {
        // Keep the genuine banner before sending any internal probe; probe echo is excluded from it.
        shellProbeBanner = initBuffer.toString();
        // Disable bracketed paste before the printable Bash-version probe.
        String pre = "set +o bracketed-paste 2>/dev/null || true\r";
        String probe = "printf \"" + SHELL_PROBE_BEGIN + "%s" + SHELL_PROBE_END + "\" \"$BASH_VERSION\"\r";
        waitingForPrompt = false;
        shellProbePending = true;
        deferredOutput.write((pre + probe).getBytes(StandardCharsets.UTF_8));
        deferredOutput.flush();
    }

    private String startupPrompt() {
        var screen = startupScreen.snapshot();
        return startupScreen.text(screen.cursorRow(), 0, screen.cursorColumn()).stripTrailing();
    }

    private void enableCliAuditing(String buffered, Consumer<String> output, String reason) {
        deviceCli = true;
        trapUnavailable = true;
        shellProbePending = false;
        waitingForPrompt = false;
        shellProbed = true;
        shellIsBash = false;
        enableTerminalEmulation(com.panora.gate.fortress.ssh.vt.TerminalEmulationMode.AUTHORITATIVE,
                deferredOutput, terminalColumns, terminalRows);
        terminalBridge.enableCliPrompts();
        terminalBridge.output(buffered);
        initBuffer.setLength(0);
        startupScreen = null;
        log.info("SSH 使用终端回显检查命令: sessionId={}, reason={}", sessionId, reason);
        if (!buffered.isEmpty()) output.accept(buffered);
    }

    private void checkInitializationTimeout(long now) {
        if (!isInitializing || initializationOutput == null) return;
        long elapsed = now - initStartTime;
        long idle = now - lastInitDataTime;
        if (elapsed <= INIT_MAX_WAIT_MS
                && !(initReceivedData && elapsed > INIT_MIN_WAIT_MS && idle > INIT_IDLE_TIMEOUT_MS)) return;
        String buffered = initBuffer.toString();
        // Never discard the device's last prompt or keep waiting for a Bash-only marker.
        initializationOutput.accept("\r\n[堡垒机] 已切换为终端命令检查；无法确认的命令将阻止提交。\r\n");
        enableCliAuditing(buffered, initializationOutput, "initialization timeout");
    }

    /**
     * 探测结果落地后，按结果决定是否注入钩子。
     *
     * @param isBash 目标登录 shell 是否为 bash
     */
    private void installHookAfterProbe(boolean isBash) {
        this.shellIsBash = isBash;
        if (!isBash) {
            log.info("目标登录 shell 非 bash，使用终端回显检查命令: sessionId={}", sessionId);
            return;
        }
        try {
            String hijackCmd = SshAuditBootstrap.buildInjectScript(SshAuditBootstrap.INIT_DONE_ECHO_SH);
            OutputStream os = this.deferredOutput;
            if (os != null) {
                os.write(hijackCmd.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
        } catch (IOException e) {
            log.error("SSH 注入审计指令失败", e);
        }
    }

    /**
     * 处理目标返回的每个输出块：初始化隔离、交互模式识别、命令/输出落库，并把清理后的内容交给展示回调
     */
    public void handleChunk(String chunk, Consumer<String> onLine) {
        if (chunk == null) {
            return;
        }
        initializationOutput = onLine;
        if (terminalBridge != null && !terminalAuthoritative) {
            Consumer<String> client = onLine;
            onLine = display -> {
                try { terminalBridge.output(display); }
                catch (RuntimeException e) { log.warn("VT shadow output observation unavailable: sessionId={}", sessionId); }
                client.accept(display);
            };
        }

        // ======================== 初始化隔离墙 ========================
        synchronized (initializationLock) {
            if (terminalAuthoritative) {
                terminalBridge.output(chunk);
                initializationOutput.accept(chunk);
                return;
            }
            if (isInitializing) {
                initBuffer.append(chunk);
                lastInitDataTime = System.currentTimeMillis();
                initReceivedData = true;
                if (initBuffer.length() > 65536) {
                    enableCliAuditing(initBuffer.toString(), initializationOutput, "initialization buffer limit");
                    return;
                }
                String currentBuffer = initBuffer.toString();

                if (waitingForPrompt) {
                    startupScreen.append(chunk);
                    String prompt = startupPrompt();
                    if (ShellPrompt.isCli(prompt)) {
                        enableCliAuditing(currentBuffer, initializationOutput, "device CLI prompt");
                        return;
                    }
                    if (ShellPrompt.isPosix(prompt)) {
                        try { sendShellProbe(); }
                        catch (IOException e) { throw new java.io.UncheckedIOException(e); }
                    }
                    checkInitializationTimeout(System.currentTimeMillis());
                    return;
                }

                // Run before every probe early return, including a command echo without a result.
                checkInitializationTimeout(System.currentTimeMillis());
                if (!isInitializing) return;

                // ===== 阶段一：等 shell 探测结果 =====
                if (shellProbePending) {
                    int pi = currentBuffer.indexOf(SHELL_PROBE_BEGIN);
                    if (pi >= 0) {
                        int pStart = pi + SHELL_PROBE_BEGIN.length();
                        int pEnd = currentBuffer.indexOf(SHELL_PROBE_END, pStart);
                        if (pEnd < 0) {
                            // 结果还没收全，继续等；防止异常流撑爆缓冲
                            if (initBuffer.length() > 8192) {
                                enableCliAuditing(currentBuffer, initializationOutput, "incomplete shell probe");
                            }
                            return;
                        }
                        String probed = currentBuffer.substring(pStart, pEnd).replace("\r", "").trim();
                        // 区分"命令回显段"与"真实结果段"：
                        // 探测语句是 printf "LSPRB%sLSPRE" "$BASH_VERSION"，其回显里两个标记之间
                        // 是格式占位符 %s（非空！），会被误当成结果 —— 实测把 dash 误判成 bash。
                        // 真实结果段里绝不含 %s，据此跳过回显段。
                        while (probed.contains("%s") || probed.contains("$BASH_VERSION")) {
                            int nextPi = currentBuffer.indexOf(SHELL_PROBE_BEGIN, pEnd + SHELL_PROBE_END.length());
                            if (nextPi < 0) {
                                if (initBuffer.length() > 8192) {
                                    enableCliAuditing(currentBuffer, initializationOutput, "shell probe echo only");
                                }
                                return;
                            }
                            int ns = nextPi + SHELL_PROBE_BEGIN.length();
                            int ne = currentBuffer.indexOf(SHELL_PROBE_END, ns);
                            if (ne < 0) {
                                return;
                            }
                            probed = currentBuffer.substring(ns, ne).replace("\r", "").trim();
                            pEnd = ne;
                        }
                        shellIsBash = !probed.isEmpty();
                        shellProbed = true;
                        shellProbePending = false;
                        log.info("目标 shell 探测结果: {}（{}）",
                                shellIsBash ? "bash " + probed : "非 bash",
                                shellIsBash ? "可装审计钩子" : "使用终端回显检查");
                        // 探测标记之前的字节是目标机真正的登录横幅（Last login / motd），
                        // 那是【有审计价值的初始化信息】，必须留下；探测过程本身要丢弃。
                        // 踩过的坑：早先这里直接 clear 整个缓冲，结果横幅被一起清掉，
                        // 随后钩子脚本的回显填满缓冲，被当成初始化记录写进审计 ——
                        // 审计里出现整段钩子源码（含内部变量名与过滤规则），既是噪声也是信息泄露。
                        initBuffer.setLength(0);
                        installHookAfterProbe(shellIsBash);
                        if (!shellIsBash) {
                            enableCliAuditing(shellProbeBanner + "\r\n" + currentBuffer.substring(pEnd + SHELL_PROBE_END.length()),
                                    initializationOutput, "non-Bash shell");
                        }
                        return;
                    }
                }

                int initDoneIdx = currentBuffer.indexOf(INIT_DONE_TOKEN);
                int readyPromptIdx = initDoneIdx < 0
                        ? -1
                        : currentBuffer.indexOf(AUDIT_TOKEN, initDoneIdx + INIT_DONE_TOKEN.length());
                if (readyPromptIdx >= 0) {
                    int lastTokenIdx = currentBuffer.lastIndexOf(AUDIT_TOKEN);
                    if (promptMarkerEnd(currentBuffer, lastTokenIdx) < 0) return;
                    isInitializing = false;

                    log.info("堡垒机初始化通道建立完毕，清洗残留伪指令。");
                    // 只记录探测标记之前的登录横幅；钩子注入过程的回显必须排除，
                    // 否则审计里会写入整段钩子源码（内部变量名 + 过滤规则），既是噪声也是信息泄露。
                    String initRecord = shellProbeBanner != null
                            ? shellProbeBanner
                            : bannerBeforeProbe(currentBuffer);
                    doFlushOutput("SYSTEM_ENVIRONMENT_INIT", initRecord, true, "SYSTEM_INIT", null);

                    // 给前端清屏，并展示干净的提示符
                    onLine.accept("\u001B[2J\u001B[H");
                    emitDisplay(currentBuffer.substring(lastTokenIdx), onLine);
                    initBuffer.setLength(0);
                    return;
                }

                return;
            }
        }
        // ==================================================================

        // 正常业务流
        lastInteractiveActivity = System.currentTimeMillis();
        windowBuffer.append(chunk);
        if (windowBuffer.length() > 512) {
            windowBuffer.delete(0, windowBuffer.length() - 256);
        }
        String window = windowBuffer.toString();

        // 交互模式进入/退出（双确认 + 仅审计分类，不再直接驱动拦截开关）
        if (updateInteractiveModeBySequence(window)) {
            if (interactiveMode) {
                // 进入交互模式前冲刷待落库输出，避免与交互内容混淆
                flushLock.lock();
                try {
                    if (outputBuffer.length() > 0) {
                        doFlushOutput(outputBuffer.substring(0, legacyFlushLength()), true, "ENTER_INTERACTIVE");
                        outputBuffer.setLength(0);
                    }
                } finally {
                    flushLock.unlock();
                }
            } else {
                flushInteractiveLog();
            }
            windowBuffer.setLength(0);
        }

        if (!interactiveMode) {
            processAuditStream(chunk);
        }

        emitDisplay(chunk, onLine);
    }

    /**
     * 旧钩子回滚/对比路径的跨块标记清理。authoritative 直接把原始 VT 流交给模拟器，
     * 不经过该展示前正则剥离逻辑。
     */
    private void emitDisplay(String chunk, Consumer<String> onLine) {
        displayBuffer.append(chunk);
        while (true) {
            int cmdIdx = displayBuffer.indexOf(AUDIT_CMD_TOKEN);
            // 受控 Shell 入口用 US 定界符上报（不可打印，用户无法伪造）
            int safeIdx = displayBuffer.indexOf(SshAuditBootstrap.CMD_BEGIN);
            int eofIdx = displayBuffer.indexOf(AUDIT_TOKEN);
            int initIdx = displayBuffer.indexOf("[INIT_END]");

            int first = firstMarkerIndex(cmdIdx, safeIdx, eofIdx, initIdx);
            if (first < 0) break;
            int end = -1;
            if (first == cmdIdx) {
                int close = displayBuffer.indexOf("]", cmdIdx + AUDIT_CMD_TOKEN.length());
                if (close >= 0) {
                    end = close + 1;
                }
            } else if (first == safeIdx) {
                int close = displayBuffer.indexOf(SshAuditBootstrap.CMD_END,
                        safeIdx + SshAuditBootstrap.CMD_BEGIN.length());
                if (close >= 0) {
                    end = close + SshAuditBootstrap.CMD_END.length();
                }
            } else if (first == eofIdx) {
                end = promptMarkerEnd(displayBuffer, eofIdx);
            } else {
                end = initIdx + "[INIT_END]".length();
            }
            emitDisplayPrefix(first, onLine);
            if (end < 0) return; // An incomplete marker or rc suffix must survive a chunk boundary.
            displayBuffer.delete(0, end - first);
        }

        // 若缓冲尾部恰好是某个审计标记的前缀（标记可能被拆在多个 chunk 中间），
        // 暂缓这段尾巴等后续字节拼齐；普通文本不保留，立即全部上屏，保证打字回显即时。
        int hold = 0;
        for (int i = Math.min(displayBuffer.length(), MAX_MARKER_PREFIX); i >= 1; i--) {
            String tail = displayBuffer.substring(displayBuffer.length() - i);
            if (AUDIT_CMD_TOKEN.startsWith(tail)
                    || AUDIT_TOKEN.startsWith(tail)
                    || SshAuditBootstrap.CMD_BEGIN.startsWith(tail)
                    || SshAuditBootstrap.CMD_END.startsWith(tail)
                    || "[INIT_END]".startsWith(tail)) {
                hold = i;
                break;
            }
        }

        int emitLen = displayBuffer.length() - hold;
        emitDisplayPrefix(emitLen, onLine);
    }

    private void emitDisplayPrefix(int length, Consumer<String> onLine) {
        if (length <= 0) return;
        String text = displayBuffer.substring(0, length).replace(HIJACK_ECHO_CMD, "");
        if (!text.isEmpty()) onLine.accept(text);
        displayBuffer.delete(0, length);
    }

    private static int firstMarkerIndex(int... indexes) {
        int first = -1;
        for (int index : indexes) if (index >= 0 && (first < 0 || index < first)) first = index;
        return first;
    }

    /** Consume rc only at the known prompt boundary; ordinary output must remain untouched. */
    private static int promptMarkerEnd(CharSequence buffer, int index) {
        int start = index + AUDIT_TOKEN.length();
        String rest = buffer.subSequence(start, buffer.length()).toString();
        if (rest.length() < 3 && "rc=".startsWith(rest)) return -1;
        if (!rest.startsWith("rc=")) return start;
        int position = 3;
        if (position < rest.length() && rest.charAt(position) == '-') position++;
        int digits = position;
        while (position < rest.length() && rest.charAt(position) >= '0' && rest.charAt(position) <= '9')
            position++;
        if (position == rest.length() && position - digits <= 19) return -1;
        if (position > digits && position < rest.length() && rest.charAt(position) == '|')
            return start + position + 1;
        return start;
    }

    private int legacyFlushLength() {
        int first = firstMarkerIndex(outputBuffer.indexOf(AUDIT_TOKEN), outputBuffer.indexOf(AUDIT_CMD_TOKEN),
                outputBuffer.indexOf(SshAuditBootstrap.CMD_BEGIN));
        if (first >= 0) return first;
        for (int length = Math.min(outputBuffer.length(), MAX_MARKER_PREFIX); length > 0; length--) {
            String tail = outputBuffer.substring(outputBuffer.length() - length);
            if (AUDIT_TOKEN.startsWith(tail) || AUDIT_CMD_TOKEN.startsWith(tail)
                    || SshAuditBootstrap.CMD_BEGIN.startsWith(tail))
                return outputBuffer.length() - length;
        }
        return outputBuffer.length();
    }

    /**
     * 从提示符后缀中解析退出码，形如 "[AUDIT_EOF_9527]rc=0|root@host:~# " → 0。
     * 只在提示符标记之后紧跟的位置匹配，避免命中命令回显里的 "RC=" 文本。
     * 旧钩子在 PROMPT_COMMAND 首句保存 $?，由 PS1 上报；DEBUG trap 自身会覆盖该状态。
     */
    private Long parseExitCodeAfterPrompt(String rest) {
        if (rest == null || !rest.startsWith("rc=")) {
            return null;
        }
        int end = rest.indexOf('|');
        if (end < 0) {
            return null;
        }
        try {
            return Long.parseLong(rest.substring(3, end).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 保留已进入交互模式的输入，不创建命令审计。
     */
    public void submitInput(String input) {
        if (terminalAuthoritative || !interactiveMode) return;
        if (input == null || input.isEmpty()) {
            return;
        }
        for (int i = 0; i < input.length(); i++) {
            submitChar(input.charAt(i));
        }
    }

    private void submitChar(char c) {
        // ESC 序列聚合：方向键/功能键等完整序列整体丢弃，不污染输入行审计（历史数据里残留过 [A）
        if (submitEscBuf.length() > 0) {
            submitEscBuf.append(c);
            if (submitEscComplete()) {
                submitEscBuf.setLength(0);
            } else if (submitEscBuf.length() > 8) {
                submitEscBuf.setLength(0);
            }
            return;
        }
        if (c == 0x1b) {
            submitEscBuf.append(c);
            return;
        }
        if (c == '\r' || c == '\n') {
            interactiveBuf.append("\n");
        } else if (c >= 32) {
            interactiveBuf.append(c);
        }
    }

    /** ESC 序列是否已完整（CSI/SS3 带终结字节，或 ESC+单字符） */
    private boolean submitEscComplete() {
        String s = submitEscBuf.toString();
        char last = s.charAt(s.length() - 1);
        if (s.length() >= 3 && s.startsWith("\u001b[")
                && last >= 0x40 && last <= 0x7e) {
            return true;
        }
        if (s.length() >= 3 && s.startsWith("\u001bO")
                && last >= 0x40 && last <= 0x7e) {
            return true;
        }
        return s.length() >= 2 && s.charAt(0) == 0x1b
                && s.charAt(1) != '[' && s.charAt(1) != 'O';
    }

    /**
     * 定时切片：长命令无结束标记时，每 2 秒兜底落库；
     * 同时执行级心跳检查（trap 被清除 → 断会话）与交互模式超时复位。
     */
    public void timeSliceTick() {
        synchronized (initializationLock) {
            checkInitializationTimeout(System.currentTimeMillis());
        }
        if (terminalBridge != null) {
            if (terminalAuthoritative) terminalBridge.tick();
            else {
                try { terminalBridge.tick(); }
                catch (RuntimeException e) { log.warn("VT shadow observation unavailable: sessionId={}", sessionId); }
            }
        }
        if (terminalAuthoritative) return;
        long now = System.currentTimeMillis();

        // ===== 执行级心跳：回车放行后未收到 trap 上报 → 先发探针确认（语法错误等无上报场景），
        // 探针后仍无上报 → 判定钩子失效：跳转类命令（嵌套会话/子 shell）→ 降级不断连；
        // 非跳转类 → 判定 trap 被清除 → fail-closed 断会话 =====
        long expect = expectReportTime;
        if (expect > 0 && !trapUnavailable && !nestedSession && now - expect > TRAP_HEARTBEAT_TIMEOUT_MS) {
            if (probeSent) {
                expectReportTime = 0;
                String last = lastReportedCommand == null ? "" : lastReportedCommand.trim();
                if (NESTED_SHELL_CMD.matcher(last).find()) {
                    // 嵌套会话（ssh 跳转/子 shell）：trap 天然失效，降级为输入行审计，不断连
                    nestedSession = true;
                    log.info("SSH 嵌套会话降级: sessionId={}, 最近命令={}，精确审计降级为输入行审计",
                            sessionId, last);
                    auditService.auditCommand(userId, sessionId, "SSH-NESTED",
                            "nested-session", "检测到嵌套会话/子 shell（" + last
                                    + "），执行级熔断降级，输入行审计继续");
                } else {
                    log.warn("SSH 审计钩子心跳丢失: sessionId={}, 判定 DEBUG trap 被清除，强制断开会话", sessionId);
                    auditService.auditCommand(userId, sessionId, "SSH-TRAP-LOST",
                            "audit-hook-lost", "会话审计钩子丢失，已强制断开");
                    Consumer<String> handler = execBlockHandler;
                    if (handler != null) {
                        handler.accept("__TRAP_LOST__");
                    }
                }
            } else {
                probeSent = true;
                expectReportTime = now;
                Runnable probe = heartbeatProbe;
                if (probe != null) {
                    log.info("SSH 心跳探针: sessionId={}, 发送空命令确认审计钩子存活", sessionId);
                    probe.run();
                }
            }
        }

        // ===== 交互模式无活动超时复位（防 kill -9 未发退出序列导致状态卡死） =====
        if (interactiveMode && now - lastInteractiveActivity > INTERACTIVE_IDLE_RESET_MS) {
            interactiveMode = false;
            lastInteractiveLaunchTime = 0;
            flushLock.lock();
            try {
                flushInteractiveLog();
            } finally {
                flushLock.unlock();
            }
            log.info("SSH 交互模式无活动超时复位: sessionId={}", sessionId);
        }

        if (!interactiveMode && outputBuffer.length() > 0
                && pendingCommand.length() > 0
                && (now - lastFlushTime >= 2000)) {
            flushLock.lock();
            try {
                    int length = legacyFlushLength();
                    if (length > 0) {
                        String outputChunk = outputBuffer.substring(0, length);
                    doFlushOutput(outputChunk, false, "TIME_SLICE");
                        outputBuffer.delete(0, length);
                }
            } finally {
                flushLock.unlock();
            }
        }
    }

    /**
     * 会话关闭前冲刷未落库的残留输出与交互日志
     */
    public void close() {
        if (terminalBridge != null) terminalBridge.close();
        if (terminalAuthoritative) return;
        if (terminalBridge != null) log.info("VT shadow report: sessionId={}, compared={}, matched={}, vtUnpaired={}, legacyUnpaired={}",
                sessionId, shadowCompared, shadowMatched, shadowVt.size(), shadowLegacy.size());
        flushLock.lock();
        try {
            if (outputBuffer.length() > 0) {
                doFlushOutput(outputBuffer.substring(0, legacyFlushLength()), true, "SESSION_CLOSE");
                outputBuffer.setLength(0);
            }

            if (interactiveMode) {
                log.info("SSH 会话异常断开，正在强制保存 Vim/Top 交互日志...");
                flushInteractiveLog();
            }
        } finally {
            flushLock.unlock();
        }
    }

    /** Legacy marker stream parser used only by off/shadow. */
    private void processAuditStream(String rawLine) {
        flushLock.lock();
        try {
            String cleanLine = ANSI_PATTERN.matcher(rawLine).replaceAll("");
            cleanLine = cleanLine.replace("stty -echo", "");
            cleanLine = cleanLine.replace("stty echo", "");
            outputBuffer.append(cleanLine);

            while (true) {
                int cmdIndex = outputBuffer.indexOf(AUDIT_CMD_TOKEN);
                int eofIndex = outputBuffer.indexOf(AUDIT_TOKEN);
                // 受控 Shell 入口：US 定界符上报（history 原文，别名不展开）
                int safeIndex = outputBuffer.indexOf(SshAuditBootstrap.CMD_BEGIN);

                if (cmdIndex == -1 && eofIndex == -1 && safeIndex == -1) {
                    break;
                }

                // 优先处理最先出现的那一个
                if (safeIndex != -1
                        && (eofIndex == -1 || safeIndex < eofIndex)
                        && (cmdIndex == -1 || safeIndex < cmdIndex)) {
                    int safeEnd = outputBuffer.indexOf(SshAuditBootstrap.CMD_END,
                            safeIndex + SshAuditBootstrap.CMD_BEGIN.length());
                    if (safeEnd == -1) {
                        break; // 定界符跨块，等后续字节
                    }
                    if (safeIndex > 0) {
                        String outputChunk = outputBuffer.substring(0, safeIndex);
                        doFlushOutput(outputChunk, false, "PRE_CMD_ECHO");
                    }
                    String reported = outputBuffer.substring(
                            safeIndex + SshAuditBootstrap.CMD_BEGIN.length(), safeEnd);
                    outputBuffer.delete(0, safeEnd + SshAuditBootstrap.CMD_END.length());
                    bindReportedCommand(reported, true);
                } else if (eofIndex != -1 && (cmdIndex == -1 || eofIndex < cmdIndex)) {
                    int markerEnd = promptMarkerEnd(outputBuffer, eofIndex);
                    if (markerEnd < 0) break;
                    String outputChunk = outputBuffer.substring(0, eofIndex);
                    int restStart = eofIndex + AUDIT_TOKEN.length();
                    Long rc = parseExitCodeAfterPrompt(outputBuffer.substring(
                            restStart, Math.min(outputBuffer.length(), restStart + 24)));
                    if (rc != null) {
                        lastExitCode = rc; // 提示符已到 → 当前命令结束，退出码可用于判成败
                    }
                    doFlushWithExitCode(outputChunk, true, "TOKEN_END", rc);
                    outputBuffer.delete(0, markerEnd);
                    lastInteractiveLaunchTime = 0;
                    awaitingBashPrompt = false;
                } else if (cmdIndex != -1) {
                    int cmdEnd = outputBuffer.indexOf("]", cmdIndex);
                    if (cmdEnd != -1) {
                        if (cmdIndex > 0) {
                            String outputChunk = outputBuffer.substring(0, cmdIndex);
                            doFlushOutput(outputChunk, false, "PRE_CMD_ECHO");
                        }
                        String realCmd = outputBuffer.substring(cmdIndex + AUDIT_CMD_TOKEN.length(), cmdEnd);
                        outputBuffer.delete(0, cmdEnd + 1);

                        if (!realCmd.contains("AUDIT_CMD_9527") && !realCmd.contains("AUDIT_EOF_9527")
                                && !realCmd.contains("PROMPT_COMMAND")
                                && !SELF_REPORT_PATTERN.matcher(realCmd).find()) {
                            bindReportedCommand(realCmd, false);
                        }
                    } else {
                        break;
                    }
                }
            }

            if (outputBuffer.length() >= 4096) {
                int length = legacyFlushLength();
                if (length > 0) {
                    doFlushOutput(outputBuffer.substring(0, length), false, "SIZE_SLICE");
                    outputBuffer.delete(0, length);
                }
            }
        } finally {
            flushLock.unlock();
        }
    }

    /**
     * 绑定一次"命令开始"上报：确认心跳、记录命令文本、分配 command_id、执行级裁决。
     *
     * <p>完整历史行可修正一次输入缓冲；逐条 DEBUG trap 不可覆盖整条提交行。
     * 多次提交尚未结束时无法可靠配对，保留原始提交，不用一条上报覆盖整个批次。
     *
     * <p>受控 Shell 入口下上报文本取自 bash 历史，已是用户提交的原文，因此这里不会出现
     * 别名展开（ll → ls --color=auto -l）造成的口径失真。
     */
    private void bindReportedCommand(String reportedCmd, boolean completeLine) {
        if (reportedCmd == null) {
            return;
        }
        if (terminalBridge != null && !terminalAuthoritative) compareShadow(reportedCmd, false);
        ackReport(); // 心跳确认：trap 上报正常
        lastReportedCommand = reportedCmd; // 供嵌套会话判定（跳转命令区分降级/断连）
        if (pendingCommand.length() == 0 || completeLine && !pendingReportBound && pendingSubmissions <= 1) {
            pendingCommand.setLength(0);
            pendingCommand.append(reportedCmd);
            lastExitCode = null;
            resultWritten = false;
            pendingReportBound = completeLine;
        }
        if (commandId == null) {
            commandId = auditService.auditAttemptWithOffset(userId, sessionId, "SSH-CLI", reportedCmd, currentRecordingOffset(),
                    new AuditMetadata(AuditCommandSource.SHELL_REPORT, AuditContentType.NONE)).eventId();
        }
        lastFlushTime = System.currentTimeMillis();
        // ===== 执行级熔断：实际执行的命令实时过黑名单，命中即断会话 =====
        checkExecBlock(reportedCmd);
    }

    private void doFlushOutput(String outputContent, boolean isEnd, String triggerReason) {
        doFlushOutput(null, outputContent, isEnd, triggerReason, null);
    }

    /** 带退出码的冲刷：只在提示符到达（命令结束）时由调用方传入退出码。 */
    private void doFlushWithExitCode(String outputContent, boolean isEnd, String triggerReason, Long exitCode) {
        doFlushOutput(null, outputContent, isEnd, triggerReason, exitCode);
    }

    private void doFlushOutput(String customBoundCommand, String outputContent,
                               boolean isEnd, String triggerReason, Long exitCode) {
        String contentTrim = outputContent == null ? "" : outputContent.trim();
        AuditContentType contentType = "PRE_CMD_ECHO".equals(triggerReason) && !pendingReportBound
                && pendingSubmissions <= 1 ? AuditContentType.INPUT_ECHO
                : pendingReportBound ? AuditContentType.COMMAND_OUTPUT : AuditContentType.UNCLASSIFIED;
        AuditMetadata metadata = new AuditMetadata(pendingReportBound ? AuditCommandSource.SHELL_REPORT
                : pendingSubmissions > 0 ? AuditCommandSource.INPUT_BUFFER : AuditCommandSource.UNKNOWN, contentType);

        // 1. 系统初始化特殊通道
        if ("SYSTEM_INIT".equals(triggerReason)) {
            try {
                auditService.auditCommandWithOffset(
                        userId,
                        sessionId,
                        "SSH-INIT",
                        customBoundCommand,
                        outputContent,
                        0L);
            } catch (AuditPersistenceException e) {
                throw e;
            } catch (Exception e) {
                log.error("写入初始化审计日志失败", e);
            }
            return;
        }

        // 2. 正常业务流检查
        String cmdTrim = pendingCommand.toString().trim();

        // 拦截点 A：内容与命令均为空且是结束标记，直接清空状态退出
        if (contentTrim.isEmpty() && cmdTrim.isEmpty()) {
            if (isEnd) {
                pendingCommand.setLength(0);
                commandId = null;
                pendingReportBound = false;
                pendingSubmissions = 0;
            }
            return;
        }

        // 拦截点 B：内容为空且未到结束标记，继续在缓冲区攒着
        if (contentTrim.isEmpty() && !isEnd) {
            return;
        }

        // 3. 动态决定业务流绑定的命令
        //    pendingCommand 只承载"用户提交的命令行"。无待处理命令时置空而不是写入
        //    BACKGROUND_OUTPUT / INTERACTIVE_APP 之类的哨兵串——那些是事件分类，不是命令，
        //    写入 cmd 会让它们在前端命令列里显示成假命令。
        String finalBoundCommand;
        if (customBoundCommand != null) {
            finalBoundCommand = customBoundCommand;
        } else {
            finalBoundCommand = cmdTrim;
        }

        // 4. 常规落库
        try {
            long exactTimeOffset = recordingManager.getLastFrameDelay(sessionId);
            Long currentLogCmdId = commandId;

            // 结果行只写一条：退出码优先于"是否会话关闭"，看到一个提示符不再等于命令成功。
            if (isEnd && currentLogCmdId != null && !resultWritten) {
                AuditEventOutcome outcome;
                if (exitCode != null) {
                    outcome = exitCode == 0 ? AuditEventOutcome.SUCCEEDED : AuditEventOutcome.FAILED;
                } else if ("SESSION_CLOSE".equals(triggerReason)) {
                    outcome = AuditEventOutcome.FAILED;
                } else {
                    // 非 bash / 钩子不可用：没有退出码就不宣称成功
                    outcome = AuditEventOutcome.UNKNOWN;
                }
                resultWritten = true;
                auditService.auditResultWithOffset(
                        currentLogCmdId,
                        userId,
                        sessionId,
                        "SSH-OUT",
                        finalBoundCommand,
                        outcome,
                        outputContent,
                        exactTimeOffset, metadata);
            } else {
                auditService.auditCommandWithOffset(
                        userId,
                        sessionId,
                        "SSH-OUT",
                        finalBoundCommand,
                        outputContent,
                        exactTimeOffset,
                        currentLogCmdId, metadata);
            }

            lastFlushTime = System.currentTimeMillis();

            if (isEnd) {
                pendingCommand.setLength(0);
                commandId = null;
                lastExitCode = null;
                resultWritten = false;
                pendingReportBound = false;
                pendingSubmissions = 0;
            }
        } catch (AuditPersistenceException e) {
            throw e;
        } catch (Exception e) {
            log.error("输出缓冲区落库异常，触发原因：{}", triggerReason, e);
        }
    }

    private void flushInteractiveLog() {
        if (interactiveBuf.length() > 0) {
            try {
                String content = interactiveBuf.toString();
                long exactTimeOffset = recordingManager.getLastFrameDelay(sessionId);

                // cmd 留空：交互程序内容属于会话证据，不是一条用户命令。
                // 早先写入 "INTERACTIVE_APP" 会被命令列表当成一条名为 INTERACTIVE_APP 的假命令。
                auditService.auditCommandWithOffset(
                        userId, sessionId, "SSH-VIM", "", content, exactTimeOffset);
                log.info("SSH-VIM 交互日志落库成功");
            } catch (AuditPersistenceException e) {
                throw e;
            } catch (Exception e) {
                log.error("交互日志写入失败", e);
            } finally {
                interactiveBuf.setLength(0);
            }
        }
    }
}
