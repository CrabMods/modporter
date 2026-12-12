# Native event and ItemStack slots, Forge 1.12.2 2.1.0

This explicit successor to 2.0.0 keeps all eight event ABI classes byte-for-byte,
updates the shared module declaration and adds one ItemStack ABI. It is not a
cumulative build of 1.x; install only one exact shared runtime in a pack.

## Contract

The 1.8.9 joint predicate is a short-circuit test of raw item identity, raw
damage, then attached-tag equality. It accepts a null right-hand stack as a
false item comparison and throws for a null left receiver. Null guards stay at
the call site. Empty count does not suppress an item, and capability state is
not part of that old test. The tag comparison deliberately retains the left
object's virtual equals dispatch, even for a null right tag, and propagates
exceptions. It is not a general ItemStack converter or an inventory adapter.

The shared FMLAT adds exactly two public accesses to the nine event declarations
from 2.0.0. The item field remains final. This visibility change is global to
the loader. Require a compatible pack with no replacement of these fields,
the final ItemStack class, its plain attached-tag getter or the dispatch
contract. The classes use only direct field reads and ordinary calls. No
helper discovers a member by name at run time. The stack ABI links the event
ABI and resolves both field references before returning its anchor.

This is an **SRG** runtime for an installed 2859 game. It can be on the named
consumer compile classpath, but its private instructions reference SRG game
members and must not be tested in a plain named JVM. No SDK class, compiler
view, build tool or 1.x helper is embedded.

## Offline build

Use Temurin 8u514-b01, the attested 2859 named SERVER export, ASM 5.2, Guava
21.0, LaunchWrapper 1.12, Log4j API 2.8.1, the exact 2.0.0 runtime,
mcp_config-1.12.2-20200226.224830.zip and mcp_snapshot-20171003-1.12.zip.
All inputs and final bytes are checked. The original Forge AccessTransformer
creates a temporary compile view; its normalized class must differ only by
two access masks. The build also verifies the direct getter and all three
MCP/SRG bindings, including their bytecode reference counts.

    python3 build.py --java-home "$JAVA8_HOME" --sdk "$SERVER_NAMED" \
      --asm "$ASM52" --guava "$GUAVA21" --launchwrapper "$LAUNCHWRAPPER" \
      --log4j "$LOG4J_API" --base "$V200" --tsrg "$MCP_CONFIG" --mcp "$SNAPSHOT" \
      --output forge1122-legacy-runtime-2.1.0.jar

Expected SHA-256: 674d4e17dc3a54e730352a139b0dfced45c124a1d8a613ffab78ae142785a669.

## Native acceptance boundary

The 2318 development server loader and the installed obfuscated 2859 server
loader ran an isolated entry point, not MinecraftServer.main. On the target,
two local ContainedDeps consumers resolved one shared module. The stock FML
loader discovered and applied its eleven AT entries automatically. The entry
point attached the resolved library and both consumer files with the stock
ModClassLoader. No fixture registered an access transformer or supplied a
modified game class. Removing the entire FMLAT or just the two stack rules
caused IllegalAccessError, before any predicate result.

The normalized 169-by-169 matrix covers null stacks; two native items; counts
-1, 0, 1, 64; damage 0, 1, 32767; and absent, empty, integer, nested, asymmetric
and throwing tags. Four outcomes per pair include the number of left-hand
dispatches. All 28,561 rows match (SHA-256
9ef0945c1aba8d96ade9fd3002435271b2b34b040e7c2a535b2fb0a53a78a300).
A direct use of the new game methods differed on 1,680 unguarded joint rows.
This does not test whole-mod startup, inventory population, client input or
world behavior.
