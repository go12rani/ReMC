# Third-party software bundled in the ReMC APK

| Component | Source | License |
|---|---|---|
| OpenJDK 25 (aarch64 Android build, `libjvm.so`, `lib/modules`, …) | Termux package `openjdk-25` (`scripts/fetch-termux-jre.sh`), upstream https://openjdk.org | GPLv2 with Classpath Exception |
| libandroid-shmem, libandroid-spawn | Termux packages | BSD-style (see packages) |
| Mozilla CA bundle (`cacerts`) | Termux `ca-certificates-java` | MPL-2.0 |
| playit agent daemon (`libplayitd.so`) | https://github.com/playit-cloud/playit-agent, built from a pinned commit by `scripts/build-playit.sh` | BSD-style, Copyright 2022 Developed Methods LLC — full text in `third_party/playit-agent-LICENSE.txt` |
| Paper (downloaded at runtime, not bundled) | https://papermc.io | GPLv3 |

ReMC is not affiliated with Mojang, Microsoft, PaperMC or playit.gg. Minecraft is a trademark of Mojang AB; the user must accept the Minecraft EULA before the server starts.
