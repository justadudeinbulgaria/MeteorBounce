<script lang="ts">
    import ArmorStatus from "./ArmorStatus.svelte";
    import {listen} from "../../../../integration/ws.js";
    import type {PlayerData} from "../../../../integration/types";
    import {REST_BASE} from "../../../../integration/host";
    import {fly} from "svelte/transition";
    import HealthProgress from "./HealthProgress.svelte";
    import type {TargetChangeEvent} from "../../../../integration/events";

    let target: PlayerData | null = null;
    let visible = true;

    let hideTimeout: number;

    function startHideTimeout() {
        hideTimeout = setTimeout(() => {
            visible = false;
        }, 1000);
    }

    listen("targetChange", (data: TargetChangeEvent) => {
        target = data.target;
        visible = true;
        clearTimeout(hideTimeout);
        startHideTimeout();
    });

    startHideTimeout();
</script>

{#if visible && target != null}
    <div class="targethud" transition:fly={{ y: -10, duration: 200 }}>
        <div class="main-wrapper">
            <div class="avatar">
                <img src="{REST_BASE}/api/v1/client/resource/skin?uuid={target.uuid}" alt="avatar" />
            </div>
    
            <div class="name">{target.username}</div>
            <div class="health-stats">
                <div class="stat">
                    <div class="value">{Math.floor(target.actualHealth)}</div>
                    <img
                            class="icon"
                            src="img/hud/targethud/icon-health.svg"
                            alt="health"
                    />
                </div>
                {#if target.absorption > 0}
                    <div class="stat">
                        <div class="value">{Math.floor(target.absorption)}</div>
                        <img
                                class="icon"
                                src="img/hud/targethud/icon-absorption.svg"
                                alt="absorption"
                        />
                    </div>
                {/if}
                <div class="stat">
                    <div class="value">{Math.floor(target.armor)}</div>
                    <img
                            class="icon"
                            src="img/hud/targethud/icon-armor.svg"
                            alt="armor"
                    />
                </div>
            </div>
            <div class="armor-stats">
                {#if target.armorItems[3].count > 0}
                    <ArmorStatus itemStack={target.armorItems[3]} />
                {/if}
                {#if target.armorItems[2].count > 0}
                    <ArmorStatus itemStack={target.armorItems[2]} />
                {/if}
                {#if target.armorItems[1].count > 0}
                    <ArmorStatus itemStack={target.armorItems[1]} />
                {/if}
                {#if target.armorItems[0].count > 0}
                    <ArmorStatus itemStack={target.armorItems[0]} />
                {/if}
            </div>
        </div>    
        
        <HealthProgress maxHealth={target.maxHealth + target.absorption} health={target.actualHealth + target.absorption} />
    </div>
{/if}

<style lang="scss">

    .targethud {
        background: var(--hud-glass-background);
        border: 1px solid var(--glass-border-color);
        border-radius: var(--glass-radius-lg, 12px);
        box-shadow:
            0 10px 28px var(--glass-shadow-color),
            inset 0 1px 0 var(--glass-highlight-color);
        overflow: hidden;
    }

    .main-wrapper {
        display: grid;
        grid-template-areas:
            "a b d"
            "a c d";
        column-gap: 12px;
        row-gap: 4px;
        padding: 12px 14px 10px;
    }

    .name {
        grid-area: b;
        color: var(--targethud-text-color);
        font-size: 15px;
        font-weight: 600;
        letter-spacing: var(--tracking-display, -0.02em);
        align-self: flex-end;
    }

    .health-stats {
        grid-area: c;
        display: flex;
        align-items: center;
        column-gap: 10px;

        .stat {
            display: inline-flex;
            align-items: center;
            gap: 4px;

            .value {
                color: var(--targethud-text-dimmed-color);
                font-size: 13px;
                font-weight: 600;
                font-variant-numeric: tabular-nums;
                min-width: 16px;
                display: inline-block;
            }

            .icon {
                width: 13px;
                height: 13px;
                object-fit: contain;
            }
        }
    }

    .armor-stats {
        grid-area: d;
        display: flex;
        align-items: center;
        column-gap: 8px;
        padding-left: 6px;
    }

    .avatar {
        grid-area: a;
        height: 50px;
        width: 50px;
        position: relative;
        image-rendering: pixelated;
        background-image: url("/img/steve.png");
        background-repeat: no-repeat;
        background-size: cover;
        border-radius: var(--glass-radius-sm, 8px);
        box-shadow:
            0 0 0 1.5px var(--glass-border-color),
            0 4px 12px rgba(0, 0, 0, 0.4);
        overflow: hidden;

        img {
            position: absolute;
            scale: 6.25;
            left: 118px;
            top: 118px;
        }
    }
</style>
