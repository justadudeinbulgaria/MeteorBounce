# Add-ons & Scripts

MeteorBounce loads three kinds of JAR add-ons at startup (restart after adding or removing a jar),
plus lightweight hot-reloadable JavaScript scripts that reload without restarting. Run `.mb addons`
in chat or query `GET /api/v1/client/addons` to inspect loaded add-ons and any isolated load
failures.

| Kind | Where to put the jar | Recognised by |
|---|---|---|
| LiquidBounce add-on | `.minecraft/mods/` | a `liquidbounce` entrypoint in `fabric.mod.json` |
| Meteor add-on | `.minecraft/mods/` or `.minecraft/meteor-addons/` | a `meteor` entrypoint in `fabric.mod.json` |
| Wurst add-on | `.minecraft/mods/` or `.minecraft/wurst-addons/` | a `wurst` entrypoint in `fabric.mod.json` |

MeteorBounce declares `"provides": ["meteor-client", "wurst"]` in its `fabric.mod.json`, so
standard Fabric Meteor and Wurst add-ons that declare `"depends": { "meteor-client": "*" }` or
`"depends": { "wurst": "*" }` can be dropped directly into `.minecraft/mods/`. The dedicated
`meteor-addons/` and `wurst-addons/` folders remain available when you want to keep add-ons out of
`mods/`. If the same add-on jar is present in both `mods/` and a folder directory, MeteorBounce
deduplicates it by mod `id` and entrypoint class name so it never loads twice.

Add-ons run with the same access as the client itself. Only install add-ons whose source you
trust.

## Crash isolation & Kotlin `object` entrypoints

- **Per-addon crash isolation:** Meteor and Wurst add-on discovery, entrypoint instantiation,
  event-bus registration, reflection scanning, category registration, and `onInitialize()` are
  isolated per add-on. A broken or outdated add-on cannot take down built-in modules or sibling
  add-ons; its failure stage and error message are recorded and surfaced in `.mb addons` and
  `GET /api/v1/client/addons`.
- **Relaxed author metadata:** Meteor and Wurst add-ons whose `fabric.mod.json` omits `authors`
  (or leaves it empty) default to `["Unknown"]` instead of aborting startup.
- **Kotlin `object` entrypoints:** Both `meteor-addons/` and `wurst-addons/` folder loaders
  automatically instantiate Kotlin `object` singletons (via their static `INSTANCE` field) as
  well as standard Java/Kotlin no-arg constructors, alongside Fabric's `"adapter": "kotlin"` for
  jars in `mods/`.

## LiquidBounce add-ons

MeteorBounce keeps LiquidBounce's mod id (`liquidbounce`) and add-on API, so add-ons written
for LiquidBounce 0.40.x on Minecraft 26.2 can work here as long as they only use that API.
Add-on modules show up in the ClickGUI like any other module, with their own category if they
register one.

A complete example is in [`examples/liquidbounce-addon`](../../examples/liquidbounce-addon): one
category, one module with a setting and an event handler, and one command.

```sh
cd LiquidBounce && ./gradlew build          # builds the client jar the add-on compiles against
cd ../examples/liquidbounce-addon
./gradlew build                             # build/libs/example-addon-1.0.0.jar
cp build/libs/example-addon-1.0.0.jar ~/.minecraft/mods/
```

To compile against a jar somewhere else: `./gradlew build -PmeteorbounceJar=/path/to/meteorbounce-0.43.2.jar`.

What an add-on needs:

- **`fabric.mod.json`**: a `liquidbounce` entrypoint (with `"adapter": "kotlin"` for a Kotlin
  `object`), and `"depends": { "liquidbounce": "*" }`. An optional
  `custom.liquidbounce.color` sets the add-on's colour.
- **The entrypoint**: a subclass of `LiquidBounceAddon`. Register modules, commands, listeners
  and categories with its `register*` helpers rather than through `ModuleManager` directly, so
  a failing add-on is rolled back cleanly instead of leaving half its modules behind.
- **Translations**: `resources/<mod id>/lang/en_us.json` inside the jar, with keys such as
  `liquidbounce.module.<moduleName>.description` and
  `liquidbounce.module.<moduleName>.<settingName>.description` (shown when hovering a
  setting in the ClickGUI).
