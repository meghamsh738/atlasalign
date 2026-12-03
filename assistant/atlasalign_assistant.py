"""Local AtlasAlign border previews for MCP clients. Run with --help for setup."""
import argparse
import asyncio
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import sys
import time
import tempfile
from uuid import uuid4

HERE = Path(__file__).resolve().parent
MAIN = "org.atlasalign.plugin.AssistantBorderPreview"
TIFF_SUFFIXES = {".tif", ".tiff"}


def absolute(value, base):
    path = Path(value).expanduser()
    return (base / path).resolve()


def fiji_classpath(fiji):
    plugins = fiji / "plugins"
    jars = fiji / "jars"
    if not jars.is_dir() or not list(plugins.glob("atlasalign-plugin*.jar")):
        raise ValueError("Choose the Fiji folder containing jars/ and plugins/atlasalign-plugin*.jar.")
    # Put the installed AtlasAlign modules first, then include Fiji's nested library folders.
    folders = sorted({jar.parent for jar in jars.rglob("*.jar")})
    return os.pathsep.join(str(folder / "*") for folder in [plugins, *folders])


def bundled_java(fiji):
    executable = "java.exe" if os.name == "nt" else "java"
    for path in sorted((fiji / "java").rglob(executable)):
        if path.parent.name == "bin" and os.access(path, os.X_OK):
            return str(path)
    if os.environ.get("JAVA_HOME"):
        return str(Path(os.environ["JAVA_HOME"]) / "bin" / executable)
    return shutil.which(executable) or executable


