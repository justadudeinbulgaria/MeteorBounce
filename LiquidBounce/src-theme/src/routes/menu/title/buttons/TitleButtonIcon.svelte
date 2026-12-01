<script lang="ts">
    export let icon: string;
    export let size: number | undefined = undefined;

    $: iconPath = `img/menu/icon-${icon}.svg`;
    $: sizeStyle = size ? `width: ${size}px; height: ${size}px;` : "";
</script>

<span
        class="title-button-icon"
        aria-hidden="true"
        style={`mask-image: url('${location.origin}${location.pathname}/${iconPath}'); ${sizeStyle}`}
>
    <img class="title-button-icon-size" style={sizeStyle} src={iconPath} alt="" />
</span>

<style>
    .title-button-icon {
        display: inline-block;
        flex-shrink: 0;
        background-color: currentColor;
        mask-position: center;
        mask-repeat: no-repeat;
        mask-size: contain;
    }

    .title-button-icon-size {
        display: block;
        visibility: hidden;
    }
</style>
