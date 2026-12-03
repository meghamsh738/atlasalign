# AtlasAlign Assistant

Ask Codex or Claude Code to preview an atlas border on a section you choose. AtlasAlign runs on the computer with Fiji and creates a new PNG for each attempt. In Fiji you can continue using the usual alignment, ROI and export controls.

## Connect from this Mac

If you received a prepared workspace, open **Connect AtlasAlign.command** in that folder, choose your client, and start a new chat there. Try **“List my sections. Preview S40 and C, then open both overlays in Fiji.”** The connector can tell you when the fit produced a draft or when manual review is needed.

## Set up another computer

Use an AtlasAlign Fiji installation with the border preview feature, its verified Allen mouse atlas cache, Python 3.11 or newer, and a folder containing the TIFF sections you want to make available. The packaged connector includes the compiled Java helper. Source checkouts can build it with the instructions below.

1. Extract the connector ZIP to a permanent folder. From that folder, install the MCP library into a Python environment.

   ```sh
   python3 -m venv .venv
   .venv/bin/python -m pip install -r requirements.txt
   ```

2. Create a configuration for your sections. Choose your own folders. The output folder holds generated previews. On Windows use the virtual environment's `Scripts/python.exe`.

   ```sh
   .venv/bin/python atlasalign_assistant.py setup --config sections.json \
     --fiji "/path/to/Fiji" --atlas "/path/to/allen_mouse_25um" \
     --sections "/path/to/prepared-sections" --output "/path/to/border-previews"
   ```

3. Run the printed command for your client, then start a new session. Any local MCP client that supports standard input/output can run the same Python executable with `atlasalign_assistant.py serve --config /path/to/sections.json`. To print the registration commands again, use `clients --config sections.json`.

Each TIFF gets an ID in `sections.json`. You can give it a shorter ID. An optional `initial_level` supplies the starting atlas slice, indexed from zero. Choose C, Z and T in your request when needed. Those indices start at **1**. Point the connector at single-series TIFF sections when working with whole-slide scans. On Linux or Windows, set `fiji_launcher` in the configuration to the full path of the Fiji executable for opening the PNG.

## What the researcher sees

- `list_sections` shows the configured section IDs.
- `preview_border` calls the installed AtlasAlign code and returns the status, warnings and preview ID. A starting plane can be specified in the request or the section configuration. The connector uses the plugin fallback level 264 when neither is supplied. This release does not run a fresh DeepSlice prediction.
- `open_border_overlay` opens a generated PNG in Fiji for visual inspection. It opens a picture of the draft. To edit or accept an alignment, use the normal AtlasAlign review window. If Fiji cannot open a window, `python atlasalign_assistant.py locate --config sections.json PREVIEW_ID` prints the PNG path locally.
- Local display is the default. The AI client receives section IDs, preview IDs and calculation details. Your folder paths and reviewer notes stay local. If you want an image-capable assistant to see the tissue too, enable `"share_previews": true` in the configuration, restart the connection, approve that specific PNG locally with `python atlasalign_assistant.py allow-image --config sections.json PREVIEW_ID`, then ask the assistant to show it. This enables `share_border_overlay` for that client. Choose section IDs you are comfortable sharing.

A partial section can yield a plausible outer border even when its midline is misplaced. Inspect the midline, any cut edge and internal landmarks before using the draft for ROI placement.

## Use your own OpenAI API key

For direct API access, run the optional command in the same Python environment. Set `OPENAI_API_KEY` in your local environment, and choose a model available to your API account. API usage is billed through that account.

```sh
.venv/bin/python ask_openai.py --config sections.json --model YOUR_MODEL "Preview the border for S40."
```

This command sends your typed prompt and a limited text summary to OpenAI. Use section IDs in your prompt and keep sensitive filenames out of the question. It prints local output paths on your computer. The command keeps generated images and reviewer notes local. It can optionally open the PNG in Fiji with `--open`. Codex and Claude Code users can use the MCP connection with their existing assistant.

## Build from source

Use the JDK that matches your AtlasAlign Fiji installation. The tested build uses Java 21.

```sh
python3 build_helper.py --fiji "/path/to/Fiji" --jdk "/path/to/jdk-home"
.venv/bin/python -m unittest discover -s . -p 'test_*.py'
```

The connector uses the installed plugin and atlas. Its Java helper must match the plugin's review API. Keep the helper and connector together when moving them.

[Codex MCP guide](https://developers.openai.com/codex/mcp/) · [Claude Code MCP guide](https://code.claude.com/docs/en/mcp)
