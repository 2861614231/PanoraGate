package com.panora.gate.fortress.ssh;

/**
 * 受控 Shell 入口（方案 A）的引导脚本生成器。
 * <p>这是旧钩子的可选增强：{@code off} 依赖它，{@code shadow} 用它做一致性对比，
 * {@code authoritative} 不生成或注入本类脚本。
 *
 * <p>解决的问题：原方案先让目标机起一个普通登录 shell，再往这个"活着的" shell 里
 * 注入审计钩子。这带来三个固有问题：
 * <ol>
 *   <li>注入过程发生在用户可见的终端流里，需要 [INIT_END] 标记清理，非 bash 环境还要
 *       等 45 秒超时才判定降级；</li>
 *   <li>{@code unset PROMPT_COMMAND} 会破坏用户自己的 PROMPT_COMMAND 配置；</li>
 *   <li>钩子是事后加的，用户 rcfile 里同名的 trap/PROMPT_COMMAND 可能把钩子顶掉
 *       （或反之）。</li>
 * </ol>
 *
 * <p>本类的做法：把钩子写进一个 rcfile，用 {@code bash --rcfile <文件> -i} 启动目标 shell，
 * 于是钩子在第一个提示符出现之前就已生效，注入噪声根本不产生。
 *
 * <p>用户配置不会被丢掉：rcfile 按 bash 自身的级联规则补读
 * {@code ~/.bash_profile → ~/.bash_login → ~/.profile}（第一个存在的），再补读
 * {@code ~/.bashrc}，因此环境与直连目标机一致。级联而非硬编码发行版差异，
 * 非标准家目录（NFS / LDAP / 自定义路径）也能跟随 {@code ~} 正确解析。
 *
 * <p>PROMPT_COMMAND 采用<b>追加</b>语义，用户原来的配置继续执行。
 */
public final class SshAuditBootstrap {

    /** 审计标记：与 SshCommandAuditor 中保持一致的提示符前缀 */
    private static final String AUDIT_TOKEN = "[AUDIT_EOF_9527]";

    /**
     * 命令上报的定界符：US（Unit Separator, 0x1F）。
     * <p>用不可打印控制字符而不是可打印字符，是为了让"上报文本"与"用户回显"不可能相撞 ——
     * 可打印标记（如 {@code [AUDIT_CMD_9527:...]}）用户可以原样 printf 出来伪造，
     * 而 0x1F 不会出现在正常回显中，因此解析侧可以只认可这一种形态。
     */
    public static final String CMD_BEGIN = "\u001fLSB\u001f";
    public static final String CMD_END = "\u001fLSE\u001f";

    /** 上报定界符的正则（供解析侧复用） */
    public static final java.util.regex.Pattern CMD_PATTERN = java.util.regex.Pattern.compile(
            java.util.regex.Pattern.quote(CMD_BEGIN) + "(.*?)" + java.util.regex.Pattern.quote(CMD_END),
            java.util.regex.Pattern.DOTALL);

    /**
     * 定界符在 shell 脚本里的<b>可打印等价写法</b>（printf 八进制转义）。
     *
     * <p>为什么不能直接把 {@link #CMD_BEGIN} 拼进注入脚本：注入路径是逐行喂给交互式 bash 的，
     * 行内出现裸 0x1F 会被 readline 当作控制键，把那一行改得面目全非（实测：引号被吃掉，
     * bash 卡在续行提示符 {@code > }，整个会话不可用）。用 {@code \037} 让 bash 自己还原字节，
     * 脚本里就只剩可打印字符。
     */
    private static final String OCT_BEGIN = "\\037LSB\\037";
    private static final String OCT_END = "\\037LSE\\037";

    /** 初始化完成标记的 echo（传统注入路径用它判定目标是否为可控 bash） */
    public static final String INIT_DONE_ECHO_SH = "echo \"INIT_\"\"DONE_9527\"\r";

    /** PS1 提示符前缀，供解析侧定位退出码 */
    private static final String AUDIT_TOKEN_FOR_PS1 = "[AUDIT_EOF_9527]";

