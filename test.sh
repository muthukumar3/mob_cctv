#!/bin/bash
# Checks that run on a computer. Needs only a JDK (11 or newer).
set -euo pipefail
cd "$(dirname "$0")"
out=$(mktemp -d); trap 'rm -rf "$out"' EXIT
javac -d "$out" src/local/cctv/Scene.java src/local/cctv/Voice.java test/local/cctv/Checks.java
java -cp "$out" local.cctv.Checks
