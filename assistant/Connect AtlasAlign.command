#!/bin/bash
set -eu
cd "$(dirname "$0")"
dir="$PWD"
config="$dir/sections.json"
interpreter="${ATLASALIGN_PYTHON:-$dir/.venv/bin/python}"
if [ ! -x "$interpreter" ] && [ -f "$dir/python-path.txt" ]; then
    IFS= read -r interpreter < "$dir/python-path.txt"
fi
if [ ! -x "$interpreter" ] || [ ! -f "$config" ]; then
    echo "Complete the setup in README.md to choose your Fiji installation and TIFF sections."
    read -r -p "Press Return to close. " _
    exit 1
fi
export PATH="$HOME/.local/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"
echo "Connect this AtlasAlign section collection to an assistant on your Mac."
echo "1. Codex"
echo "2. Claude Code"
echo "3. Print connection commands"
echo "4. Close"
read -r -p "Choose 1–4: " choice
codex_cli=codex
if [ -x "/Applications/ChatGPT.app/Contents/Resources/codex-cli/bin/codex" ]; then
    codex_cli="/Applications/ChatGPT.app/Contents/Resources/codex-cli/bin/codex"
fi
case "$choice" in
    1) "$codex_cli" mcp add atlasalign -- "$interpreter" "$dir/atlasalign_assistant.py" serve --config "$config" ;;
    2) claude mcp add --scope user --transport stdio atlasalign -- "$interpreter" "$dir/atlasalign_assistant.py" serve --config "$config" ;;
    3) "$interpreter" "$dir/atlasalign_assistant.py" clients --config "$config" ;;
    *) exit 0 ;;
esac
echo "After registering the connection, restart your assistant and ask it to list your sections."
read -r -p "Press Return to close. " _
