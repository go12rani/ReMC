# Third-party software bundled in the ReMC APK

| Component | Source | License |
|---|---|---|
| OpenJDK 25 (aarch64 Android build, `libjvm.so`, `lib/modules`, …) | Termux package `openjdk-25` (`scripts/fetch-termux-jre.sh`), upstream https://openjdk.org | GPLv2 with Classpath Exception |
| libandroid-shmem, libandroid-spawn | Termux packages | BSD-style (see packages) |
| Mozilla CA bundle (`cacerts`) | Termux `ca-certificates-java` | MPL-2.0 |
| playit agent daemon (`libplayitd.so`) | https://github.com/playit-cloud/playit-agent, built from a pinned commit by `scripts/build-playit.sh` | BSD-style, Copyright 2022 Developed Methods LLC — full text in `third_party/playit-agent-LICENSE.txt` |

## Downloaded at runtime (not bundled)
The user picks a server type; ReMC downloads it from the official source on the phone. Nothing below is in the APK.

| Component | Source | License |
|---|---|---|
| Paper, Folia | https://papermc.io (Fill API) | GPLv3 |
| Purpur | https://purpurmc.org | MIT |
| Fabric Loader / server launcher | https://fabricmc.net | Apache-2.0 |
| Minecraft Forge (official installer) | https://minecraftforge.net | LGPL-2.1 (installer and Forge); Minecraft itself under the Minecraft EULA |
| NeoForge (official installer) | https://neoforged.net | LGPL-2.1 |
| Minecraft vanilla server | Mojang (piston-meta / piston-data) | Minecraft EULA — not redistributable; fetched directly from Mojang |

ReMC is not affiliated with Mojang, Microsoft, PaperMC, PurpurMC, FabricMC, Forge, NeoForged or playit.gg. Minecraft is a trademark of Mojang AB; the user must accept the Minecraft EULA before the server starts.