    /**
     * 审计钩子的<b>唯一权威定义</b>：退出码采集 + 命令上报 + 提示符。
     *
     * <p>为什么必须收口到一处：传统注入路径（{@link SshCommandAuditor#installAuditHijack}）
     * 与受控 Shell 入口（本类 rcfile）装的是同一套钩子。历史上两处各写一份，
     * 修好一处忘另一处就会出现"开了开关才正常"的隐蔽缺陷 —— 实际踩过：
     * rcfile 的 PS1 已改用双引号，注入路径仍是单引号，导致提示符打印成
     * {@code rc=#__LS_RC}（未展开），退出码全部解析失败并记成 {@code UNKNOWN}。
     *
     * <p>两个必须遵守的写法（均已实测）：
     * <ol>
     *   <li>PS1 用<b>双引号</b>赋值 + {@code \$} 转义。双引号下 {@code \$} 在赋值时变字面
     *       {@code $}，提示符每帧再展开，因此能反映最新退出码；单引号会把反斜杠留在值里，
     *       bash 把 {@code \$} 当成"命令序号"转义，显示成 {@code rc=#__LS_RC}；
     *       而不转义则会在赋值那一刻冻结为 0。</li>
     *   <li>PROMPT_COMMAND 用<b>追加</b>而非覆盖，保留用户原有配置。</li>
     * </ol>
     *
     * <p>返回的是 shell 片段（多条语句），调用方决定怎么用它：rcfile 直接落盘，
     * 传统路径拼成注入流。每条语句之间用 {@code \r} 结尾以便终端逐行执行。
     */
    public static String injectHookScript() {
        // 顺序很重要：trap 必须【最后】装。trap 一生效，随后每条语句都会被上台一次，
        // 而 PROMPT_COMMAND / PS1 的赋值本身就是语句 —— 先装 trap 会把我们自己的初始化
        // 语句记成"用户命令"（实测出现过一批 cmd="__LS_RC=$?" 的假记录）。
        //
        // 注入路径没有 --rcfile，因此不能 unset PROMPT_COMMAND（会踩掉用户自己的配置）；
        // 改成把"抓退出码 + 放行首屏"接在用户原有配置【前面】。
        //
        // 上报源用 bash 历史的【原文】，不再用 $BASH_COMMAND：
        //   - $BASH_COMMAND 是解析后文本，别名会展开（ll → ls --color=auto -l），
        //     Tab 补全 / 上键调历史之后的真实内容也拿不到；
        //   - history 1 记的是用户提交的原文，补全后与历史调出后都是最终真实行。
        // 已在真实 SSH + MINA 连接上实测：补全后得到 "cat uniquefile_zzz.txt"、别名保持 "ll"、
        // 退出码序列 0/1/7/127 与命令严格配对。
        StringBuilder sb = new StringBuilder();
        sb.append("set -o history\r");
        // HISTTIMEFORMAT 必须临时关掉：它会让 `history 1` 变成
        //   "    4  2026-10-13 20:39:39 ll"
        // 而不是 "    4  ll"。多出来的时间戳会让"剥掉序号取命令"的解析错位，
        // 进而使 $BASH_COMMAND 回退路径接管 —— 而回退路径没有可靠的去重依据
        // （$BASH_COMMAND 前后两次触发文本不同），实测导致命令记录残缺
        // （某会话 19 条命令里 11 条只剩空的输出行，命令文本整条丢失）。
        // 关掉它不影响 bash 内部按时间存历史，只影响显示；会话结束前会还原用户原值。
        sb.append("__ls_htf=\"${HISTTIMEFORMAT-}\"\r");
        sb.append("__ls_htf_set=\"${HISTTIMEFORMAT+1}\"\r");
        sb.append("unset HISTTIMEFORMAT\r");
        sb.append(keepRepeatedHistory("\r"));
        sb.append("__LS_RC=0\r");
        sb.append("__LS_GO=0\r");
        sb.append("PROMPT_COMMAND=\"__LS_RC=\\$?; __LS_GO=1")
                .append("${PROMPT_COMMAND:+; $PROMPT_COMMAND}\"\r");
        sb.append("__ls_in=\"\"\r");
        sb.append("__ls_hn=\"\"\r");
        sb.append(reportFunction("\r"));
        sb.append("export PS1=\"").append(AUDIT_TOKEN_FOR_PS1)
                .append("rc=\\$__LS_RC|\\u@\\h:\\w\\$ \"\r");
        // 装 trap 前把去重序号对齐到当前历史位置，避免最后一条注入语句被当成用户命令
        sb.append("__ls_hn=\"$(history 1)\"\r");
        sb.append("__ls_hn=\"${__ls_hn#\"${__ls_hn%%[![:space:]]*}\"}\"\r");
        sb.append("__ls_hn=\"${__ls_hn%%[!0-9]*}\"\r");
        // 会话结束时还原用户的 HISTTIMEFORMAT（我们只是临时借用 history 的可解析形态）
        sb.append("trap '[ -n \"$__ls_htf_set\" ] && export HISTTIMEFORMAT=\"$__ls_htf\"; "
                + "true' EXIT\r");
        sb.append("trap '__ls_report' DEBUG\r");
        return sb.toString();
    }

