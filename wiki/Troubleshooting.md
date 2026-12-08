# Troubleshooting

[Wiki home](Home.md) · [IntelliJ builds](IntelliJ-and-Building.md)

## `/ffa` is unknown

Check the **server's** log/mod list for Fantasy Feudalism: Administration, Minecraft 1.21.1 and NeoForge 21.1.268 (or a supported later 21.1 patch). Installing the JAR only on the client does not add server commands. Keep one FFA version in the server's mods directory and restart after replacing it.

If building in IntelliJ, building a JAR does not automatically copy it to a separate external server's mods folder. A generated development-server run can load project classes directly; these are different launch paths.

## No suggestions after `/ffa`

Use **0.1.2+**, type `/ffa`, add a **space**, then press **Tab**. A running old server still has its old command tree until restarted. Check the loaded version rather than only the file downloaded.

Administration branches require OP or the relevant nodes. Optional disabled modules are hidden. FTB Essentials intentionally removes native FFA home/request suggestions. An operator account can use `/ffa reload` to refresh the command list after supported config edits; rejoining also obtains the current tree. If suggestions are missing for vanilla commands too, check the client's command-suggestion setting.

## Build fails at `policyTest`

The final "Java exited with code 1" line is a summary. Capture the first exception **above** it.

For `Storage.atomic` directory `AccessDeniedException` on Windows in 0.1.0, update to 0.1.1 or later; 0.1.2 includes that fix. A current-version access error can still be a genuine unwritable file/directory. Do not solve it by disabling tests or ignoring all save errors. Java/Gradle should use Java 21; see [the IntelliJ checklist](IntelliJ-and-Building.md).

## Protection appears ineffective

Test with a nonoperator, non-`ffa.admin` account. Administrators are exempt even in Survival. Check `/ffa region list`, dimensions and the current child region's overrides. Creating a spawn point does not create its protection region. Another mod bypassing protection events needs a verified adapter.

## A command is red, hidden, or incomplete

Use Tab and the [exact reference](Command-Reference.md). Namespaced block/item IDs need their namespace, e.g. `minecraft:stone`. Quote messages or team-center strings containing spaces. Region and home names accept uppercase/lowercase letters, digits, underscores or hyphens; warp IDs remain lowercase; there is no unnamed `/ffa home` in this release.

A hidden command can be a permission/module restriction, not a missing installation. With `defaultPlayerCommands = false`, delegated staff may need the relevant command-family permission as well as a management node.

## A teleport is refused

| Message/symptom | Check |
| --- | --- |
| Destination is not configured | Set `/ffa spawn setpoint`, create the warp, or choose a saved home |
| Destination is obstructed | Clear room for the player's body; do not force arrivals inside walls |
| No safe support / hazard | Use a dry full-block floor for ordinary travel; clear fire/lava/cactus/magma/powder snow and other checked hazards. From FFA 0.13.2, `/ffa back` also accepts water/swimming destinations without a solid floor |
| Dimension unavailable | Enable/register the intended dimension and repair outdated points |
| Destination chunk is unloaded; have an administrator load it | Update the server to FFA 0.11.1+ for automatic loading/generation during admin travel; confirm the traveler has administrator authority |
| Loading saved destination | Stand still; movement can cancel the queued load |
| No fully generated saved chunk | Ordinary-player travel cannot generate terrain. An administrator using FFA 0.11.1+ can visit the point to load/generate it first |
| Loading busy/timed out | Respect the bounded queue, investigate storage/server load and try later |
| Permission denied | Check source/destination region travel flags and portal, warp and region access rules |
| Teleport declined by another rule | Inspect the other protection/teleport mods and server logs |

Admins in Creative can deliberately set aerial points that are unsafe for normal players. Set public arrival points while standing on suitable full-block floors, then test with a normal player. Vanilla/admin teleport entry points are also safety checked; for initial void construction, follow [the bounded chunk-loading example](Void-Spawn-Dimension.md).

## A portal does not work

Confirm `modules.portals`, a configured destination, safe terrain, source/destination region rules and **both** portal/warp access. The guided setup uses `/ffa portal create NAME`, followed by `/ffa portal destination NAME` while standing at the arrival point. Move into/cross a block boundary in the trigger volume and allow the five-second portal cooldown.

Accept the server resource pack for colored animated surfaces. If the pack fails to download behind a proxy, host the exact extracted `<world>/ffa/portal-pack/ffa-portals.zip` and configure `portalPack.url`; direct/LAN servers normally use the same Minecraft port automatically. Enable Server Resource Packs in the client's server entry after an earlier refusal. Surface entities restore on chunk load; dye clicks target the filled surface, or use `/ffa portal color NAME COLOR`. See [portal setup](Warps-and-Portals.md).

