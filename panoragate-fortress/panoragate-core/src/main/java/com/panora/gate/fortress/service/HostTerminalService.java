package com.panora.gate.fortress.service;

import com.panora.gate.fortress.mapper.HostTerminalMapper;
import com.panora.gate.fortress.model.HostTerminalModels.*;
import jakarta.validation.Validator;
import java.util.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
public class HostTerminalService {
    private static final Map<String, Class<?>> ITEMS = Map.of(
            "interaction", Interaction.class, "theme", Theme.class, "display", Display.class, "shortcuts", Shortcuts.class);
    private final HostTerminalMapper mapper;
    private final FortressAccessService access;
    private final Validator validator;
    private final JsonMapper json = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).build();

    public HostTerminalService(HostTerminalMapper mapper, FortressAccessService access, Validator validator) {
        this.mapper = mapper;
        this.access = access;
        this.validator = validator;
    }

    public Map<String, JsonNode> preferences(Long userId) {
        var result = new LinkedHashMap<String, JsonNode>();
        for (var item : mapper.preferences(userId)) result.put(item.item(), json.readTree(item.value()));
        return result;
    }

    public void savePreference(Long userId, String item, JsonNode value) {
        var type = ITEMS.get(item);
        if (type == null || value == null || !value.isObject()) throw invalidPreference();
        Object parsed;
        try { parsed = json.treeToValue(value, type); }
        catch (RuntimeException exception) { throw invalidPreference(); }
        if (!validator.validate(parsed).isEmpty()) throw invalidPreference();
        if (parsed instanceof Shortcuts setting) {
            var keys = setting.shortcuts();
            var assigned = new HashSet<String>();
            for (var key : List.of(keys.search(), keys.snippets(), keys.fullscreen(), keys.screenshot())) {
                if (!key.isEmpty() && !assigned.add(key)) throw FortressException.invalid("快捷键不可重复");
            }
        }
        mapper.savePreference(userId, item, json.writeValueAsString(parsed));
    }

    public List<Snippet> snippets(Long userId) { return mapper.snippets(userId); }

    public Snippet createSnippet(Long userId, SnippetWrite form) {
        var snippet = snippet(UUID.randomUUID().toString(), form);
        mapper.insertSnippet(userId, snippet);
        return snippet;
    }

    public Snippet updateSnippet(Long userId, String id, SnippetWrite form) {
        var snippet = snippet(id, form);
        if (mapper.updateSnippet(userId, snippet) == 0) throw FortressException.missing();
        return snippet;
    }

    public void deleteSnippet(Long userId, String id) {
        if (mapper.deleteSnippet(userId, id) == 0) throw FortressException.missing();
    }

    public List<Target> favorites(Long userId) { return mapper.favorites(userId); }

    public void addFavorite(Long userId, String endpointId, String ipId) {
        var target = access.resolve(userId, endpointId, ipId);
        mapper.addFavorite(userId, target.getFortressEndpointId(), target.getFortressAssetIpId());
    }

    public void deleteFavorite(Long userId, String endpointId, String ipId) { mapper.deleteFavorite(userId, endpointId, ipId); }

    public List<Recent> recent(Long userId) { return mapper.recent(userId); }

    private static Snippet snippet(String id, SnippetWrite form) {
        return new Snippet(id, form.name().strip(), form.group().strip(), form.command());
    }

    private static FortressException invalidPreference() { return FortressException.invalid("无效的终端偏好设置"); }
}
