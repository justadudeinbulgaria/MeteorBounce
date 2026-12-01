# Add-ons

MeteorBounce loads two kinds of add-ons. Both are picked up when the game starts, so restart
after adding or removing one. `.mb addons` lists what is loaded.

| Kind | Where to put the jar | Recognised by |
|---|---|---|
| LiquidBounce add-on | `.minecraft/mods/` | a `liquidbounce` entrypoint in `fabric.mod.json` |
| Meteor add-on | `.minecraft/mods/` or `.minecraft/meteor-addons/` | a `meteor` entrypoint in `fabric.mod.json` |

Wurst has no add-on system.

Add-ons run with the same access as the client itself. Only install add-ons whose source you
trust.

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

To compile against a jar somewhere else: `./gradlew build -PmeteorbounceJar=/path/to/meteorbounce-0.40.1.jar`.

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

Put the jar in `mods/` or in `meteor-addons/` next to it. The `meteor-addons/` folder lets
you keep Meteor add-ons out of `mods/`, which matters for add-ons that would otherwise try to
load alongside a real Meteor Client.

Meteor's GUI, HUD, commands and mixins are not loaded in the sandbox, so add-ons that depend
on those parts will be missing those features or fail to load; modules and settings work.
