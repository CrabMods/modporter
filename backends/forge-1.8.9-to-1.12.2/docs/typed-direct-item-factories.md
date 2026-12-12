# Source-owned ItemBlock factories

An opt-in extension to [fresh block registrations](typed-fresh-blocks.md).
Use its **standalone** 14-line manifest, replacing line 1 only with
`forge1122-typed-incremental-direct-item-factories-v1`. Keep 2318/stable22,
2859 named CLIENT, the original ordered compiler dependencies, and the
`forge1122-native-block-registration-runtime/1` external JAR pin
`c9cb857a3349ab3759ab35788c7fbc8f746252a3ba94f2e90cdab66d9ab18981`.
Use ordinary Analyze and Port. No default selection changes, installation,
project-specific mappings or permission to deploy follow from this profile.

## Contract

Require at least one custom constructor and complete source attribution.
Resolve the old non-varargs static
`GameRegistry.registerBlock(Block, Class<? extends ItemBlock>, String)`
call as a standalone statement in a top-level static method. The token
must be the direct, unqualified class literal of a source declaration.
An arbitrary class parameter, an alias, or a class with only a vararg
constructor is not a binding. Do not select an overload based on arity.

In addition to the base profile's names, allow a source-owned field chain
such as `Names.KEY.value`, with an owner-declared static final reference
and a directly declared nonstatic String field. Preserve both reads, not
a snapshot of the string. Keep the order of the block and name reads.
Do not introduce an adapter in a host with nested or anonymous classes,
or alongside source class names with a dollar sign: anonymous class
numbering can be observable.

The item must be concrete, public, top-level, non-generic, unannotated,
directly derived from the real binary ItemBlock, with no interfaces.
Require a public unannotated non-generic, non-varargs `(Block)` constructor
with no declared exceptions, calling `super(parameter)` first. It may
also write this parameter to its own Block field or null to its own
String array field. Reject initializer blocks, static fields, field
initializers and other constructor effects. Leave other constructors in
place. For virtual overrides, only permit a proven, single-return name
getter delegating to the superclass, optionally followed by String's
`replaceFirst` with two bounded, restricted literal arguments, and a
stack overload delegating directly to this proven no-argument getter.

Emit a direct construction in an anonymous implementation of the pinned
runtime's Factory. Reattribute its interface, callback and selected
constructor on the target and compare declaration and body witnesses.
There is no reflective lookup, lambda, guessed fallback, generated table
of item types, or edit to the constructor owner. Construct the item
before writing either registry. The base profile's deployment assumptions
still apply, especially active pre-init ownership, fresh objects, unique
case-folded names, no reentrancy, and unmodified stock Block name getters
throughout the deployed graph. Cross-check external classes and transforms
independently. The target's extra statistics lookups must be unobservable.
Use the pinned helper to read preserved legacy names; a folded registry
key does not establish persistence or resource compatibility.

## Small example

Save each class in its own file under `src/main/java/demo/` and provide
`[]` in `src/main/resources/mcmod.info`.

```java
package demo;
import net.minecraft.block.Block;
import net.minecraft.item.ItemBlock;
public class Cargo extends ItemBlock {
    private final Block held;
    public Cargo(Block b) { super(b); this.held = b; }
}
```

```java
package demo;
import net.minecraft.block.Block;
import net.minecraftforge.fml.common.registry.GameRegistry;
public final class Register {
    public static void publish(Block b, String name) {
        GameRegistry.registerBlock(b, Cargo.class, name);
    }
}
```

Run the two CLI commands described in the base document, using separate
`--report` (details) and `--rule-report` (counts) paths. Expect one edit
in one file, one accepted site, no refusals or fallbacks. Compile the
original and unaltered Port output on the two named SDKs. Check that the
new factory's create method uses `invokespecial demo/Cargo.<init> (Block)V`
and that Cargo.java is unchanged. Verify the pre-init call, both registry
identities, legacy name, field identity, metadata and subtypes through
AVAILABLE on both loaders. This does not test a world or GUI.
