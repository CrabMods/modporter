# Battlegear2 historical dye parity benchmark
This is a **benchmark / manually ported reference**, not a ModPorter rule or production pipeline example, and not a complete Battlegear2 port.

Author project: [Mine & Blade Battlegear 2](https://github.com/Mine-and-blade-admin/Battlegear2) source tag `mc1.8.9_v1.0.10.2-Bullseye`, pinned source commit `8789c1da0e02321c00b54d2a1838ec9002f45b56`. See LICENCE (GPLv3). Bundled authored IDyable and adapted DyeRecipie are covered under the original license; authored modifications and the test fixture are offered under GPLv3. No original JARs, game assets, logs, or transient SDK/support classes are included.

Manually adapted: native Forge IRecipe registry entry, dynamic recipe, empty-stack conventions, actual water-bucket container remainder and immutable preview, and retained 1.8.9 dye values (all 16 independently extracted from the original named mapping's EntitySheep color data; 1.12.2 applies a different palette and its EntitySheep dye getter is not present on stock dedicated server).

## Build and verified scope
Use a locally provisioned Java 8, authentic Forge 14.23.5.2859/Minecraft 1.12.2 MCP snapshot 20171003 compile ABI, a matching complete local official profile/dependency classpath, Forge AutoRenamingTool 2.0.4, and the matching MCP-to-SRG map. Build using `./build.sh` (or `bash build.sh`). Place only the resulting fixture JAR in an isolated authorized stock 1.12.2/Forge 2859 test instance and start a normal dedicated world; after the result line, send `stop`. Expect `BATTLEGEAR_NATIVE_1122_DYE_COMPONENT_PASS` plus orderly exit and no errors. No dependency binaries are redistributed.

Verified: all 16 legacy single-color results, preview preserves input counts/tags, NBT sentinel, water clearing and bucket remainder, rejection of simultaneous dye and water. An isolated actual stock Forge 2859 dedicated process passed these checks and saved its test world without errors. No real craft take via GUI, connected client, packet behavior, real production item, registry order, or whole-mod Strict claimed.
