# Exact Entity-to-BlockPos snapshots

The explicit forge1122-fresh-entity-blockpos-v1 profile relocates a final fresh
local allocated with the exact native BlockPos(Entity) constructor. Both named
SDKs must attribute the constructor, stock Entity parameter and primitive
coordinate getters in the same execution scope. The stock constructor reads
posX, posY and posZ in that order and delegates to the native (DDD) allocation.
The profile does not synthesize reads, call a virtual position accessor, duplicate
evaluation or replace null. It does not accept an escaping value or World,
impact, shear or placement calls. Default and numeric selectors are unchanged.
