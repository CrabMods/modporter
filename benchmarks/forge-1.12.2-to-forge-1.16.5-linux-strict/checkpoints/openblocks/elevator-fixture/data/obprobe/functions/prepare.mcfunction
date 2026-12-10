forceload add 144 144
fill 143 68 143 145 85 145 minecraft:air
setblock 144 70 144 openblocks:white_elevator
setblock 144 75 144 openblocks:blue_elevator
setblock 144 80 144 openblocks:white_rotating_elevator[orientation=zp_yp]
setworldspawn 144 71 144
tellraw @a {"text":"OBPROBE PREPARED: join, use function obprobe:start, then real arranged keys"}
