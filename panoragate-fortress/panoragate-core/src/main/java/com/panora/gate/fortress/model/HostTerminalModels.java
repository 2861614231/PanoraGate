package com.panora.gate.fortress.model;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

public final class HostTerminalModels {
    private HostTerminalModels() { }

    public record Preference(String item, String value) { }
    public record Target(String endpointId, String ipId) { }
    public record Recent(String endpointId, String ipId, Instant connectedAt) { }
    public record Snippet(String id, String name, String group, String command) { }
    public record SnippetWrite(@NotBlank @Size(max=80) String name, @NotNull @Size(max=80) String group,
            @NotBlank @Size(max=8192) String command) { }

    public record Interaction(@NotNull @Min(0) @Max(10000) Integer scrollback, @NotNull Boolean fastScroll,
            @NotNull Boolean altClickMovesCursor, @NotNull Boolean rightClickSelectsWord,
            @NotNull Boolean selectionChangeCopy, @NotNull Boolean copyAutoTrim, @NotNull Boolean enableUnicode) { }
    public record Theme(@NotNull @Pattern(regexp="dark|light|solarized|nord|dracula") String theme) { }
    public record Display(@NotBlank @Size(max=80) String fontFamily, @NotNull @Min(10) @Max(36) Integer fontSize,
            @NotNull @DecimalMin("1") @DecimalMax("2") Double lineHeight,
            @NotNull @Min(0) @Max(5) Integer letterSpacing, @NotNull @Pattern(regexp="normal|bold|300|500|600|700") String fontWeight,
            @NotNull @Pattern(regexp="normal|bold|300|500|600|700") String fontWeightBold,
            @NotNull @Pattern(regexp="block|bar|underline") String cursorStyle, @NotNull Boolean cursorBlink,
            @NotNull Boolean showStatus, @NotNull @Size(max=2) List<@NotNull @Pattern(regexp="search|disconnect") String> toolbarActions) { }
    public record Shortcuts(@NotNull Boolean shortcutsEnabled, @NotNull @Valid Keys shortcuts) { }
    public record Keys(@NotNull @Pattern(regexp=CHORD) String search, @NotNull @Pattern(regexp=CHORD) String snippets,
            @NotNull @Pattern(regexp=CHORD) String fullscreen, @NotNull @Pattern(regexp=CHORD) String screenshot) {
        private static final String CHORD = "(?:(?:Ctrl|Meta)\\+Shift\\+[A-Z])?";
    }
}
