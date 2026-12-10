<template>
  <div class="terminal-connection-dialog-layer"></div>
</template>

<style>
.host-terminal .terminal-connection-dialog-layer {
  color-scheme: dark;
  --pg-surface: var(--color-bg-2);
  --pg-subtle: var(--color-fill-1);
  --pg-text: var(--color-text-1);
  --pg-muted: var(--color-text-3);
  --pg-border: var(--color-border);
  --pg-hover: var(--color-fill-2);
  --pg-accent-soft: var(--color-primary-light-1);
  --el-color-primary: var(--workspace-accent);
  --el-color-primary-light-3: color-mix(in srgb, var(--workspace-accent) 80%, var(--pg-text));
  --el-color-primary-light-5: var(--color-primary-light-3);
  --el-color-primary-light-7: color-mix(in srgb, var(--workspace-accent) 25%, var(--pg-surface));
  --el-color-primary-light-8: color-mix(in srgb, var(--workspace-accent) 18%, var(--pg-surface));
  --el-color-primary-light-9: var(--pg-accent-soft);
  --el-color-primary-dark-2: color-mix(in srgb, var(--workspace-accent) 86%, var(--pg-surface));
  --el-bg-color: var(--pg-surface);
  --el-bg-color-overlay: var(--color-bg-popup);
  --el-bg-color-page: var(--workspace-surface);
  --el-fill-color-blank: var(--pg-surface);
  --el-fill-color-light: var(--color-fill-2);
  --el-fill-color-lighter: var(--color-fill-1);
  --el-fill-color: var(--color-fill-3);
  --el-fill-color-dark: var(--color-fill-4);
  --el-border-color: var(--pg-border);
  --el-border-color-light: var(--pg-border);
  --el-border-color-lighter: var(--pg-border);
  --el-border-color-extra-light: var(--color-fill-1);
  --el-border-color-hover: var(--color-text-4);
  --el-border: var(--el-border-width) var(--el-border-style) var(--el-border-color);
  --el-text-color-primary: var(--pg-text);
  --el-text-color-regular: var(--color-text-2);
  --el-text-color-secondary: var(--pg-muted);
  --el-text-color-placeholder: var(--pg-muted);
  --el-text-color-disabled: var(--pg-muted);
  --el-disabled-bg-color: var(--pg-subtle);
  --el-disabled-border-color: var(--pg-border);
  --el-disabled-text-color: var(--el-text-color-disabled);
  --el-mask-color: rgb(0 0 0 / 55%);
  --terminal-button-text: #101522;
}

.host-terminal.workspace-light .terminal-connection-dialog-layer {
  color-scheme: light;
  --terminal-button-text: #fff;
}

.terminal-connection-dialog-layer .el-overlay {
  background: var(--el-mask-color);
}

.terminal-connection-dialog-layer .el-dialog__body {
  color: var(--el-text-color-regular);
}

.terminal-connection-dialog-layer .el-button--primary:not(.is-link, .is-plain, .is-text) {
  --el-button-text-color: var(--terminal-button-text);
  --el-button-hover-text-color: var(--terminal-button-text);
  --el-button-active-text-color: var(--terminal-button-text);
  --el-button-disabled-bg-color: var(--el-disabled-bg-color);
  --el-button-disabled-border-color: var(--el-disabled-border-color);
  --el-button-disabled-text-color: var(--el-disabled-text-color);
}

.terminal-connection-dialog-layer .el-radio-button {
  --el-radio-button-checked-text-color: var(--terminal-button-text);
}

.terminal-connection-dialog-layer .el-button.is-link.el-button--primary {
  --el-button-text-color: var(--el-color-primary);
  --el-button-hover-text-color: var(--el-color-primary-light-3);
  --el-button-active-text-color: var(--el-color-primary-dark-2);
}
</style>
