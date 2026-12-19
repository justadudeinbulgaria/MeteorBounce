# Split Client (Solo Multiboxing)

**Split Client** brings PlayStation-style split-screen solo multiboxing directly into MeteorBounce: launch an isolated Secondary JVM (`P2`) mid-session, tile both GLFW windows automatically, share your singleplayer world over loopback LAN or join the same multiplayer server, and delegate companion tasks without leaving your primary viewport (`P1`).

> **Design Principle:** Split Client uses genuine isolated game processes and autonomous Baritone/Tungsten goal delegation (`Follow Me`, `Come Here`, `Hold`, `.b` / `.goal` commands) — **never** tick-identical raw input mirroring.

---

## Launching & Window Tiling

Open the **Split Client** console from the **Title Screen**, **Multiplayer Screen**, **ClickGUI → Global Settings → Split Client**, or via **`.mb split gui`**:

- **GLFW Tiling Presets:**
  - `50/50 Side-by-Side`
  - `50/50 Top/Bottom`
  - `70/30 Main + Alt`
- **Window Options:** `Swap Halves`, `Borderless`, `Focus-Follows-Audio` (automatically mutes the unfocused instance), and Alt JVM heap sizing (`2G`, `3G`, `4G`, `6G`).
- **Interactive Focus-Swap Hotkey:**
  - Default key is **Right Alt** (`key.keyboard.right.alt`).
  - Click the **`Swap: <Key>`** button in the Split Client header to capture any new key directly (`Esc` cancels, `Backspace` unbinds), or run `.mb split bind <key>`.
  - Focus transfer buttons automatically adapt by role (**`Focus Alt`** on `P1`, **`Focus Main`** on `P2`).

---

## Identity, Proxy Isolation & Loopback Security

- **Account Modes:** Choose **Quick Offline / Cracked** (`3–16` chars, automatically preventing duplicates of `P1`) or any other **Saved Alt** from Alt Manager (`P1`'s active account is automatically excluded).
- **Zero CLI Secrets:** Bootstrap account tokens and proxy configuration are passed over an authenticated `127.0.0.1` loopback handshake in memory — never via JVM command-line arguments.
- **Per-Alt Proxy & OpSec Advisories:** Assign an independent proxy from **Proxy Manager** to `P2`. If both `P1` and `P2` use official Microsoft/Session accounts without separate auth-forwarded proxies, Split Client shows an amber **IP-Correlation Advisory**; incompatible fail-closed proxy configurations (`SOCKS4` or authenticated `SOCKS5` with Auth Forwarding) block launch before leaking your IP.
- **Auto-Join & ServerAuthVault:** Optionally auto-joins your active multiplayer server (preserving ViaFabricPlus per-server protocol pins) or opens your singleplayer world on loopback LAN, and can auto-login `P2` through Primary's encrypted `ServerAuthVault`.
- **Manual Pairing Fallback:** Expand **Pair Existing Window** to generate a single-use 5-minute pairing code and attach an already-running MeteorBounce window.

---

## Live Companion Controls & `.mb split` CLI

Once linked (`5 Hz` live telemetry showing vitals, coordinates, dimension, distance, proxy/protocol, and focus state), control `P2` from the UI or chat:

| Command | Action |
| :--- | :--- |
| `.mb split status` / `.mb split gui` | Inspect live link state or open the Split Client screen |
| `.mb split launch ...` | Launch Secondary alt with configured layout/account |
| `.mb split layout <side\|stack\|main70>` | Switch window tiling preset live |
| `.mb split swap` | Transfer OS focus cleanly between `P1` and `P2` |
| `.mb split bind <key>` | Rebind the focus-swap hotkey |
| `.mb split join` / `.mb split login` | Join Primary's current server/LAN world or run Vault Login |
| `.mb split follow [radius]` | Follow Primary smoothly (`GoalNear` radius parity across Baritone & Tungsten) |
| `.mb split come` / `.mb split hold` / `.mb split stop` | Summon alt to your block, hold position, or cancel all companion tasks |
| `.mb split baritone <cmd>` / `.mb split toggle <mod>` / `.mb split say <msg>` | Delegate a Baritone command, toggle a non-protected module, or send chat |
| `.mb split pair` / `.mb split close` | Generate manual pair code or close Secondary & restore Primary window |

### OpSec & AI Agent (MCP) Integration
- **Hardened Anti-Cheat Lock:** When `P2` is connected to a Hardened-AC server, automated movement, chat, and non-passive module toggles are refused with `LOCKED_BY_OPSEC` (protected modules `OpSec` and `SelfDestruct` can never be toggled remotely).
- **MCP Tools:** AI agents running with MCP enabled can read sanitized companion state via `getSplitStatus` (`OBSERVE`, omitting pairing codes, PIDs, proxy endpoints, and logs) and send allowlisted navigation commands (`FOLLOW_MAIN`, `COME_HERE`, `HOLD_POSITION`, `STOP_ALL`, `FOCUS_SWAP`) via `dispatchSplitCommand` (`NAVIGATION`, gated by pause and `OpSecHardenedLock`).
