#!/usr/bin/env bash
# Install shiori-mokuro: a CPU-only venv with mokuro, plus a launcher on PATH.
# Safe to re-run: it reuses the venv and refreshes the installed script.
set -euo pipefail

VENV="${MOKURO_VENV:-$HOME/.local/opt/mokuro-venv}"
BIN_DIR="${BIN_DIR:-$HOME/.local/bin}"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if ! command -v uv >/dev/null 2>&1; then
  echo "install.sh needs uv (https://docs.astral.sh/uv/)" >&2
  exit 1
fi

# Python 3.12: mokuro's stack (torch, opencv, scipy) has wheels for it.
if [ ! -x "$VENV/bin/python" ]; then
  uv venv --python 3.12 "$VENV"
fi

# CPU-only torch first, from PyTorch's CPU index, so pip does not pull the
# multi-GB CUDA build. This machine has no NVIDIA GPU.
uv pip install --python "$VENV/bin/python" \
  --index-url https://download.pytorch.org/whl/cpu torch torchvision
uv pip install --python "$VENV/bin/python" mokuro pillow pytest

# Copy the script into the venv so the launcher keeps working if this
# git worktree moves or is deleted.
mkdir -p "$VENV/share/shiori-mokuro" "$BIN_DIR"
cp "$HERE/shiori_mokuro.py" "$VENV/share/shiori-mokuro/shiori_mokuro.py"

cat > "$BIN_DIR/shiori-mokuro" <<EOF
#!/bin/sh
exec "$VENV/bin/python" "$VENV/share/shiori-mokuro/shiori_mokuro.py" "\$@"
EOF
chmod +x "$BIN_DIR/shiori-mokuro"

echo "Installed: $BIN_DIR/shiori-mokuro (mokuro $("$VENV/bin/python" -c 'import mokuro; print(mokuro.__version__)'))"
echo "The OCR models (~450 MB) download on the first real run."