- **Compiler flags**: the client is built with two experimental Kotlin features, which marks its
  classes as pre-release. Add-ons need
  `-Xskip-prerelease-check -Xcollection-literals -Xcompanion-blocks-and-extensions`
  (already set in the example).
- **Never bundle the client jar.** Use `compileOnly`; MeteorBounce provides it at runtime.

The add-on API is the set of declarations marked `@AddonApi`. Its signature is recorded in
`LiquidBounce/api/MeteorBounce.api`, and the build fails if it changes by accident
(`./gradlew updateKotlinAbi` records a deliberate change).

To start without add-ons, launch with `-Dliquidbounce.disableAddons=all`, or list ids:
`-Dliquidbounce.disableAddons=example-addon,other-addon`.

### Using Baritone from an add-on

Baritone is bundled as the mod `baritone-meteor` (or the user's own `baritone`). Add-ons can use
Baritone's API directly: compile against `LiquidBounce/libs/baritone-fabric.jar` with
`compileOnly`, add `"suggests": { "baritone-meteor": "*" }`, and check
`FabricLoader.getInstance().isModLoaded("baritone-meteor") || isModLoaded("baritone")` before
touching any `baritone.api` class. Tasks you start show up in MeteorBounce's Baritone HUD and
screen with the owner "Baritone".

### The marketplace

MeteorBounce does not contact CCBlueX's servers at startup, so the marketplace is not refreshed
automatically and subscribed marketplace add-ons are not updated in the background. Local
add-ons are unaffected: the marketplace only manages jars it downloaded itself (named
`liquidbounce-addon-<item>-<revision>.jar`) and never touches other files in `mods/`.

## Meteor add-ons

Meteor add-ons run inside the Meteor sandbox: their modules are adapted into the ClickGUI
like the built-in Meteor modules (suffixed `- Meteor`), and their settings are mirrored.

- **Placement:** Put the jar in `.minecraft/mods/` (supported directly via `"provides": ["meteor-client"]`)
  or in `.minecraft/meteor-addons/`. Both Java classes and Kotlin `object` entrypoints are supported.
- **Custom categories:** Modules placed in a custom Meteor `Category` get their own dynamically
  registered ClickGUI category (`Meteor: <Category>`) instead of being folded into `Misc - Meteor`.
- **Setting mirroring:** In addition to booleans, numbers, strings, enums, and colors, the adapter
  mirrors `StringListSetting`, `BlockPosSetting` (`x,y,z` validated text input), `KeybindSetting`,
  `ItemListSetting`, `BlockListSetting`, and `EntityTypeListSetting`.
- **Sandbox limits:** Meteor's GUI, HUD, commands and mixins are not loaded in the sandbox, so
  add-ons that depend on those parts will be missing those features; modules and settings work,
  and per-addon crash isolation prevents a broken add-on from disrupting the sandbox.

## Wurst add-ons

Wurst add-ons extend `net.wurstclient.addons.WurstAddon` and expose a `wurst` entrypoint in
`fabric.mod.json`.

- **Placement:** Put the jar in `.minecraft/mods/` (supported directly via `"provides": ["wurst"]`)
  or in `.minecraft/wurst-addons/` (created automatically on first launch).
- **Entrypoints:** `entrypoints.wurst` accepts a string, an array of strings, or an array of
  `{ "value": "..." }` objects, and supports both no-arg constructors and Kotlin `object`
  `INSTANCE` singletons.
- **ClickGUI attribution:** Hacks registered by Wurst add-ons are adapted into the ClickGUI
  (suffixed `- Wurst`) and tagged `[Wurst Add-on: <Addon Name>]` instead of being misattributed
  to `[Wurst7-CevAPI by cev]`.
- **Inspection:** Loaded Wurst add-ons and any isolated folder/init failures appear in `.mb addons`
  and `GET /api/v1/client/addons`.

## Lightweight JS scripts (`scripts/`)

For small modules, chat commands, or quick automations that do not need a compiled Fabric JAR,
place `.js` files in `.minecraft/LiquidBounce/scripts/`. Scripts run in a sandboxed,
hot-reloadable JavaScript runtime (managed via `.mb scripts` and the ClickGUI Scripts card) and
reload live without restarting Minecraft.
