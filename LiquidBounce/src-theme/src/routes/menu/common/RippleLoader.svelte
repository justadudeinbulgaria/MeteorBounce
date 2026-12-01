<script lang="ts">
  const { size = 80 } = $props();
</script>

<div
  class="mb-ripple"
  style="--size: {size}px; --position: calc(var(--size) * 9 / 20); --small-size: calc(var(--size) / 10);"
>
  <div class="wave"></div>
  <div class="wave delay"></div>
  <span class="meteor-core"></span>
</div>

<style lang="scss">
  .mb-ripple {
    display: inline-block;
    position: relative;
    width: var(--size);
    height: var(--size);
    color: var(--accent-color, #8641d9);
  }

  .mb-ripple .wave {
    box-sizing: border-box;
    position: absolute;
    border: 3.5px solid currentColor;
    opacity: 1;
    border-radius: 50%;
    box-shadow: 0 0 10px rgba(134, 65, 217, 0.55);
    animation: mb-ripple 1.05s cubic-bezier(0, 0.2, 0.8, 1) infinite;
  }

  .mb-ripple .wave.delay {
    border-color: rgba(200, 140, 255, 0.88);
    animation-delay: -0.52s;
  }

  .meteor-core {
    position: absolute;
    top: 50%;
    left: 50%;
    width: calc(var(--size) * 0.22);
    height: calc(var(--size) * 0.22);
    transform: translate(-50%, -50%) rotate(45deg);
    background: radial-gradient(circle, #fff2ec 0%, #ff4d42 58%, #d91c24 100%);
    clip-path: polygon(50% 0%, 62% 38%, 100% 50%, 62% 62%, 50% 100%, 38% 62%, 0% 50%, 38% 38%);
    filter: drop-shadow(0 0 6px #ff4d42);
    animation: mb-core-pulse 1.05s ease-in-out infinite;
  }

  @keyframes mb-ripple {
    0% {
      top: var(--position);
      left: var(--position);
      width: var(--small-size);
      height: var(--small-size);
      opacity: 0;
    }
    5% {
      top: var(--position);
      left: var(--position);
      width: var(--small-size);
      height: var(--small-size);
      opacity: 1;
    }
    100% {
      top: 0;
      left: 0;
      width: var(--size);
      height: var(--size);
      opacity: 0;
    }
  }

  @keyframes mb-core-pulse {
    0%, 100% {
      transform: translate(-50%, -50%) scale(0.88) rotate(0deg);
      opacity: 0.88;
    }
    50% {
      transform: translate(-50%, -50%) scale(1.14) rotate(45deg);
      opacity: 1;
    }
  }
</style>