## Home/TPA conflicts

When FTB Essentials is installed, use its native commands and configuration. FFA's overlapping operations are disabled by design. `/ffa spawn` and `/ffa warp` remain independent from `/spawn` and `/warp` owned by another mod.

## Region edit/reload fails

Fix the specific reported issue: duplicate IDs, reversed bounds, unsupported dimension, overlapping siblings, child outside parent, or settlement overlap without an explicit override. External TOML edits must be reloaded before in-game edits can overwrite the file. Change all dependent parent/child definitions together. A failed live reload retains the last valid active definitions; restart-only settings need a full restart.

## Shop, request, or recovery failures

- No money: new accounts start at 0; sell eligible items or have an administrator set funds.
- No inventory room: main inventory capacity matters; items are not dropped as a fallback.
- No matching sale items: modified components/enchants/names/damage may not match the default offer.
- Request stale/expired: use the current message or send a new request after cooldown; consent cannot be replayed.
- No safe RTP result: reduce the radius or use normally loaded wilderness; the search does not generate new terrain.
- Recovery/account lock: follow [backups and recovery](Backups-and-Recovery.md), preserve files and inspect the server log. Do not delete a journal to manufacture a successful result.

## Ranks or chat changes are not applying

Use `/ffa ranks check PLAYER NODE` and `/ffa ranks player PLAYER` as a manager. Check explicit FTB Ranks/LuckPerms decisions before local ranks, rank power, default/inherited memberships and personal chat overrides. Use `/ffa ranks reload` for external edits to `ranks.json`; general `/ffa reload` handles settings/regions. The [ranks](Ranks.md) and [chat](Chat-and-Nicknames.md) guides include examples. Hidden commands are expected when a player lacks their permission.

## Hosting panel stays near the RAM limit

The panel's process/container memory is not the same as Java's live heap usage. A heap can expand during startup and remain committed even after garbage collection. The graph alone cannot establish a leak or identify which mod caused it.

For an **8 GB plan**, `-XX:MaxRAMPercentage=95.0` can permit roughly 7.6 GB of Java heap if Java detects the 8 GB limit. Java also needs memory outside the heap for classes, threads, networking and native allocations. `-XX:+AlwaysPreTouch` touches committed heap pages and can increase resident RAM shown by the host. With a small `-Xms`, it does not necessarily allocate the maximum heap immediately.

A focused starting change is to replace `-XX:MaxRAMPercentage=95.0` with **`-Xmx6G`** and remove **`-XX:+AlwaysPreTouch`**, leaving the other launch flags intact. This leaves more room for native allocations. It does not guarantee better TPS: if the live object set actually needs more heap, a smaller maximum can increase garbage-collection frequency or pauses. Compare TPS, recurring lag messages and actual heap usage after startup. Do not use the hosting graph alone to judge the result.

The FFA spawn dimension has an empty generator and FFA does not automatically force-load its chunks. The construction guide's temporary `/forceload` should be removed after building. Player view/simulation distance, imported structures, NPCs, other mods and deliberate chunk loaders still consume memory. See [the spawn-dimension guide](Void-Spawn-Dimension.md).

A local NeoForge 21.1.262 + FFA check started the enabled dimension under a 2 GB heap cap, generated a spawn chunk, built the sample platform and released its forced load. At the sampled point the process used about 0.8 GB resident memory and 0.4 GB Java heap. This small test excludes the production modpack and players, and is not a memory requirement estimate for a live server.

## OP cannot teleport into the spawn dimension

Versions through **0.6.0**, including **0.5.0**, can reject `/execute in ffa:spawn run tp ...` with **You cannot do that here.** and then still print Minecraft's **Teleported ...** line. An early NeoForge command event supplied coordinates without a destination dimension; FFA incorrectly tested them in the world being left. For example, a solid block in the source world could prevent arrival at clear air in the spawn dimension, even for an OP.

Update to **0.6.1 or newer**, replacing the old FFA JAR while the server is stopped. Keep the existing configuration, `<world>/ffa/`, and dimension folders. No map re-import or permission reduction is needed. The fixed command validates the actual destination after coordinate-changing events. FFA rejections report their real reason without also printing native success feedback. Relative command coordinates are resolved once.

Destination safety still applies. On 0.11.1+, an administrator's teleport automatically loads the imported build's chunk; choose unobstructed coordinates with a safe floor, or use Creative mode as an administrator for initial construction. `8.5 80 8.5` is the guide's sample platform location, not a relocation of imported chunks. Use the build's original X/Y/Z.

