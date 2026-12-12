# 2318 metadata views on genuine Forge 2859 state containers

**Data and configuration observations only.** These are not new game blocks
or serialized world states. Do not give an unregistered view to a native
world, chunk, palette, renderer, network layer or item/state serializer.

## Why use a separate representation?

The old tripwire codec includes a suspended bit. The stock 2859 codec drops
it; two distinct old states can therefore be the **same target object**.
The old command block has one boolean triggered flag. In 2859 several facing
and conditional flags occupy that encoding. Re-using those flags to hide old
information would change game behavior. Caching metadata by the target
state's identity loses information too.

This module builds two independent, immutable stock-data tables. It uses the
real 2859 BlockStateContainer, the installed block objects, and the original
properties (including a suspended and a triggered PropertyBool). There are
256 tripwire states with all four directions and two command states. State
identity, equality, property combinations and the signed integer masks are
therefore available for the legacy data contract. No field is made accessible,
no reflection is called, no game class is patched and the registered containers
are not replaced. The old decoder ignores nonmetadata directions on output.
Only the two proved stock object identities select the views. Other objects
use the virtual target methods, including overrides returning nonstock values
or throwing errors. Substitutions, foreign stock states and cross-owner
states cannot be silently interpreted as if they had old provenance.

The **externally visible state boundary** matters: this component cannot
infer a suspended bit from a target tripwire state, or the old trigger from
a live target command block. A data converter must keep its views within the
selected observation scope. A mod providing state objects to native game APIs
requires a separate transport and persistence contract and cannot use this
module alone. Using the same numerical ID is not such a contract.

## Reproduction

Use Temurin 8u514-b01 and the exact original compiler environment, 2859
named server export, Mojang server, ASM debug-all 5.2 and official MCP inputs
named in the build script. All artifacts are local, hash-checked inputs.

    python3 build-local.py --java-home "$JAVA8_HOME" --old "$OLD_NAMED" \
      --named "$TARGET_SERVER_NAMED" --minecraft "$MOJANG_SERVER" --asm "$ASM52" \
      --config "$MCP_CONFIG" --mcp "$MCP_SNAPSHOT" --output modporter-state-view-1.0.0.jar

SHA-256: `2103ec750a21e8af588e6d8d57b529742438d4c2fc8f47cbbfb6381da57c371e`.
The isolated builder checks both codecs' field contracts, binds the runtime's
18 member/constructor references, checks the three-class payload and never
includes the SDK or proof driver. Supply one copy as a compile dependency and
one standalone copy to the installed 2859 loader used for the data observation.

The independent fixture is rendered by proof/render.py. Attach the ordinary
stock observer in the adjacent registry proof with the two additional
lifecycle hooks. The pre-init event initializes both original zero states,
then init, post-init and AVAILABLE check their object identities. The fixture
enumerates the 258 distinct original state combinations and 24 signed masks,
plus six virtual-call observations. Both native runs captured the same 288
lines (SHA-256 `a8aa357135b69f806f2e7b14915cf6afe5f8a056c6298aa95410216acc09a7d0`).
Two untrusted target states, two mismatched owners and a wrong ABI were
rejected, and both target codecs and default objects were checked unchanged.
No state is placed or persisted by this proof.