    private static String keepRepeatedHistory(String eol) {
        return "case \":${HISTCONTROL-}:\" in *:ignoreboth:*|*:ignorespace:*) HISTCONTROL=ignorespace;; *) unset HISTCONTROL;; esac" + eol;
    }

    /**
     * 命令上报函数体（{@link #injectHookScript()} 与 {@link #rcFileContent()} 共用，
     * 保证注入路径与受控入口路径口径完全一致）。
     *
     * <p>三条必须保留的逻辑，均为实测得出：
     * <ol>
     *   <li><b>重入护栏</b> {@code __ls_in}：bash 在 extdebug 下会同时打开 functrace，
     *       函数体内的 history 调用又触发 trap，没护栏会递归；</li>
     *   <li><b>首屏门控</b> {@code __LS_GO}：初始化语句本身会被 trap 捕获，门控保证
     *       首个提示符之前的上报全部丢弃；</li>
     *   <li><b>按历史序号去重</b>：bash 对同一命令前后各触发一次 trap、两次读到同一序号，
     *       用序号去重既消掉双触发，又不会吞掉"同一条命令被真实重跑两次"。</li>
     * </ol>
     * 另外用 case 过滤掉我们自己的钩子语句（PROMPT_COMMAND 每轮都会执行它，
     * 否则审计里会周期性出现 {@code __LS_RC=$?} 假记录）。
     */
    private static String reportFunction(String eol) {
        // 定界符用 printf 的八进制转义 \037 表示（即 0x1F），不要直接把裸控制字符写进格式串。
        // 实测踩过：注入路径是【逐行喂给交互式 bash】的，行内出现裸 0x1F 会被 readline 当成
        // 控制键处理，把 printf 那一行搅乱（引号不配对），bash 从此卡在续行提示符 "> "，
        // 整个会话不可用。改成 \037 后格式串里全是可打印字符，由 bash 自己还原该字节。
        String printf = "printf '" + OCT_BEGIN + "%s" + OCT_END + "'";
        StringBuilder sb = new StringBuilder();
        sb.append("__ls_report() {").append(eol);
        sb.append("  [ \"$__LS_GO\" = \"1\" ] || return 0").append(eol);
        sb.append("  [ -n \"$__ls_in\" ] && return 0").append(eol);
        sb.append("  __ls_in=1").append(eol);
        sb.append("  __ls_h=\"$(history 1)\"").append(eol);
        // history 1 形态为 "    3  echo xxx"，必须先剥前导空格才能取到序号
        sb.append("  __ls_t=\"${__ls_h#\"${__ls_h%%[![:space:]]*}\"}\"").append(eol);
        sb.append("  __ls_c=\"${__ls_t#*[0-9] }\"").append(eol);
        sb.append("  __ls_n=\"${__ls_t%%[!0-9]*}\"").append(eol);
        // 解析校验：正常情况下 __ls_n 必须是非空数字，且 __ls_c 不含 history 序号残留。
        // 若不符（例如目标机仍带 HISTTIMEFORMAT，history 形态变成
        //   "    4  2026-10-13 20:39:39 ll"
        // 导致错位），则【放弃本次上报】而不是回退 $BASH_COMMAND：
        // $BASH_COMMAND 没有可靠去重依据（前后两次触发文本不同），会把同一条命令记成两条，
        // 且在交互程序里混入终端控制序列 —— 宁可不记，也不能记错。
        sb.append("  case \"$__ls_n\" in ''|*[!0-9]*) __ls_in=\"\"; return 0 ;; esac").append(eol);
        sb.append("  case \"$__ls_c\" in ''|[0-9]*-[0-9]*-[0-9]*\\ *) __ls_in=\"\"; return 0 ;; esac").append(eol);
        sb.append("  __ls_c=\"${__ls_c#\"${__ls_c%%[![:space:]]*}\"}\"").append(eol);
        sb.append("  __ls_c=\"${__ls_c%%[[:space:]]}\"").append(eol);
        sb.append("  if [ \"$__ls_n\" != \"$__ls_hn\" ]; then").append(eol);
        sb.append("    __ls_hn=\"$__ls_n\"").append(eol);
        sb.append("    case \"$__ls_c\" in").append(eol);
        sb.append("      __LS_RC=*|__LS_GO=*|__ls_*|trap*|unset\\ PROMPT_COMMAND|export\\ PS1=*) : ;;").append(eol);
        sb.append("      *) ").append(printf).append(" \"$__ls_c\" ;;").append(eol);
        sb.append("    esac").append(eol);
        sb.append("  fi").append(eol);
        sb.append("  __ls_in=\"\"").append(eol);
        sb.append("}").append(eol);
        return sb.toString();
    }

