package com.agy.root;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Classifies shell commands that must be confirmed by the user before they
 * run with root privileges. Pure Java (no Android dependencies) so the
 * rules can be unit-tested on a plain JVM.
 *
 * {@link #classify(String)} returns a short Chinese reason when the command
 * is dangerous, or {@code null} when it may run directly. Compound commands
 * ({@code ;}, {@code &&}, {@code ||}, {@code |}, newlines) are checked
 * segment by segment, and {@code su -c} / {@code sh -c} wrappers are
 * unwrapped recursively, so a dangerous tail cannot hide behind a safe
 * head or an extra shell layer.
 */
public final class DangerousCommand {

    /** Path prefixes whose modification can break the system or other apps. */
    private static final String[] SYSTEM_PATHS = {
            "/system", "/vendor", "/product", "/odm", "/apex",
            "/data/adb", "/data/data", "/data/user", "/data/user_de",
            "/etc", "/proc", "/sys", "/dev", "/boot", "/persist",
            "/metadata", "/config", "/init", "/sbin",
    };

    private static final Pattern REDIRECT = Pattern.compile(">>?\\s*([^\\s;|&<>]+)");
    private static final Pattern ENV_ASSIGN = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*=");

    private DangerousCommand() {
    }

    /** Returns a Chinese reason when {@code cmd} needs confirmation, else null. */
    public static String classify(String cmd) {
        return classify(cmd, null);
    }

    /**
     * As {@link #classify(String)}, but paths inside the app's own data
     * directory ({@code ownPackage}) are not treated as system paths:
     * routine work in the app sandbox (chmod +x on installed tools,
     * writing into $HOME) must not prompt. Recursive deletion is still
     * dangerous everywhere, including the own directory.
     */
    public static String classify(String cmd, String ownPackage) {
        if (cmd == null) {
            return null;
        }
        String trimmed = cmd.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        for (String segment : splitSegments(trimmed)) {
            String reason = classifySegment(segment.trim(), ownPackage);
            if (reason != null) {
                return reason;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Segment handling
    // ------------------------------------------------------------------

    /** Splits on ;, &&, ||, | and newlines outside quotes. */
    static List<String> splitSegments(String cmd) {
        List<String> segments = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < cmd.length(); i++) {
            char c = cmd.charAt(i);
            if (quote != 0) {
                cur.append(c);
                if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                cur.append(c);
                continue;
            }
            if (c == ';' || c == '\n') {
                segments.add(cur.toString());
                cur.setLength(0);
                continue;
            }
            if (c == '&' && i + 1 < cmd.length() && cmd.charAt(i + 1) == '&') {
                segments.add(cur.toString());
                cur.setLength(0);
                i++;
                continue;
            }
            if (c == '|') {
                segments.add(cur.toString());
                cur.setLength(0);
                if (i + 1 < cmd.length() && cmd.charAt(i + 1) == '|') {
                    i++;
                }
                continue;
            }
            cur.append(c);
        }
        if (cur.length() > 0) {
            segments.add(cur.toString());
        }
        return segments;
    }

    /** Splits a segment into tokens, honoring quotes and stripping them. */
    static List<String> tokenize(String segment) {
        List<String> tokens = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        boolean has = false;
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    cur.append(c);
                }
                has = true;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                has = true;
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (has) {
                    tokens.add(cur.toString());
                    cur.setLength(0);
                    has = false;
                }
                continue;
            }
            cur.append(c);
            has = true;
        }
        if (has) {
            tokens.add(cur.toString());
        }
        return tokens;
    }

    private static String classifySegment(String segment, String ownPackage) {
        if (segment.isEmpty()) {
            return null;
        }
        // Redirection into a system path is dangerous whatever the command.
        Matcher redirect = REDIRECT.matcher(segment);
        while (redirect.find()) {
            String target = redirect.group(1);
            if (isSystemPath(target, ownPackage) || target.startsWith("/dev/block")) {
                return "写入系统路径（重定向到 " + target + "）";
            }
        }

        List<String> tokens = tokenize(segment);
        // Strip leading VAR=value assignments and wrappers.
        int idx = 0;
        while (idx < tokens.size() && ENV_ASSIGN.matcher(tokens.get(idx)).find()) {
            idx++;
        }
        if (idx >= tokens.size()) {
            return null;
        }
        String name = basename(tokens.get(idx));
        List<String> args = tokens.subList(idx + 1, tokens.size());

        // Unwrap su -c / sh -c / bash -c / busybox <applet>.
        if ((name.equals("su") || name.equals("sh") || name.equals("bash")
                || name.equals("ash") || name.equals("mksh")) && args.size() >= 2
                && args.get(0).equals("-c")) {
            return classify(joinFrom(args, 1), ownPackage);
        }
        if (name.equals("su") && !args.isEmpty() && !args.get(0).startsWith("-")) {
            // su <user> -c ... or su <cmd...>: re-check the tail as a command.
            return classify(joinFrom(args, 0), ownPackage);
        }
        if (name.equals("busybox") && !args.isEmpty()) {
            return classifySegment(joinFrom(args, 0), ownPackage);
        }
        if (name.equals("sudo") && !args.isEmpty()) {
            return classifySegment(joinFrom(args, 0), ownPackage);
        }

        switch (name) {
            case "rm":
                return classifyRm(args, ownPackage);
            case "dd":
                return classifyDd(args, ownPackage);
            case "mount":
                return classifyMount(args, ownPackage);
            case "umount":
                for (String a : args) {
                    if (isSystemPath(a, ownPackage)) {
                        return "卸载系统分区（umount " + a + "）";
                    }
                }
                return null;
            case "pm":
                return classifyPm(args);
            case "magisk":
                for (String a : args) {
                    String low = a.toLowerCase(Locale.ROOT);
                    if (low.contains("install-module") || low.contains("remove-modules")) {
                        return "安装/移除 Magisk 模块";
                    }
                }
                return null;
            case "settings":
                if (args.size() >= 2 && args.get(0).equals("put")
                        && (args.get(1).equals("secure") || args.get(1).equals("global"))) {
                    return "修改系统安全设置（settings put " + args.get(1) + "）";
                }
                return null;
            case "iptables":
            case "ip6tables":
                return classifyIptables(args);
            case "nft":
                if (!args.isEmpty()) {
                    String sub = args.get(0).toLowerCase(Locale.ROOT);
                    if (sub.equals("add") || sub.equals("delete") || sub.equals("flush")
                            || sub.equals("insert") || sub.equals("replace")) {
                        return "修改防火墙规则（nft）";
                    }
                }
                return null;
            case "reboot":
            case "shutdown":
            case "poweroff":
            case "halt":
                return "重启/关机";
            case "svc":
                if (args.size() >= 2 && args.get(0).equals("power")
                        && (args.get(1).equals("reboot") || args.get(1).equals("shutdown"))) {
                    return "重启/关机";
                }
                return null;
            case "setprop":
                if (!args.isEmpty() && args.get(0).equals("sys.powerctl")) {
                    return "重启/关机";
                }
                return null;
            case "chmod":
            case "chown":
            case "chgrp":
                for (String a : args) {
                    if (isSystemPath(a, ownPackage)) {
                        return "修改系统路径权限（" + name + " " + a + "）";
                    }
                }
                return null;
            case "cp":
            case "mv":
            case "install":
            case "ln":
            case "tee":
                return classifyCopyTarget(name, args, ownPackage);
            case "sed":
                for (String a : args) {
                    if (a.startsWith("-i")) {
                        for (String t : args) {
                            if (isSystemPath(t, ownPackage)) {
                                return "修改系统文件（sed -i " + t + "）";
                            }
                        }
                    }
                }
                return null;
            case "setenforce":
                if (!args.isEmpty() && (args.get(0).equals("0")
                        || args.get(0).equalsIgnoreCase("permissive"))) {
                    return "关闭 SELinux（setenforce 0）";
                }
                return null;
            case "insmod":
            case "rmmod":
                return "加载/卸载内核模块";
            default:
                if (name.startsWith("mkfs") || name.equals("mke2fs")
                        || name.equals("make_ext4fs") || name.equals("mkntfs")) {
                    return "格式化文件系统（" + name + "）";
                }
                return null;
        }
    }

    // ------------------------------------------------------------------
    // Per-command rules
    // ------------------------------------------------------------------

    private static String classifyRm(List<String> args, String ownPackage) {
        boolean recursive = false;
        for (String a : args) {
            if (a.startsWith("-") && !a.equals("-")) {
                String flags = a.replace("-", "").toLowerCase(Locale.ROOT);
                if (flags.contains("r")) {
                    recursive = true;
                }
                continue;
            }
            if (isSystemPath(a, ownPackage) || a.equals("/") || a.equals("/*")) {
                return "删除系统路径（rm " + a + "）";
            }
        }
        if (recursive) {
            return "递归删除（rm -r）";
        }
        return null;
    }

    private static String classifyDd(List<String> args, String ownPackage) {
        for (String a : args) {
            if (a.startsWith("of=")) {
                String target = a.substring(3);
                if (target.startsWith("/dev/") || isSystemPath(target, ownPackage)) {
                    return "dd 写块设备/系统路径（of=" + target + "）";
                }
            }
        }
        return null;
    }

    private static String classifyMount(List<String> args, String ownPackage) {
        if (args.isEmpty()) {
            return null; // bare `mount` just lists mounts
        }
        for (String a : args) {
            String low = a.toLowerCase(Locale.ROOT);
            if (low.contains("remount")) {
                return "重新挂载分区（mount remount）";
            }
        }
        for (String a : args) {
            if (isSystemPath(a, ownPackage)) {
                return "挂载到系统路径（mount " + a + "）";
            }
        }
        return null;
    }

    private static String classifyPm(List<String> args) {
        if (args.isEmpty()) {
            return null;
        }
        String sub = args.get(0).toLowerCase(Locale.ROOT);
        switch (sub) {
            case "uninstall":
                return "卸载应用（pm uninstall）";
            case "disable":
            case "disable-user":
            case "disable-until-used":
                return "禁用应用/组件（pm " + sub + "）";
            case "clear":
                return "清除应用数据（pm clear）";
            default:
                return null;
        }
    }

    private static String classifyIptables(List<String> args) {
        for (String a : args) {
            switch (a) {
                case "-F":
                case "--flush":
                case "-A":
                case "--append":
                case "-I":
                case "--insert":
                case "-D":
                case "--delete":
                case "-X":
                case "--delete-chain":
                case "-P":
                case "--policy":
                case "-R":
                case "--replace":
                case "-Z":
                case "--zero":
                    return "修改防火墙规则（iptables " + a + "）";
                default:
                    break;
            }
        }
        return null;
    }

    private static String classifyCopyTarget(String name, List<String> args, String ownPackage) {
        // The destination is the last non-flag argument (or -t's value).
        String dest = null;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            if (a.equals("-t") && i + 1 < args.size()) {
                dest = args.get(i + 1);
                i++;
            } else if (!a.startsWith("-")) {
                dest = a;
            }
        }
        if (dest != null && (isSystemPath(dest, ownPackage) || dest.startsWith("/dev/block"))) {
            return "写入系统路径（" + name + " → " + dest + "）";
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    static boolean isSystemPath(String path, String ownPackage) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        String p = path;
        if (ownPackage != null && !ownPackage.isEmpty()) {
            // Subpaths of the app's own data dir are routine workspace,
            // not system paths. The own root itself stays protected.
            String[] ownRoots = {
                    "/data/user/0/" + ownPackage,
                    "/data/data/" + ownPackage,
                    "/data/user_de/0/" + ownPackage,
            };
            for (String root : ownRoots) {
                if (p.startsWith(root + "/")) {
                    return false;
                }
            }
        }
        if (p.equals("/") || p.equals("/*")) {
            return true;
        }
        for (String prefix : SYSTEM_PATHS) {
            if (p.equals(prefix) || p.startsWith(prefix + "/")) {
                return true;
            }
        }
        return false;
    }

    private static String basename(String token) {
        int slash = token.lastIndexOf('/');
        String base = slash >= 0 ? token.substring(slash + 1) : token;
        return base.toLowerCase(Locale.ROOT);
    }

    private static String joinFrom(List<String> tokens, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < tokens.size(); i++) {
            if (i > from) {
                sb.append(' ');
            }
            sb.append(tokens.get(i));
        }
        return sb.toString();
    }
}
