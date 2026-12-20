#!/usr/bin/env bash
# One command to get a fresh Claude workspace ready for Pulse:
#   - Android build toolchain in /tmp/tc   (aapt2, Android 35 jar, Kotlin 1.9, dx, uber-apk-signer 1.3.0)
#   - Pulse source: /home/claude/pulse-island (git) and /home/claude/AuraGlass (working copy)
#   - Promo-video engine in /home/claude/ad50 (skia-python + Inter Display fonts)
# Usage (from this folder):  bash setup.sh
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)

echo "▸ Toolchain"
mkdir -p /tmp/tc/prebuilt/linux
cp "$HERE"/toolchain/{pub35.jar,stdlib-clean.jar,dx.jar,signer.jar} /tmp/tc/
cp "$HERE/toolchain/aapt2" /tmp/tc/prebuilt/linux/aapt2_64 && chmod +x /tmp/tc/prebuilt/linux/aapt2_64
ln -sf /tmp/tc/prebuilt/linux/aapt2_64 /tmp/tc/aapt2
rm -rf /tmp/tc/k19 && mkdir -p /tmp/tc/k19 && unzip -q "$HERE/toolchain/k19.zip" -d /tmp/tc/k19
chmod +x /tmp/tc/k19/kotlinc/bin/*

echo "▸ Pulse source"
cd /home/claude
if [ ! -d pulse-island/.git ]; then git clone -q https://github.com/rikusday-arch/Pulse- pulse-island; fi
(cd pulse-island && git pull -q || true)
rm -rf AuraGlass && mkdir -p AuraGlass && cp -r pulse-island/app AuraGlass/app && cp pulse-island/build.sh AuraGlass/ && chmod +x AuraGlass/build.sh
mkdir -p /home/claude/out

echo "▸ Video engine"
mkdir -p ~/.fonts && cp "$HERE"/video/fonts/*.otf ~/.fonts/ && (fc-cache -f >/dev/null 2>&1 || true)
pip install -q --break-system-packages skia-python==144.1 2>/dev/null || pip install -q skia-python==144.1
mkdir -p /home/claude/ad50 && cp "$HERE"/video/*.* /home/claude/ad50/
cp "$HERE/video/pulse.svg" /tmp/pulse.svg

echo "▸ Test build"
cd /home/claude/AuraGlass && ./build.sh >/tmp/setup-build.log 2>&1 && ls -la AuraGlass.apk && echo "✓ Ready: build with  cd /home/claude/AuraGlass && ./build.sh"