    /**
     * 生成传统注入路径的完整注入串：钩子 + 可选的结束标记 echo。
     *
     * @param trailing 追加到末尾的语句（例如初始化完成标记）；可为 null
     */
    public static String buildInjectScript(String trailing) {
        String script = injectHookScript();
        return trailing == null ? script : script + trailing;
    }

    private SshAuditBootstrap() {
    }

    /**
     * 生成目标机上的引导 rcfile 内容。
     *
     * <p>用户配置补读在前、审计钩子安装在后 —— 顺序保证即使用户 rcfile 里也设置了
     * PROMPT_COMMAND 或 DEBUG trap，最终生效的仍是审计侧（且用户的 PROMPT_COMMAND 被保留追加）。
     */
    public static String rcFileContent() {
        StringBuilder sb = new StringBuilder();
        sb.append("# 堡垒机受控 Shell 入口：用户配置补读 + 审计钩子安装（自动生成，勿手工修改）\n");

        // 1) 按 bash 自身的级联规则补读用户登录配置（第一个存在的生效，与 bash 行为一致）
        sb.append("for __ls_f in ~/.bash_profile ~/.bash_login ~/.profile; do\n")
                // shellcheck 提示这里是刻意的引用防止路径展开
                .append("  [ -f \"$__ls_f\" ] && { . \"$__ls_f\"; break; }\n")
                .append("done\n");
        // 2) 补读交互配置。多数发行版的 .bash_profile 已 source 过 .bashrc，重复执行是幂等的；
        //    但存在不 source 的发行版/自定义配置，因此这里必须显式补一次。
        sb.append("[ -f ~/.bashrc ] && . ~/.bashrc\n");

        // 3) 安装审计钩子。__LS_RC 需要先初始化，否则未执行过命令时 PS1 里会是空值。
        // HISTTIMEFORMAT 必须临时关掉：它会让 `history 1` 变成
        //   "    4  2026-10-13 20:39:39 ll"
        // 多出的时间戳使"剥掉序号取命令"的解析错位，进而退到 $BASH_COMMAND 回退路径，
        // 而回退路径没有可靠去重依据，实测导致命令记录残缺。只影响显示，不影响 bash 存储历史。
        sb.append("__ls_htf=\"${HISTTIMEFORMAT-}\"\n");
        sb.append("__ls_htf_set=\"${HISTTIMEFORMAT+1}\"\n");
        sb.append("unset HISTTIMEFORMAT\n");
        sb.append(keepRepeatedHistory("\n"));
        sb.append("__LS_RC=0\n");
        // 首屏门控 __LS_GO：rcfile 里的初始化语句（export PS1、trap 等）本身也是简单命令，
        // DEBUG trap 一生效就会把它们当成"用户命令"上报，产生 cmd="export PS1=..." 之类的
        // 假记录（实测反复出现，靠调整语句顺序只能减少不能根除）。
        // 这里让 PROMPT_COMMAND 在【首次显示提示符前】才把 __LS_GO 置 1 ——
        // 初始化阶段的一切上报都被丢弃，用户看到的第一个提示符之后才开始记录。
        sb.append("__LS_GO=0\n");
        // 追加而非覆盖：保留用户原有的 PROMPT_COMMAND
        sb.append("PROMPT_COMMAND=\"__LS_RC=\\$?; __LS_GO=1${PROMPT_COMMAND:+; $PROMPT_COMMAND}\"\n");

        // 4) 命令上报：DEBUG trap 每次执行简单命令前触发。
        //    上报文本取自 bash 历史（history 1）而不是 $BASH_COMMAND，原因：
        //      - $BASH_COMMAND 是【解析后】的文本，别名会被展开（ll → ls --color=auto -l），
        //        管道/&& 会逐段上报，一条用户命令变成多条记录；
        //      - history 记的是【用户提交的原文】，Tab 补全后与上键调历史后的最终行都在其中，
        //        别名不展开，一条命令就是一条。
        //    取序号后的命令文本用纯参数展开完成，不 fork 子进程（sed/awk 会让每条命令多花数十毫秒）。
        sb.append("set -o history\n");
        // 重入护栏：进入处理函数前先置位，函数体内的 history 调用同样会触发 DEBUG trap
        // （bash 的 extdebug 会同时打开 functrace），没有护栏会让每条命令上报两次、并递归。
        sb.append("__ls_in=\"\"\n");
        // 去重：bash 对同一条命令会在【执行前后各触发一次】DEBUG trap，两次读到同一条历史，
        // 且护栏在两次触发之间已复位，因此必须去重，否则每条命令上报两次。
        // 判据用【history 序号】而不是命令文本：同一命令的两次触发序号相同（去重成立），
        // 而用户重跑同一条命令时序号会前进（不会被误去重）——文本去重会把真实的重复执行吞掉，
        // 那对审计是不可接受的：执行两次必须留两条记录。
        sb.append("__ls_hn=\"\"\n");
        // 上报函数由 reportFunction() 统一生成，注入路径与受控入口共用同一份逻辑
        sb.append(reportFunction("\n"));

        // 5) 退出码经 PS1 延迟求值输出。必须用【双引号】赋值 + \$ 转义：
        //    双引号下 \$ 在赋值时变成字面 $，PS1 的值为 "...rc=$__LS_RC|..."，
        //    bash 每次显示提示符时再展开变量，于是能反映最新退出码。
        //    若改用单引号，反斜杠会留在 PS1 值里，bash 会把 \$ 当成"命令序号"转义，
        //    提示符实际显示成 rc=#__LS_RC（实测）。也不能不转义，否则赋值那一刻就冻结为 0。
        sb.append("export PS1=\"").append(AUDIT_TOKEN).append("rc=\\$__LS_RC|\\u@\\h:\\w\\$ \"\n");

        // 6) 会话结束自清理 + 还原用户的 HISTTIMEFORMAT（必须在装 DEBUG trap 之前执行 ——
        //    trap 生效后每执行一条语句都会触发上报，这条 trap 语句本身会被记成"用户命令"；
        //    实测：会话一开始就出现 cmd="trap 'rm -f -- ...' EXIT" 的假记录）。
        sb.append("trap 'rm -f -- \"$__LS_RC_FILE\"; "
                + "[ -n \"$__ls_htf_set\" ] && export HISTTIMEFORMAT=\"$__ls_htf\"; true' EXIT\n");

        // 7) 装 DEBUG trap 前，先把去重序号对齐到当前历史位置。
        //    trap 一生效，紧接着执行的语句就会被上报；若 __ls_hn 还是空串，
        //    rcfile 里最后那条语句会被当成用户命令记进审计。
        //    预置成当前序号后，第一次上报因"序号未前进"被自然去重，不产生假记录。
        sb.append("__ls_hn=\"$(history 1)\"\n");
        sb.append("__ls_hn=\"${__ls_hn#\"${__ls_hn%%[![:space:]]*}\"}\"\n");
        sb.append("__ls_hn=\"${__ls_hn%%[!0-9]*}\"\n");
        // 8) 最后一步：装命令上报钩子。此后每条用户命令都会被上报。
        sb.append("trap '__ls_report' DEBUG\n");
        return sb.toString();
    }

