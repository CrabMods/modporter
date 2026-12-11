# Forge 1.12.2 legacy two-dimensional simplex compatibility

This ModPorter-owned Java 8 implementation preserves the observed old two-dimensional simplex calculation and random draw order. It contains no Mojang, Forge, author-mod classes, assets, or binaries. The reproducible test inputs are consumed separately; Forge is used only to compile the registration annotation.

The supported ModPorter rule handles exact owned two-dimensional samplers with statically finite and bounded coordinates, at most 2^31 in magnitude. It does not cover nonfinite values, mutable public offsets, provider/subtype behavior, the array-filling method, or three-dimensional sampling. Direct relinking to the newer generator is not a valid substitute at all lattice boundaries.

Declare one shared external Forge mod dependency on `modporter_legacy1122_simplex2d` version `[1.0.0]` in each consuming project, and declare its verified artifact as compile-only. Do not bundle a second copy in any consumer. The backend checks the exact runtime bytes and deployment declarations; it does not authorize unverified or missing artifacts.