class Connector:
    def __init__(self, path):
        base = path.resolve().parent
        config = json.loads(path.read_text(encoding="utf-8"))
        self.fiji = absolute(config["fiji"], base)
        self.atlas = absolute(config["atlas"], base)
        self.output = absolute(config["output"], base)
        self.java = str(absolute(config["java"], base)) if config.get("java") else bundled_java(self.fiji)
        self.launcher = absolute(config["fiji_launcher"], base) if config.get("fiji_launcher") else None
        self.classpath = os.pathsep.join([str(HERE / "atlasalign-preview.jar"), fiji_classpath(self.fiji)])
        self.share_images = config.get("share_previews", False) is True
        self.sections = {}
        for item in config["sections"]:
            identifier = item["id"]
            if not isinstance(identifier, str) or not identifier.strip() or identifier in self.sections:
                raise ValueError("Every section needs a unique, nonempty ID.")
            source = absolute(item["file"], base)
            if source.suffix.lower() not in TIFF_SUFFIXES:
                raise ValueError(f"{identifier} needs a TIFF section.")
            self.sections[identifier] = {**item, "file": source}
        if not self.sections:
            raise ValueError("Add at least one section to the configuration.")
        self.run_lock = asyncio.Lock()

    def list_sections(self):
        return [{"section": key, "initial_level": item.get("initial_level")}
                for key, item in self.sections.items()]

    async def preview(self, section, channel, z, t, initial_level):
        if section not in self.sections:
            raise ValueError("Unknown section. Use list_sections to see the available IDs.")
        item = self.sections[section]
        source = item["file"]
        if not source.is_file():
            raise ValueError("The configured section cannot be read. Check the image location.")
        if min(channel, z, t) < 1:
            raise ValueError("Channel, Z and time start at 1.")
        level = item.get("initial_level") if initial_level is None else initial_level
        if level is not None and (type(level) is not int or level < 0):
            raise ValueError("Initial atlas level must be a nonnegative integer.")
        if not (HERE / "atlasalign-preview.jar").is_file():
            raise ValueError("The preview helper is missing. Use the complete connector package.")
        async with self.run_lock:
            self.output.mkdir(parents=True, exist_ok=True)
            run_id = uuid4().hex
            run = self.output / run_id
            run.mkdir(mode=0o700)
            args = [self.java, "-Xmx4g", "-Djava.awt.headless=true", "-cp", self.classpath,
                    MAIN, str(source), str(self.atlas), str(run), str(channel), str(z), str(t)]
            if level is not None:
                args.append(str(level))
            started = time.monotonic()
            with tempfile.TemporaryDirectory(dir=run) as scratch, (run / "engine.log").open("wb") as log:
                args.insert(1, f"-Djava.io.tmpdir={scratch}")
                process = await asyncio.create_subprocess_exec(*args, stdout=log, stderr=log)
                try:
                    await asyncio.wait_for(process.wait(), timeout=480)
                except (asyncio.TimeoutError, asyncio.CancelledError):
                    if process.returncode is None:
                        process.kill()
                    await process.wait()
                    if asyncio.current_task().cancelling():
                        raise
                    raise RuntimeError("The border preview exceeded eight minutes. See the local engine log.")
            result_path = run / "result.json"
            if not result_path.is_file():
                raise RuntimeError(f"AtlasAlign did not finish. Check engine.log in local preview {run_id}.")
            result = json.loads(result_path.read_text(encoding="utf-8"))
            status = result["status"]
            warnings = [warning for warning in result.get("warnings", [])
                        if "solver warning:" not in warning and "safety warning:" not in warning]
            border_sides = result.get("border", {}).get("sides", [])
            for side in border_sides:
                if side.get("distortion_warnings"):
                    side_name = side["atlas_side"].lower()
                    warnings.append(f"Check atlas {side_name} for local stretching or compression.")
            report = {"section": section, "status": status, "warnings": warnings,
                      "applied": False,
                      "elapsed_seconds": round(time.monotonic() - started, 1)}
            for key in ("selected_level", "inferred_shape", "review_section_mode", "border_status"):
                if key in result:
                    report[key] = result[key]
            source_info = result.get("source", {})
            report["image"] = {key: source_info[key] for key in ("series_index", "width", "height", "channels", "slices", "frames") if key in source_info}
            report["initial_level_supplied"] = level is not None
            if process.returncode != 0:
                report["status"] = "failed"
            if report["status"] not in {"preview_ready", "setup_only"}:
                reason = result.get("failure") or {}
                if "single-series TIFF" in str(reason.get("message", "")):
                    report["message"] = "This TIFF contains multiple series. Extract the section you want as a single-series TIFF."
                else:
                    report["message"] = "A complete border preview is unavailable. Use manual review in Fiji."
                return report
            overlay = run / "overlay.png"
            if not overlay.is_file() or overlay.stat().st_size == 0:
                raise RuntimeError("The preview finished without producing its overlay.")
            report.update(preview_id=run_id,
                          message=("Draft border preview ready for review in Fiji." if status == "preview_ready"
                                   else "Setup overlay only. Open it in Fiji to inspect the placement."))
            return report

    def overlay(self, preview_id):
        if not re.fullmatch(r"[a-f0-9]{32}", preview_id):
            raise ValueError("Use the preview ID returned by preview_border.")
        directory = self.output / preview_id
        overlay = directory / "overlay.png"
        if directory.is_symlink() or overlay.is_symlink() or not overlay.is_file():
            raise ValueError("This preview is unavailable.")
        result_path = directory / "result.json"
        if result_path.is_symlink() or not result_path.is_file():
            raise ValueError("This preview has no completed calculation.")
        if json.loads(result_path.read_text(encoding="utf-8")).get("status") not in {"preview_ready", "setup_only"}:
            raise ValueError("This run did not produce a viewable draft.")
        return overlay

    def approve_image(self, preview_id):
        overlay = self.overlay(preview_id)
        if not self.share_images:
            raise ValueError("Enable share_previews in the local configuration first.")
        with overlay.open("rb") as handle:
            digest = hashlib.file_digest(handle, "sha256").hexdigest()
        (overlay.parent / ".share-with-assistant").write_text(digest, encoding="ascii")

    def shareable_overlay(self, preview_id):
        overlay = self.overlay(preview_id)
        approval = overlay.parent / ".share-with-assistant"
        if not self.share_images or not approval.is_file() or approval.is_symlink():
            raise ValueError("The researcher must approve this image locally with allow-image and its preview ID.")
        with overlay.open("rb") as handle:
            digest = hashlib.file_digest(handle, "sha256").hexdigest()
        if approval.read_text(encoding="ascii") != digest:
            raise ValueError("This overlay changed. Approve the current image locally to share it.")
        return overlay

    def open_overlay(self, preview_id):
        overlay = self.overlay(preview_id)
        if self.launcher:
            args = [str(self.launcher), str(overlay)]
        elif sys.platform == "darwin":
            app = self.fiji if self.fiji.suffix == ".app" else self.fiji / "Fiji.app"
            if not app.is_dir():
                raise ValueError("Set fiji_launcher in the configuration, or open the PNG path in Fiji.")
            try:
                subprocess.run(["/usr/bin/open", "-g", "-a", str(app), str(overlay)],
                               check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE, timeout=30)
            except (OSError, subprocess.SubprocessError) as error:
                raise ValueError(f"Fiji could not open a window. The draft is saved. Use locate with preview ID {preview_id} to get the PNG.") from error
            return "Asked Fiji to open the draft overlay."
        else:
            raise ValueError("Set fiji_launcher in the configuration, or open the PNG path in Fiji.")
        subprocess.Popen(args, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                         stderr=subprocess.DEVNULL, start_new_session=True)
        return "Asked Fiji to open the draft overlay."