    /**
     * 生成"写 rcfile + 启动受控 shell"的一整条引导命令。
     *
     * <p>安全性说明：rcfile 写在目标机临时目录，因此
     * <ul>
     *   <li>文件名带随机段，避免被预测后抢先占位；</li>
     *   <li>写入前 {@code set -C}（noclobber），已存在则拒绝写入 —— 防止攻击者预置
     *       符号链接把内容写到别处；</li>
     *   <li>写入失败时回退为普通交互 shell，保证不会因为审计组件异常而把人锁在门外。</li>
     * </ul>
     *
     * @param rcPath 目标机上的 rcfile 绝对路径
     */
    public static String buildCommand(String rcPath) {
        String quotedPath = quote(rcPath);
        StringBuilder sb = new StringBuilder();
        // 导出给 rcfile 里的 EXIT trap 做自清理
        sb.append("export __LS_RC_FILE=").append(quotedPath).append("; ");
        sb.append("rm -f -- ").append(quotedPath).append(" 2>/dev/null; ");
        // noclobber：已存在则写入失败，杜绝符号链接覆盖
        sb.append("if (set -C; cat > ").append(quotedPath).append(") <<'__LS_RC_EOF__'\n");
        sb.append(rcFileContent());
        sb.append("__LS_RC_EOF__\n");
        sb.append("then exec bash --rcfile ").append(quotedPath).append(" -i; ");
        // 回退：审计引导不可用时至少保证可运维
        sb.append("else printf '\\r\\n[堡垒机] 审计引导不可用，已回退为普通 shell（本次会话审计能力降级）\\r\\n'; ")
                .append("exec bash -i; fi");
        return sb.toString();
    }

    /** 目标机上的 rcfile 路径：随机段防预测，前缀固定便于运维识别与清理 */
    public static String rcPath(String bootstrapDir, String sessionId) {
        String dir = bootstrapDir == null || bootstrapDir.isBlank() ? "/tmp" : bootstrapDir;
        if (dir.endsWith("/")) {
            dir = dir.substring(0, dir.length() - 1);
        }
        String suffix = sessionId == null || sessionId.isBlank()
                ? Long.toHexString(System.nanoTime())
                : sessionId.replaceAll("[^A-Za-z0-9]", "");
        return dir + "/.ls-ssh-" + suffix + "-" + Long.toHexString(System.nanoTime()) + ".rc";
    }

    /** 单引号包裹，内部单引号用 '\'' 转义 */
    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /**
     * 按配置决定是否启用受控 Shell 入口，并生成引导命令。
     * 由调用方（Web 端 SshPlugin 与原生入口 FortressMenuShell）共用，避免两处逻辑漂移。
     *
     * @return 引导命令；未启用或非 MINA 通道时返回 null，调用方保持原行为
     */
}
