<script lang="ts">
    import {fly} from "svelte/transition";
    import {notification, type TNotification} from "./notification_store";
    import {onMount} from "svelte";

    interface NotificationWithId {
        notification: TNotification;
        id: number;
    }

    let notifications: NotificationWithId[] = [];

    onMount(() => {
       notifications = [];
    });

    notification.subscribe((v) => {
        if (!v) {
            return;
        }
        const id = Date.now();
        const n = {
            notification: v,
            id
        };
        notifications = [...notifications, n];
        setTimeout(() => {
            notifications = notifications.filter(n => n.id !== id);
        }, (v?.delay ?? 3) * 1000);
    });
</script>

<div class="notifications">
    {#each notifications as n (n.id)}
        <div class="notification" transition:fly|global={{duration: 500, y: -100}}>
            <div class="icon" class:error={n.notification.error}>
                <img src="img/hud/notification/icon-info.svg" alt="info">
            </div>
            <div class="title">{n.notification.title}</div>
            <div class="message">{n.notification.message}</div>
        </div>
    {/each}
</div>

<style lang="scss">

  .notifications {
    display: grid;
    grid-template-columns: 1fr;
  }

  .notification {
    grid-row-start: 1;
    grid-column-start: 1;
    background: linear-gradient(
      135deg,
      color-mix(in srgb, color-mix(in srgb, var(--menu-base-color) 78%, #241242) 82%, transparent),
      var(--menu-header-notification-background-color)
    );
    border: 1px solid var(--glass-border-color);
    box-shadow:
      0 10px 28px var(--glass-shadow-color),
      inset 0 1px 0 var(--glass-highlight-color);
    border-radius: var(--glass-radius-md, 10px);
    display: grid;
    grid-template-areas:
        "a b"
        "a c";
    grid-template-columns: max-content 1fr;
    overflow: hidden;
    padding-right: 16px;
    min-width: 350px;

    .title {
      color: var(--menu-text-color);
      font-weight: 600;
      font-size: 16px;
      letter-spacing: var(--tracking-display, -0.02em);
      grid-area: b;
      align-self: flex-end;
    }

    .message {
      color: var(--menu-text-dimmed-color);
      font-weight: 400;
      font-size: 13.5px;
      grid-area: c;
    }

    .icon {
      grid-area: a;
      height: 58px;
      width: 58px;
      background-color: color-mix(in srgb, var(--menu-header-notification-icon-background-color) 84%, #140826);
      display: flex;
      align-items: center;
      justify-content: center;
      margin-right: 14px;

      img {
        width: 24px;
        height: 24px;
        object-fit: contain;
      }

      &.error {
        background-color: var(--menu-header-notification-icon-error-background-color);
      }
    }
  }
</style>