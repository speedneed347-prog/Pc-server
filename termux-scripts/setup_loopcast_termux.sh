#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail

echo "=== LoopCast Studio — Termux Mobile Processing Engine Setup ==="
mkdir -p ~/.termux ~/loopcast/media ~/loopcast/downloads ~/loopcast/recordings ~/loopcast/converted

if ! grep -q "allow-external-apps" ~/.termux/termux.properties 2>/dev/null; then
  echo "allow-external-apps = true" >> ~/.termux/termux.properties
  echo "Enabled allow-external-apps = true in ~/.termux/termux.properties"
fi

pkg update -y
pkg install -y ffmpeg python
pip install -U yt-dlp
termux-setup-storage || true
termux-reload-settings || true

echo ""
echo "Verification:"
echo "  FFmpeg : $(ffmpeg -version | head -n 1)"
echo "  Python : $(python3 --version)"
echo "  yt-dlp : $(yt-dlp --version)"
echo "Setup complete! Return to LoopCast Studio -> Engine Manager -> Verify."
