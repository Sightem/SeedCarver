# Minecraft Spawn Seed Cracker

A client side Fabric mod for Minecraft 1.18.2 through 26.3 that recovers a server's exact 64 bit Overworld seed directly from the chunks streamed on join, without walking around to hunt structures or biomes

## What It Can Do

- Cracks the full 64 bit world seed automatically on login in roughly 1 to 3 seconds once a 5 to 8 chunk radius finishes loading
- Works without structures, biome hunting, or bedrock, surviving Paper Anti Xray mode 2 (including lava obscures), flat bedrock, randomized structure and slime seeds, randomized feature seeds, and spoofed login hashed seeds
- Supports 18 Minecraft releases from 1.18.2 through 26.3 (1.18.2, 1.19 to 1.19.2, 1.19.3, 1.19.4, 1.20 to 1.20.1, 1.20.2, 1.20.4, 1.20.6, 1.21 to 1.21.1, 1.21.2 to 1.21.3, 1.21.4, 1.21.5, 1.21.6 to 1.21.8, 1.21.9 to 1.21.10, 1.21.11, 26.1 to 26.1.2, 26.2, and 26.3) from a single unified Stonecutter build

## How It Works

Legacy cave carvers still run on Java's 48 bit linear congruential generator seeded directly from the raw world seed. The mod isolates underground spherical cave rooms via their 2x2 ceiling cap and 8 fold rotational symmetry, fits exact radius and floor bounds using 2D half plane polygon clipping, extracts outgoing tunnel directions, and solves for the local room RNG state with LLL lattice reduction and primitive Schnorr Euchner enumeration. Stepping the LCG backward recovers the chunk seed for any cave index, bit lifting algebraically inverts setLargeFeatureSeed to the lower 48 bits of the world seed, and cross chunk tunnel verification confirms the match

Once the lower 48 bits are fixed, only 65,536 sister seeds remain for the upper 16 bits. The mod resolves the exact 64 bit seed in tens of milliseconds using a three tier cascade: the login hashed seed, exposed cave wall deepslate transitions at y = 1 through 7 (which live in the surface material rule phase and survive both Anti Xray mode 2 and Paper's random feature seed overrides), or trees


## Commands

Auto crack runs once when you join an Overworld. You can also trigger or cancel a run manually:

```text
/seedcrack              crack using currently loaded chunks (auto stage 4)
/seedcrack <radius>     crack with an explicit chunk radius from 4 to 12
/seedcrack deepslate    force exposed cave wall deepslate for the upper 16 bits
/seedcrack trees        force surface trees for the upper 16 bits
/seedcrack cancel       stop an active crack
```

## Building

Requires JDK 25 and Fabric Loom (Stonecutter builds all 18 Minecraft targets with their appropriate Java 17, 21, or 25 classfile versions and bundles LattiCG automatically):

```bash
./gradlew chiseledBuild
```

All 18 mod JARs are collected into build/libs/

## Limitations

Custom worldgen datapacks or plugins that alter vanilla carver parameters (such as Terra or Iris), niche cave hiding anti xray plugins that replace unexposed cave air with fake stone, heavily WorldEdited spawn hubs, or deep ocean spawns at very small view distances will prevent a spawn crack until you move into unmodified vanilla terrain

## License

Licensed under [MIT + NO CLAUDE License](LICENSE)