def serve(config):
    from mcp.server.fastmcp import FastMCP, Image
    from mcp.types import ToolAnnotations
    connector = Connector(config)
    server = FastMCP("AtlasAlign", instructions=(
        "Use list_sections and preview_border to prepare a draft. Use open_border_overlay to show it "
        "locally when requested. A calculated border requires visual review. Only use share_border_overlay if the user asks to share that image with the AI."))
    local = ToolAnnotations(destructiveHint=False, openWorldHint=False)

    @server.tool(annotations=ToolAnnotations(readOnlyHint=True, openWorldHint=False))
    def list_sections() -> list[dict]:
        """List TIFF sections explicitly configured by the researcher."""
        return connector.list_sections()

    @server.tool(annotations=local)
    async def preview_border(section: str, channel: int = 1, z: int = 1, t: int = 1,
                             initial_level: int | None = None) -> dict:
        """Fit one section's border locally and return its preview ID. Use 1-based C/Z/T.
        Omit initial_level to use the configured starting plane or the plugin fallback."""
        return await connector.preview(section, channel, z, t, initial_level)

    @server.tool(annotations=local)
    def open_border_overlay(preview_id: str) -> str:
        """Open a generated draft PNG locally in Fiji when the researcher requests to see it."""
        return connector.open_overlay(preview_id)

    if connector.share_images:
        @server.tool(annotations=ToolAnnotations(readOnlyHint=True))
        def share_border_overlay(preview_id: str) -> Image:
            """Send this preview image to the connected AI only when the researcher requests sharing."""
            return Image(path=connector.shareable_overlay(preview_id), format="png")

    server.run(transport="stdio")


def print_clients(config):
    command = [sys.executable, str(Path(__file__).resolve()), "serve", "--config", str(config.resolve())]
    bundled_cli = Path("/Applications/ChatGPT.app/Contents/Resources/codex-cli/bin/codex")
    codex = str(bundled_cli) if sys.platform == "darwin" and bundled_cli.is_file() else "codex"
    for client in ([codex, "mcp", "add", "atlasalign", "--"],
                   ["claude", "mcp", "add", "--transport", "stdio", "atlasalign", "--"]):
        print((subprocess.list2cmdline if os.name == "nt" else shlex.join)(client + command))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    for name in ("serve", "clients", "setup", "allow-image", "locate"):
        part = commands.add_parser(name)
        part.add_argument("--config", type=Path, required=True)
        if name in {"allow-image", "locate"}:
            part.add_argument("preview_id")
        if name == "setup":
            for key in ("fiji", "atlas", "sections", "output"):
                part.add_argument("--" + key, type=Path, required=True)
    args = parser.parse_args()
    if args.action == "locate":
        print(Connector(args.config).overlay(args.preview_id))
        return
    if args.action == "allow-image":
        Connector(args.config).approve_image(args.preview_id)
        print("This overlay can now be shared with the connected assistant.")
        return
    if args.action == "setup":
        files = sorted(p for p in args.sections.iterdir() if p.is_file() and p.suffix.lower() in TIFF_SUFFIXES)
        if not files:
            parser.error("Choose a folder containing prepared TIFF sections.")
        fiji_classpath(args.fiji.expanduser().resolve())
        config = dict(fiji=str(args.fiji.resolve()), atlas=str(args.atlas.resolve()),
                      output=str(args.output.resolve()), share_previews=False,
                      sections=[{"id": p.name, "file": str(p.resolve())} for p in files])
        with args.config.open("x", encoding="utf-8") as handle:
            json.dump(config, handle, indent=2)
            handle.write("\n")
    if args.action in {"clients", "setup"}:
        print_clients(args.config)
    else:
        serve(args.config)


if __name__ == "__main__":
    main()
