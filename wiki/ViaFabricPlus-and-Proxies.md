# ViaFabricPlus & Proxy Manager

MeteorBounce integrates **ViaFabricPlus** (cross-version protocol translation) and a built-in **SOCKS4 / SOCKS5 / HTTP Proxy Manager** directly into the Cosmic Console UI, `ServerContext`, OpSec guardrails, and Split Client.

---

## ViaFabricPlus Integration (`4.6.1+`)

When **ViaFabricPlus 4.6.1 or newer** is installed alongside MeteorBounce (installable via **ClickGUI → Global Settings → Companion Mods** or manually in `mods/`), MeteorBounce automatically activates deep protocol integration:

### Global & Per-Server Protocol Controls
- **ClickGUI → Global Settings → ViaFabricPlus:** View the live active protocol badge (Native, Translated, or Bedrock), choose a global target version (`Auto Detect`, `Bedrock`, standard releases, or opt-in legacy versions), and search/edit ViaFabricPlus setting groups directly inside the Cosmic Console.
- **Per-Server Protocol Pinning (Multiplayer Screen):** Pin individual servers in the Add / Edit Server modal to `Global Default`, `Auto Detect`, `Bedrock`, or any specific Java version (such as `1.8.x` or `1.20.4`). Pinned protocol badges appear on server rows and propagate automatically when spawning a Split Client alt to that server.

### Automatic Protocol Safety Modules
- **`ProtocolAutoAdapter`:** Tracks the live translated protocol era (`MODERN`, `POST_COMBAT`, `LEGACY`, `BEDROCK`) inside `ServerContext` and automatically yields **Tungsten** ground movement back to Baritone when server physics differ materially from MC 26.2 (e.g., legacy pre-1.13 movement/swimming or Bedrock translation).
- **`ProtocolCompatGuard`:** Warns about unsupported modern items, enchantments, and status effects on older server protocols, clamps outgoing chat lengths to the active protocol limit, and blocks incompatible commands before they trigger server kicks.

---

## Built-In Proxy Manager (`SOCKS4` / `SOCKS5` / `HTTP`)

Open **Proxy Manager** from the Title Screen, Multiplayer Screen, or **Split Client → Proxies**:

- **Supported Types:** `SOCKS5`, `SOCKS4`, and `HTTP` proxies with optional authentication, favorites, search, country/type filtering, and live latency/country checks.
- **Remote DNS Resolution:** Routes hostname lookups through the proxy when supported so local ISP DNS resolvers do not leak target server addresses.
- **Auth Forwarding (`forwardAuthentication`) & Fail-Closed Guard:**
  - When enabled, Mojang session authentication (`/session/minecraft/join`) is also routed through the selected proxy.
  - **Fail-Closed Safety:** Because `SOCKS4` and authenticated `SOCKS5` cannot safely tunnel Mojang HTTPS session requests in Java's HTTP client stack, MeteorBounce **fails closed** and aborts the join rather than silently leaking your home IP. Use an `HTTP` proxy, an unauthenticated `SOCKS5` proxy, or disable `forwardAuthentication`.
- **Official Account Advisories:** Displays an amber advisory when connecting with an official Microsoft/Session account over a proxy (or running dual official accounts in Split Client without separate auth-forwarded proxies).
- **Zero Credential Leakage:** Proxy usernames and passwords are redacted across UI labels, logs, `ServerContext`, REST responses, and MCP telemetry (`getServerContext` / `getSplitStatus`).