For automatic administrator loading of unloaded/new destination chunks, use **0.11.1 or later**. See [the administrator loading rules and example](Staff-Tools.md#teleporting-to-unloaded-chunks). The earlier 0.6.1 coordinate fix and this loading change address separate teleport failures.

## Some players still see night after setting day

Check the server clock as an operator:

```text
/execute in ffa:spawn run time query daytime
```

A value around `1000` (for example, `1063` shortly after `/time set day`) is daytime. FFA's bundled spawn dimension uses the normal Overworld dimension type and has no fixed-time override. All players in that dimension should receive the same server time.

For an affected shader user, temporarily disable the shader pack, then run `/time set day` again while shaders remain disabled. In the reported Mellow Shaders case, disabling shaders alone retained the night view; setting day again refreshed it. Re-enable the pack afterward. If night returns, check the shader pack/loader versions and any time or sky overrides. This workaround does not require replacing world chunks, recreating spawn, or changing its dimension definition.


## Startup fails after updating Mercenaries to 1.20.15

`Unverified Mercenaries version: 1.20.15` means an older FFA rejected the newer mod. Install **FFA 0.13.4 or later** on **NeoForge 21.1.268 or a supported later 21.1 patch**, removing the old FFA JAR while the server is stopped, then restart. Mercenaries 1.20.15 itself also declares 268 as its minimum.

The supplied settlement and chat APIs were verified without disabling town-overlap checks. Keep existing towns, region flags and membership data; no manual conversion or global settlement override is required merely to update.

## Startup fails after updating Mercenaries to 1.20.12

`Unverified Mercenaries version: 1.20.12` followed by `FFA startup refused: ... settlement adapter is unavailable` means an older FFA rejected the newer mod version. Install **FFA 0.13.1 or later**, remove the old FFA JAR and restart. Keep the supplied Mercenaries 1.20.12 JAR, existing towns and region settings.

The settlement and chat adapters were checked against the supplied 1.20.12 JAR. The update preserves town-overlap rejection and deliberate region overrides; globally overriding regions or disabling compatibility is unnecessary merely to upgrade. Existing `/s` chat follows native settlement membership automatically.

## Startup fails after updating Mercenaries to 1.20.6

`Unverified Mercenaries version: 1.20.6`, followed by `FFA startup refused: ... settlement adapter is unavailable`, is a real startup failure. FFA 0.12.2 and earlier reject this newer version before connecting to its settlement API. Install **FFA 0.12.3 or later**, remove the old FFA JAR, and restart. Keep your existing Mercenaries JAR, towns and region settings.

The supplied 1.20.6 settlement API was inspected and checked with the native settlement fixture. No global settlement override or disabled compatibility check is required merely to upgrade. A genuine overlap with an owned settlement still requires the normal deliberate region override. The earlier NeoForge world-save version-change warning is separate from this adapter exception.

## Startup fails after updating Mercenaries to 1.20.5

`Unverified Mercenaries version: 1.20.5`, followed by `FFA startup refused: ... settlement adapter is unavailable`, means FFA's old adapter version check rejected the installed Mercenaries version. Use **FFA 0.8.3 or later**, which verifies and supports the supplied 1.20.5 settlement API while retaining 1.20.4 support.

Mercenaries' `settlement.requireHousingForRestocking` option controls villager restocking and does not repair an unavailable FFA adapter. Existing towns and region definitions do not need conversion. See [compatibility](Mod-Compatibility.md) for the setting and its distinction from claimed-town overlap protection.

## Lanterns go out in protected spawn

Update the **server** to FFA **0.12.2 or later**, remove the old FFA JAR and restart. Version 0.12.2 verifies Additions 0.1.26 and extends `lantern_burnout` to all supported placed, carried and dropped lights. Earlier versions only guarded placed lanterns and may reject newer private handler layouts.

```text
/ffa region flag Spawn lantern_burnout false
```

Replace `Spawn` with the actual region name. Check the child region where the lantern stands: an explicit `lantern_burnout = true` allows ordinary burnout/weather there. Set it to `false` or `inherit` as appropriate. In the enabled spawn dimension outside named regions, `[defaults].lantern_burnout` must be false. Reload general settings with `/ffa reload`.

Already extinguished lanterns need relighting once; protection does not automatically relight a lantern or refill fuel. Deliberate administrator switches remain available. Keep `lantern_burnout` separate from the snow/ice `weather` flag. See [the full lantern guide](Flags-and-Interactions.md#keep-spawn-lanterns-lit) for supported versions and scope.

From FFA **0.13.3**, a missing/old NeoForge dependency error means the server needs **21.1.268 or later in the supported 21.1 range**. Use your host’s NeoForge version selector or the supplied 21.1.268 installer; see [the upgrade steps](Getting-Started.md#update-to-neoforge-211268).
