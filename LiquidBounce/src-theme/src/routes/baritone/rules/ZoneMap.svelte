<script lang="ts">
    import {onMount} from "svelte";
    import {getMap, getZones, type FoundZone, type MapView, type Zone} from "../../../integration/baritoneRules";

    interface Props {
        zones: Zone[];
        dimension: string;
    }

    let {zones, dimension}: Props = $props();

    const SIZE = 300;
    const RANGE = 128;

    let canvas: HTMLCanvasElement | undefined = $state();
    let map = $state<MapView | null>(null);
    let evaluated = $state<FoundZone[]>([]);

    const COLOURS = {forbid: "239, 68, 68", avoid: "245, 158, 11", evaluated: "59, 130, 246"};

    function draw() {
        const ctx = canvas?.getContext("2d");
        if (!ctx) return;
        ctx.clearRect(0, 0, SIZE, SIZE);
        ctx.fillStyle = "rgba(0, 0, 0, 0.35)";
        ctx.fillRect(0, 0, SIZE, SIZE);
        const centre = map?.player;
        if (!centre) return;
        const scale = SIZE / (RANGE * 2);
        const sx = (x: number) => (x - centre.x) * scale + SIZE / 2;
        const sz = (z: number) => (z - centre.z) * scale + SIZE / 2;

        const shape = (z: Zone, rgb: string) => {
            ctx.fillStyle = `rgba(${rgb}, 0.25)`;
            ctx.strokeStyle = `rgba(${rgb}, 0.9)`;
            ctx.beginPath();
            if (z.shape === "SPHERE") {
                ctx.arc(sx((z.minX + z.maxX + 1) / 2), sz((z.minZ + z.maxZ + 1) / 2), z.radius * scale, 0, Math.PI * 2);
            } else {
                ctx.rect(sx(z.minX), sz(z.minZ), (z.maxX - z.minX + 1) * scale, (z.maxZ - z.minZ + 1) * scale);
            }
            ctx.fill();
            ctx.stroke();
        };
        for (const f of evaluated) shape(f.zone, f.zone.mode === "FORBID" ? COLOURS.forbid : COLOURS.evaluated);
        for (const z of zones) {
            if (z.enabled && z.dimension === dimension) shape(z, z.mode === "FORBID" ? COLOURS.forbid : COLOURS.avoid);
        }

        if (map && map.path.length > 1) {
            ctx.strokeStyle = "rgba(16, 185, 129, 0.95)";
            ctx.lineWidth = 2;
            ctx.beginPath();
            map.path.forEach((p, i) => i === 0 ? ctx.moveTo(sx(p.x + 0.5), sz(p.z + 0.5)) : ctx.lineTo(sx(p.x + 0.5), sz(p.z + 0.5)));
            ctx.stroke();
            ctx.lineWidth = 1;
        }

        ctx.font = "10px sans-serif";
        for (const p of map?.players ?? []) {
            ctx.fillStyle = p.friend ? "#34d399" : "#f87171";
            ctx.beginPath();
            ctx.arc(sx(p.x), sz(p.z), 3, 0, Math.PI * 2);
            ctx.fill();
            ctx.fillText(p.name, sx(p.x) + 5, sz(p.z) + 3);
        }
        ctx.fillStyle = "#fff";
        ctx.beginPath();
        ctx.arc(SIZE / 2, SIZE / 2, 4, 0, Math.PI * 2);
        ctx.fill();
    }

    async function refresh() {
        map = await getMap();
        evaluated = (await getZones())?.found ?? [];
    }

    $effect(() => {
        // Redraw whenever the data or the profile's zones change
        void [map, evaluated, zones.map(z => `${z.id}${z.enabled}${z.mode}`).join()];
        draw();
    });

    onMount(() => {
        refresh();
        const poll = setInterval(refresh, 1000);
        return () => clearInterval(poll);
    });
</script>

<div class="map">
    <h4>Map (±{RANGE} blocks)</h4>
    <canvas bind:this={canvas} width={SIZE} height={SIZE} data-test="zone-map"></canvas>
    <div class="legend">
        <span><i style="background: rgb({COLOURS.forbid})"></i>forbidden</span>
        <span><i style="background: rgb({COLOURS.avoid})"></i>avoided</span>
        <span><i style="background: rgb({COLOURS.evaluated})"></i>evaluated</span>
        <span><i style="background: #10b981"></i>route</span>
    </div>
</div>

<style lang="scss">
  .map { display: flex; flex-direction: column; align-items: flex-start; }
  canvas { border-radius: 8px; border: 1px solid rgba(255, 255, 255, 0.08); max-width: 100%; }

  .legend {
    display: flex;
    flex-wrap: wrap;
    gap: 10px;
    margin-top: 6px;
    font-size: 11px;
    color: rgba(255, 255, 255, 0.6);

    i { display: inline-block; width: 9px; height: 9px; border-radius: 2px; margin-right: 4px; }
  }
</style>
