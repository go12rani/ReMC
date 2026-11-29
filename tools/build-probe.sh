#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
d="$(mktemp -d)"; javac --release 17 -d "$d" "$root/tools/Probe.java"
cp "$d/Probe.class" "$root/app/src/main/assets/probe/Probe.class"
