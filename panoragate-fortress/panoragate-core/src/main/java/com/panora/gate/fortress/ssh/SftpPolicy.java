package com.panora.gate.fortress.ssh;

import com.panora.gate.fortress.model.ResourceGrant;
import com.panora.gate.fortress.service.FortressException;
import java.util.*;

/** Never combine the path scope of one role with the operations of another. */
public record SftpPolicy(long id, String root, Set<Action> actions, List<String> exclusions) {
    public enum Action { LIST, DOWNLOAD, UPLOAD, MKDIR, RENAME, DELETE, OVERWRITE }
    public record Write(String root, Set<Action> actions, List<String> exclusions) { }

    public static ResourceGrant update(long role, long grant, Write request) {
        var row = new ResourceGrant();
        row.setId(grant);
        row.setRoleId(role);
        if (request.root() == null) return row;
        var actions = request.actions();
        var denied = request.exclusions() == null ? List.<String>of() : request.exclusions();
        if (actions == null || actions.stream().anyMatch(Objects::isNull) || !actions.contains(Action.LIST) || denied.size() > 12
                || actions.contains(Action.OVERWRITE) && !actions.contains(Action.UPLOAD))
            throw FortressException.invalid("文件授权必须包含浏览，覆盖必须同时允许上传");
        String root = path(request.root());
        for (String item : denied) {
            if (!below(path(item), root)) throw FortressException.invalid("排除路径必须位于授权目录内");
        }
        row.setSftpRoot(root);
        row.setSftpActions(String.join(",",actions.stream().map(Enum::name).sorted().toList()));
        row.setSftpExclusions(String.join("\n",denied));
        return row;
    }
    public static SftpPolicy from(ResourceGrant row) {
        var actions = EnumSet.noneOf(Action.class);
        for (String name : row.getSftpActions().split(",")) actions.add(Action.valueOf(name));
        return new SftpPolicy(row.getId(),path(row.getSftpRoot()),Set.copyOf(actions),
                Objects.requireNonNullElse(row.getSftpExclusions(),"").lines().toList());
    }
    private static boolean below(String name, String parent) {
        return !name.equals(parent) && name.startsWith(parent.equals("/") ? "/" : parent + "/");
    }
    public boolean visible(String name) {
        return (root.equals(name) || below(name,root)) && exclusions.stream().noneMatch(p -> p.equals(name) || below(name,p));
    }
    public void check(Action action, String name) {
        path(name);
        if (!actions.contains(action) || !visible(name) || (action != Action.LIST && name.equals(root))
                || ((action == Action.RENAME || action == Action.DELETE) && exclusions.stream().anyMatch(p -> below(p,name))))
            throw new FortressException(403,"文件操作或路径未获授权");
    }
    public static String path(String value) {
        if (value == null || value.length() > 1024 || !value.startsWith("/") || value.indexOf('\\') >= 0
                || value.chars().anyMatch(Character::isISOControl)) throw FortressException.invalid("远程路径无效");
        if (!value.equals("/")) for (String part : value.substring(1).split("/",-1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..") || part.startsWith(".panoragate-"))
                throw FortressException.invalid("请使用规范的绝对路径，不支持相对路径或传输临时文件");
        }
        return value;
    }
}
