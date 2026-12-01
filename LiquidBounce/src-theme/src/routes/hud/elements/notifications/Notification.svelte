<script lang="ts">
    export let title: string;
    export let message: string;
    export let severity: string;

    $: severityClass = severity.toString().toLowerCase();
</script>

<div class="notification {severityClass}">
    <div class="icon {severityClass}"></div>
    <div class="title">{title}</div>
    <div class="message">{message}</div>
</div>

<style lang="scss">
  .notification {
    --severity-accent: var(--notification-info-color);
    position: relative;
    display: grid;
    grid-template-areas:
      "a b"
      "a c";
    grid-template-columns: max-content 1fr;
    column-gap: 11px;
    row-gap: 1px;
    background: var(--hud-glass-background);
    border: 1px solid var(--glass-border-color);
    border-radius: var(--glass-radius-md, 10px);
    box-shadow:
      0 8px 24px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    width: 304px;
    overflow: hidden;
    padding: 10px 12px 10px 13px;
    margin-bottom: 10px;

    &::before {
      content: "";
      position: absolute;
      left: 0;
      top: 0;
      bottom: 0;
      width: 3px;
      background-color: var(--severity-accent);
      box-shadow: 0 0 8px color-mix(in srgb, var(--severity-accent) 60%, transparent);
    }

    &.success,
    &.enabled {
      --severity-accent: var(--notification-success-color);
    }

    &.error,
    &.disabled {
      --severity-accent: var(--notification-error-color);
    }
  }

  .icon {
    height: 38px;
    width: 38px;
    background-position: center;
    background-repeat: no-repeat;
    border-radius: var(--glass-radius-sm, 8px);
    border: 1px solid rgba(255, 255, 255, 0.1);
    grid-area: a;
    align-self: center;
    transition: background-color 0.2s ease;
    position: relative;
    background-image: url("/img/hud/notification/icon-toggle.svg");
    background-size: 18px 10px;

    &.success,
    &.error,
    &.info {
      background-size: 16px 16px;
    }

    &.success {
      background-color: color-mix(in srgb, var(--notification-success-color) 82%, #0b0614);
      background-image: url("/img/hud/notification/icon-success.svg");
    }

    &.error {
      background-color: color-mix(in srgb, var(--notification-error-color) 82%, #0b0614);
      background-image: url("/img/hud/notification/icon-error.svg");
    }

    &.info {
      background-color: color-mix(in srgb, var(--notification-info-color) 82%, #0b0614);
      background-image: url("/img/hud/notification/icon-info.svg");
    }

    &.disabled,
    &.enabled {
      &::after {
        content: "";
        position: absolute;
        height: 10px;
        width: 10px;
        border-radius: 5px;
        top: 50%;
        transform: translate(-50%, -50%);
        background: var(--notification-toggle-knob-color);
        transition: left 0.2s ease-out;
      }
    }

    &.enabled {
      background-color: color-mix(in srgb, var(--notification-success-color) 82%, #0b0614);

      &::after {
        left: 62%;
      }
    }

    &.disabled {
      background-color: color-mix(in srgb, var(--notification-error-color) 82%, #0b0614);

      &::after {
        left: 38%;
      }
    }
  }

  .title {
    grid-area: b;
    align-self: end;
    font-size: 13.5px;
    color: var(--notification-title-color);
    font-weight: 600;
    letter-spacing: -0.01em;
  }

  .message {
    grid-area: c;
    align-self: start;
    font-size: 12px;
    color: var(--notification-message-color);
    line-height: 1.3;
  }
</style>
