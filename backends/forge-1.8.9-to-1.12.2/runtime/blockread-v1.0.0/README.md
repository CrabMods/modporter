# Scoped 2318 World reads on installed Forge 2859

One optional external component. This is **not** a replacement World class, an
SDK, an automatic mod install or a declaration of overall game compatibility.

## Why a distinct entry is needed

The old World read invokes a private validity check. It can short-circuit after
any of six virtual position getters (X, Z, X, Z, Y, Y), and it does not ask a
subclass to decide build height. The new World read uses a *virtual* height
predicate and omits the X/Z limits. A plain rename, an eager read of the three
coordinates, or calling the new method after an independent bounds test can
therefore all change behavior. A check before dispatch would also incorrectly
bypass an extension's override on invalid coordinates.

The bridge still calls the actual virtual World slot. It changes neither
subclasses nor positions. Only when that exact receiver and position object
reach the authenticated vanilla implementation on the originating thread does
an entry branch run the 2318 predicate. It reads the original position in the
old order and calls the **virtual** chunk lookup and chunk read on success.
A second super call receives a second base visit. A nested generated call gets
a separate request; callbacks during the base implementation, other threads,
different receivers and different position objects retain ordinary 2859
behavior. Normal and exceptional exits restore the previous request.

This is a deliberately narrow boundary: one fresh position handed directly
to one read. It does not convert a custom World or chunk implementation, adapt
calls in an unrelated native extension to another argument, or infer old
semantics for changed game data. A target extension that selects a different
position remains responsible for its own behavior. No class/member lookup,
runtime reflection or receiver-type cache is needed.

## Build and deployment

Use Temurin 8u514-b01, stock ForgeBin 2318 stable-22, the audited named 2859
server export, Mojang 1.12.2 server, ASM debug-all 5.2, LaunchWrapper 1.12,
MCP config 1.12.2-20200226.224830 and MCP snapshot 20171003-1.12.

    python3 build-local.py --java-home "$JAVA8_HOME" --old "$OLD_NAMED" \
      --named "$TARGET_SERVER_NAMED" --minecraft "$MOJANG_SERVER" \
      --asm "$ASM52" --launchwrapper "$LAUNCHWRAPPER" --config "$MCP_CONFIG" \
      --mcp "$MCP_SNAPSHOT" --output modporter-blockread-1.0.0.jar

Output SHA-256: `99d6427808ae703a9631c20789be5e1961c650e4f3228cef35f35538a11b8780`.
The builder pins every native input, inspects both original read bodies and
the private predicate, and checks/rebinds the eight native member references.
No SDK, loader, third-party class, source fixture or test is packaged.

Compile against the exact component and install one copy as a standalone early
mod on each side. Its one game-class change is global in that Forge loader:
a methodless installation marker and a conditional entry to the existing
World read. The original method body remains the native path on ordinary
calls. The transformer rejects any unapproved World preimage and requires
removing its additions to recover the complete normalized original classfile.
Do not combine with transformers that later change this contract. Missing
installation or a wrong ABI token stops the call; neither licenses a fallback.
Deobfuscated execution is not admitted. Forge's own loading machinery is not
a ModPorter lookup mechanism.

## Evidence boundary

The proof fixture uses real Worlds, a real Chunk subclass, mutable getter
traces, hostile height and read overrides, inherited behavior, repeated super
calls, nulls, threshold changes and exceptions. The old ForgeBin 2318 and
installed 2859 dedicated loaders both reached FML AVAILABLE. The two captured
observations each have 18,226 lines, including six null controls. A direct
2859 port changed 10,932 traces including 2,477 return/exception outcomes.
The target also checks nested requests, same-pair native callbacks, cross-thread
isolation, exception cleanup and the ABI. A helper-only launch fails closed.
The physical client check covered loading and reversible transformation only.
No GUI, game save, complete mod or performance acceptance is implied.

Read the captured old and server observations without re-launching Forge:

    python3 proof/verify.py --old "$OLD_OBS" --server "$TARGET_OBS"

The independent model checks all values, trace order and both mismatch counts.
The paired launch template uses the old abstract render-distance method versus
the target chunk-loaded method, the side's native position class and Block
constants, and the direct old versus bridged new expression. Target-only checks
are in TargetControls.java.in. PatchGuard consumes the original old and named
server jars as negative preimages; absent/LoaderEntry intentionally loads only
the helper classes, not the plugin.
