<div class="loader-wrapper" aria-hidden="true">
    <div class="mb-ring">
        <div class="arc"></div>
        <div class="arc trailing"></div>
        <div class="meteor-orbit">
            <span class="meteor-spark"></span>
        </div>
    </div>
</div>

<style lang="scss">
  .loader-wrapper {
    position: absolute;
    top: 50%;
    left: 15px;
    transform: translateY(-50%);
    width: 30px;
    height: 30px;
  }

  .mb-ring {
    position: relative;
    width: 30px;
    height: 30px;
  }

  .arc {
    box-sizing: border-box;
    position: absolute;
    inset: 3px;
    border-radius: 50%;
    border: 3px solid transparent;
    border-top-color: var(--accent-color, #8641d9);
    border-right-color: rgba(200, 140, 255, 0.72);
    animation: mb-spin 1.05s cubic-bezier(0.45, 0.05, 0.55, 0.95) infinite;
    filter: drop-shadow(0 0 4px rgba(134, 65, 217, 0.65));

    &.trailing {
      border-top-color: rgba(134, 65, 217, 0.35);
      border-right-color: transparent;
      animation-delay: -0.18s;
    }
  }

  .meteor-orbit {
    position: absolute;
    inset: 0;
    animation: mb-spin 1.05s linear infinite;
  }

  .meteor-spark {
    position: absolute;
    top: 1px;
    left: 50%;
    width: 6px;
    height: 6px;
    margin-left: -3px;
    border-radius: 50%;
    background: radial-gradient(circle, #fff2ec 0%, #ff4d42 55%, #d91c24 100%);
    box-shadow: 0 0 8px #ff4d42, 0 0 14px rgba(217, 28, 36, 0.75);
  }

  @keyframes mb-spin {
    0% {
      transform: rotate(0deg);
    }
    100% {
      transform: rotate(360deg);
    }
  }
</style>
