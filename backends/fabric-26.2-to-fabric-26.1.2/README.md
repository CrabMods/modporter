# Fabric 26.2 to Fabric 26.1.2

## Scope of the historical refusal evidence

The ZIP review established **four CLI refusals with unchanged project trees**
and **one archive inspection**. The archive inspection has no CLI before/after
comparison and contributes zero to the refusal count. These historical results
do not qualify the current producer.

Only direct, single-coordinate dependency declarations on recognized configurations
and literal two-argument `add` calls on those configurations can be rewritten.
Unproven configurations and argument forms block conversion.

## Source roots and pending publication checks

Additional Java and resource roots must be literal top-level additions to
`sourceSets.main.java.srcDirs` or `sourceSets.main.resources.srcDirs` using
`+=`. Unproven directory declarations block conversion before publication.

Shared journal adoption is **pending** until `shared-journal-v1` passes Linux
JVM tests. Open issues cover parent directory identity (J-01), publication
and recovery collisions (J-02), Windows file identity (J-03), rollback
diagnostic isolation (J-04) and final input freshness (J-05). Use an isolated
project copy with no concurrent writers. Route checks do not certify those
guarantees or Windows compatibility.
