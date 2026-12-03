"""Ask OpenAI about local AtlasAlign sections through the MCP server.

Run with the Python environment that has ``mcp==1.30.0`` installed. The OpenAI
API receives the prompt and limited section/preview metadata; image bytes,
reviewer notes, configuration paths, and generated file paths stay local.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import os
from pathlib import Path
import re
import sys
from typing import Any, Callable
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen


HERE = Path(__file__).resolve().parent
RESPONSES_URL = "https://api.openai.com/v1/responses"
DEFAULT_MODEL = os.environ.get("OPENAI_MODEL")
DEFAULT_MAX_TOOL_ROUNDS = 5
MAX_TOOL_CALLS = 16
PREVIEW_ID_RE = re.compile(r"^[a-f0-9]{32}$")
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
WINDOWS_ABSOLUTE_PATH_RE = re.compile(r"^[A-Za-z]:[\\/]")
PROMPT_PATH_PREFIX = r"(?:~[/\\]|//|\\\\|/(?!/)|[A-Za-z]:[/\\])"
PROMPT_PATH_RE = re.compile(
    r'"' + PROMPT_PATH_PREFIX + r'[^"\r\n]+"|'
    + r"'" + PROMPT_PATH_PREFIX + r"[^'\r\n]+'|"
    + r"(?<![\w:/])" + PROMPT_PATH_PREFIX + r'''[^\s"'<>]+'''
)

SYSTEM_INSTRUCTIONS = (
    "You are a helper for local AtlasAlign border previews. Use only the "
    "provided local tools. Explain that previews are drafts for researcher "
    "review. Never request, reveal, or infer local file paths or reviewer "
    "notes. Preview images stay on the user's computer. Half sections and "
    "clipped or cut edges are uncertain: do not infer a complete anatomical "
    "border across missing tissue or treat a clipped edge as the true border. "
    "State that placement there needs visual researcher review in Fiji. If the "
    "open tool is available, use it only when the user explicitly asks to open a preview. "
    "Check overlay_available before saying a preview image can be opened or viewed."
)

SAFE_PREVIEW_WARNINGS = frozenset(
    {
        "Half-section placement uses the selected visible atlas side. Check the cut edge, midline, and any remaining opposite-side tissue before judging placement.",
        "Shape screening flagged possible missing tissue. Check the midline and any cut edge.",
        "The bilateral shape needs an explicit shape and side choice before a Border fit can be interpreted.",
        "Two separated tissue pieces are fitted independently; a single continuous Border fit is unavailable for this preview.",
        "The production workflow requires an explicit section-shape choice before Border fitting.",
        "No alignment was accepted or saved.",
    }
)
SAFE_FLAG_NAMES = frozenset(
    {
        "half_section",
        "cut_edge",
        "possible_missing_tissue",
        "shape_choice_required",
        "separated_pieces",
        "setup_only",
        "border_complete",
    }
)


class OpenAIRequestError(RuntimeError):
    """An API request failed or returned an unusable response."""


class LocalMcpError(RuntimeError):
    """The local MCP bridge could not perform a requested operation."""


def openai_tools(allow_open: bool) -> list[dict[str, Any]]:
    """Return the narrowly scoped OpenAI function tools for this CLI."""
    tools: list[dict[str, Any]] = [
        {
            "type": "function",
            "name": "list_sections",
            "description": "List section IDs and configured starting levels.",
            "parameters": {
                "type": "object",
                "properties": {},
                "required": [],
                "additionalProperties": False,
            },
            "strict": True,
        },
        {
            "type": "function",
            "name": "preview_border",
            "description": (
                "Make a local draft border preview for one listed section. "
                "This does not apply or save an atlas alignment."
            ),
            "parameters": {
                "type": "object",
                "properties": {
                    "section": {"type": "string"},
                    "channel": {"type": ["integer", "null"]},
                    "z": {"type": ["integer", "null"]},
                    "t": {"type": ["integer", "null"]},
                    "initial_level": {"type": ["integer", "null"]},
                },
                "required": ["section", "channel", "z", "t", "initial_level"],
                "additionalProperties": False,
            },
            "strict": True,
        },
    ]
    if allow_open:
        tools.append(
            {
                "type": "function",
                "name": "open_border_overlay",
                "description": (
                    "Open a draft overlay created in this CLI session in Fiji, "
                    "only when the user asked to see it."
                ),
                "parameters": {
                    "type": "object",
                    "properties": {"preview_id": {"type": "string"}},
                    "required": ["preview_id"],
                    "additionalProperties": False,
                },
                "strict": True,
            }
        )
    return tools


def redact_prompt_paths(prompt: str) -> str:
    """Remove absolute, home-relative, and UNC paths before sending prompt text online."""
    return PROMPT_PATH_RE.sub("[local path omitted]", prompt)


def local_output_directory(config_path: Path) -> Path:
    """Read the output folder locally, using the MCP server's config-relative rule."""
    try:
        config = json.loads(config_path.read_text(encoding="utf-8"))
        output = Path(config["output"]).expanduser()
    except (OSError, KeyError, TypeError, json.JSONDecodeError):
        raise ValueError("The local configuration needs a valid output folder.") from None
    return (output if output.is_absolute() else config_path.parent / output).resolve()


def verified_overlay_path(output_dir: Path | None, preview_id: str) -> Path | None:
    """Find a PNG only by validated preview ID and verify its local result record."""
    if output_dir is None or not PREVIEW_ID_RE.fullmatch(preview_id):
        return None
    run_dir = output_dir / preview_id
    overlay = run_dir / "overlay.png"
    result_path = run_dir / "result.json"
    try:
        if run_dir.is_symlink() or overlay.is_symlink() or result_path.is_symlink():
            return None
        if not overlay.is_file() or overlay.stat().st_size <= 8 or not result_path.is_file():
            return None
        with overlay.open("rb") as handle:
            if handle.read(len(PNG_SIGNATURE)) != PNG_SIGNATURE:
                return None
        result = json.loads(result_path.read_text(encoding="utf-8"))
        if not isinstance(result, dict) or result.get("status") != "preview_ready":
            return None
        return overlay.resolve()
    except (OSError, json.JSONDecodeError):
        return None


def post_responses(payload: dict[str, Any], api_key: str, timeout: float = 90) -> dict[str, Any]:
    """Send one JSON request to the OpenAI Responses API using stdlib HTTPS."""
    request = Request(
        RESPONSES_URL,
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        headers={
            "Authorization": f"Bearer {api_key}",
            "Content-Type": "application/json",
        },
        method="POST",
    )
    try:
        with urlopen(request, timeout=timeout) as response:
            data = response.read()
    except HTTPError as exc:
        try:
            body = json.loads(exc.read().decode("utf-8", errors="replace"))
            message = body.get("error", {}).get("message", "")
        except (json.JSONDecodeError, AttributeError, TypeError):
            message = ""
        detail = f": {message[:400]}" if isinstance(message, str) and message else ""
        raise OpenAIRequestError(f"OpenAI API returned HTTP {exc.code}{detail}") from None
    except URLError as exc:
        reason = getattr(exc, "reason", None)
        description = str(reason)[:240] if reason else "connection failed"
        raise OpenAIRequestError(f"Could not reach the OpenAI API: {description}") from None
    except TimeoutError:
        raise OpenAIRequestError(f"OpenAI API request timed out after {timeout:g} seconds") from None

    try:
        result = json.loads(data.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError):
        raise OpenAIRequestError("OpenAI API returned invalid JSON") from None
    if not isinstance(result, dict):
        raise OpenAIRequestError("OpenAI API returned an unexpected response")
    return result


def _safe_display_id(value: Any) -> bool:
    if not isinstance(value, str) or not value.strip() or len(value) > 160:
        return False
    if Path(value).is_absolute() or WINDOWS_ABSOLUTE_PATH_RE.match(value):
        return False
    if "/" in value or "\\" in value or "\x00" in value:
        return False
    return all(ord(ch) >= 32 for ch in value)


def decode_mcp_result(result: Any) -> Any:
    """Unwrap an MCP call result without forwarding raw error text."""
    if getattr(result, "isError", False):
        raise LocalMcpError("The local AtlasAlign tool reported an error.")

    structured = getattr(result, "structuredContent", None)
    if structured is not None:
        if isinstance(structured, dict) and set(structured) == {"result"}:
            return structured["result"]
        return structured

    content = getattr(result, "content", None) or []
    for item in content:
        if getattr(item, "type", None) == "text":
            text = getattr(item, "text", "")
            try:
                return json.loads(text)
            except (TypeError, json.JSONDecodeError):
                return text
    raise LocalMcpError("The local AtlasAlign tool returned no usable result.")


def validate_tool_arguments(name: str, arguments: Any, allow_open: bool) -> dict[str, Any]:
    """Check function arguments again before calling the local MCP server."""
    if not isinstance(arguments, dict):
        raise ValueError("arguments must be a JSON object")
    if name == "list_sections":
        if arguments:
            raise ValueError("list_sections takes no arguments")
        return {}
    if name == "preview_border":
        allowed = {"section", "channel", "z", "t", "initial_level"}
        if set(arguments) - allowed or not isinstance(arguments.get("section"), str):
            raise ValueError("invalid preview_border arguments")
        clean: dict[str, Any] = {"section": arguments["section"]}
        for key in ("channel", "z", "t", "initial_level"):
            value = arguments.get(key)
            if value is not None and type(value) is not int:
                raise ValueError("preview indices and level must be integers or null")
            if value is not None:
                clean[key] = value
        return clean
    if name == "open_border_overlay" and allow_open:
        if set(arguments) != {"preview_id"} or not isinstance(arguments["preview_id"], str):
            raise ValueError("invalid open_border_overlay arguments")
        return {"preview_id": arguments["preview_id"]}
    raise ValueError("tool is not enabled")


class LocalMcpBridge:
    """Whitelist and sanitize calls to the project's real stdio MCP server."""

    def __init__(
        self,
        session: Any,
        allow_open: bool,
        path_printer: Callable[[str], None] | None = None,
        output_dir: Path | None = None,
    ):
        self.session = session
        self.allow_open = allow_open
        self.path_printer = path_printer or (lambda path: print(f"Draft overlay saved locally: {path}", flush=True))
        self.output_dir = output_dir
        self.section_ids: dict[str, str] = {}
        self.preview_ids: set[str] = set()

    async def verify_tools(self) -> None:
        response = await self.session.list_tools()
        actual = {tool.name for tool in response.tools}
        required = {"list_sections", "preview_border"}
        if not required.issubset(actual):
            raise LocalMcpError("The configured MCP server is missing a required AtlasAlign tool.")
        if self.allow_open and "open_border_overlay" not in actual:
            raise LocalMcpError("--open was requested, but the MCP server has no open_border_overlay tool.")

    async def _call(self, name: str, arguments: dict[str, Any]) -> Any:
        from datetime import timedelta

        try:
            result = await self.session.call_tool(
                name,
                arguments,
                read_timeout_seconds=timedelta(seconds=500),
            )
        except Exception:
            raise LocalMcpError("The local AtlasAlign tool could not be reached.") from None
        return decode_mcp_result(result)

    async def _sections(self) -> dict[str, Any]:
        result = await self._call("list_sections", {})
        if not isinstance(result, list):
            raise LocalMcpError("The local AtlasAlign section list was not usable.")

        self.section_ids.clear()
        safe_sections: list[dict[str, Any]] = []
        for index, item in enumerate(result, start=1):
            if not isinstance(item, dict):
                continue
            original_id = item.get("section")
            if not isinstance(original_id, str) or not original_id:
                continue
            display_id = original_id
            if not _safe_display_id(display_id) or display_id in self.section_ids:
                display_id = f"configured_section_{index}"
                while display_id in self.section_ids:
                    display_id += "_"
            self.section_ids[display_id] = original_id
            section: dict[str, Any] = {"section": display_id}
            level = item.get("initial_level")
            if level is None or type(level) is int:
                section["initial_level"] = level
            safe_sections.append(section)
        return {"sections": safe_sections}

    async def call(self, name: str, arguments: Any) -> dict[str, Any]:
        try:
            clean = validate_tool_arguments(name, arguments, self.allow_open)
        except ValueError:
            return {"status": "error", "message": "The requested tool call had invalid arguments."}

        if name == "list_sections":
            try:
                return await self._sections()
            except LocalMcpError:
                return {"status": "error", "message": "The local section list is unavailable."}

        if name == "preview_border":
            if not self.section_ids:
                try:
                    await self._sections()
                except LocalMcpError:
                    return {"status": "error", "message": "The local section list is unavailable."}
            display_id = clean["section"]
            local_id = self.section_ids.get(display_id)
            if local_id is None:
                return {"status": "error", "message": "That section is not in the local section list."}
            local_arguments = {**clean, "section": local_id}
            try:
                raw = await self._call(name, local_arguments)
            except LocalMcpError:
                return {"status": "error", "message": "The local preview did not complete."}
            if not isinstance(raw, dict):
                return {"status": "error", "message": "The local preview result was not usable."}

            status = "preview_ready" if raw.get("status") == "preview_ready" else "unavailable"
            safe: dict[str, Any] = {
                "section": display_id,
                "status": status,
                "message": (
                    "Draft preview is ready for local review in Fiji."
                    if status == "preview_ready"
                    else "A complete draft preview is unavailable."
                ),
            }
            selected_level = raw.get("selected_level")
            if type(selected_level) is int:
                safe["selected_level"] = selected_level
            flags = raw.get("flags")
            if isinstance(flags, dict):
                safe_flags = {
                    key: value
                    for key, value in flags.items()
                    if key in SAFE_FLAG_NAMES and type(value) is bool
                }
                if safe_flags:
                    safe["flags"] = safe_flags
            warnings = raw.get("warnings")
            if isinstance(warnings, list):
                safe_warnings = [
                    warning
                    for warning in warnings
                    if isinstance(warning, str) and warning in SAFE_PREVIEW_WARNINGS
                ]
                if safe_warnings:
                    safe["warnings"] = safe_warnings
            preview_id = raw.get("preview_id")
            if status == "preview_ready" and isinstance(preview_id, str) and PREVIEW_ID_RE.fullmatch(preview_id):
                safe["preview_id"] = preview_id
                path = verified_overlay_path(self.output_dir, preview_id)
                safe["overlay_available"] = path is not None
                if path is not None:
                    self.preview_ids.add(preview_id)
                    self.path_printer(str(path))
                else:
                    safe["message"] = (
                        "The local report says a draft preview completed, but its saved PNG "
                        "could not be verified in the configured output folder."
                    )
            elif status == "preview_ready":
                safe["status"] = "unavailable"
                safe["message"] = "The local preview ID could not be verified."
            return safe

        if name == "open_border_overlay" and self.allow_open:
            preview_id = clean["preview_id"]
            if not PREVIEW_ID_RE.fullmatch(preview_id) or preview_id not in self.preview_ids:
                return {"status": "error", "message": "Only a preview created in this CLI session can be opened."}
            try:
                await self._call(name, {"preview_id": preview_id})
            except LocalMcpError:
                return {"status": "error", "message": "Fiji could not open that local draft preview."}
            return {"status": "opened", "message": "Asked Fiji to open the local draft preview."}

        return {"status": "error", "message": "That local tool is not enabled."}


def response_text(response: dict[str, Any]) -> str | None:
    output = response.get("output")
    if not isinstance(output, list):
        raise OpenAIRequestError("OpenAI API response had no output list")
    parts: list[str] = []
    for item in output:
        if not isinstance(item, dict) or item.get("type") != "message":
            continue
        content = item.get("content")
        if not isinstance(content, list):
            continue
        for block in content:
            if isinstance(block, dict) and block.get("type") == "output_text":
                text = block.get("text")
                if isinstance(text, str):
                    parts.append(text)
    return "\n".join(parts).strip() or None


async def run_conversation(
    prompt: str,
    model: str,
    api_key: str,
    bridge: LocalMcpBridge,
    transport: Callable[..., dict[str, Any]] = post_responses,
    max_tool_rounds: int = DEFAULT_MAX_TOOL_ROUNDS,
) -> str:
    """Run a bounded Responses function-calling loop with sanitized MCP data."""
    if max_tool_rounds < 1:
        raise ValueError("max_tool_rounds must be at least 1")
    tools = openai_tools(bridge.allow_open)
    input_items: list[dict[str, Any]] = [{"role": "user", "content": redact_prompt_paths(prompt)}]
    tool_rounds = 0
    tool_calls = 0

    while True:
        payload = {
            "model": model,
            "instructions": SYSTEM_INSTRUCTIONS,
            "input": input_items,
            "tools": tools,
            "tool_choice": "auto",
            "parallel_tool_calls": False,
            "store": False,
        }
        response = await asyncio.to_thread(transport, payload, api_key)
        output = response.get("output")
        if not isinstance(output, list):
            raise OpenAIRequestError("OpenAI API response had no output list")
        calls = [item for item in output if isinstance(item, dict) and item.get("type") == "function_call"]
        if not calls:
            text = response_text(response)
            if text:
                return text
            status = response.get("status")
            if status == "incomplete":
                raise OpenAIRequestError("OpenAI response was incomplete; try a shorter request.")
            raise OpenAIRequestError("OpenAI returned neither a tool call nor a text answer.")
        if tool_rounds >= max_tool_rounds:
            raise OpenAIRequestError(
                f"The model reached the {max_tool_rounds}-round local tool limit."
            )
        if tool_calls + len(calls) > MAX_TOOL_CALLS:
            raise OpenAIRequestError(f"The model reached the {MAX_TOOL_CALLS}-call local tool limit.")

        tool_rounds += 1
        tool_calls += len(calls)
        # Preserve the model's output items as required by the Responses
        # function-calling round trip, then add only sanitized local results.
        input_items.extend(output)
        for function_call in calls:
            name = function_call.get("name")
            call_id = function_call.get("call_id")
            if not isinstance(name, str) or not isinstance(call_id, str):
                raise OpenAIRequestError("OpenAI returned a malformed function call")
            if name not in {"list_sections", "preview_border", "open_border_overlay"}:
                safe_result = {"status": "error", "message": "That tool is not enabled."}
            else:
                try:
                    arguments = json.loads(function_call.get("arguments", "{}"))
                except (TypeError, json.JSONDecodeError):
                    arguments = None
                safe_result = await bridge.call(name, arguments)
            input_items.append(
                {
                    "type": "function_call_output",
                    "call_id": call_id,
                    "output": json.dumps(safe_result, ensure_ascii=False),
                }
            )


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description=(
            "Ask OpenAI about locally configured AtlasAlign sections. "
            "The CLI connects to atlasalign_assistant.py over MCP stdio; "
            "it never sends image bytes or reviewer notes."
        ),
        epilog=(
            "Set OPENAI_API_KEY in your shell first. Choose a model with --model "
            "or OPENAI_MODEL. The Responses API request always sets store=false. "
            "Use the Python environment with mcp==1.30.0."
        ),
    )
    parser.add_argument("--config", type=Path, required=True, help="Local AtlasAlign Assistant JSON configuration.")
    parser.add_argument(
        "--server",
        type=Path,
        default=HERE / "atlasalign_assistant.py",
        help="MCP server script (default: atlasalign_assistant.py beside this CLI).",
    )
    parser.add_argument(
        "--model",
        default=DEFAULT_MODEL,
        help="OpenAI model name (required unless OPENAI_MODEL is set).",
    )
    parser.add_argument(
        "--open",
        action="store_true",
        help="Allow Fiji to open previews generated in this CLI session when you ask.",
    )
    parser.add_argument(
        "--max-tool-rounds",
        type=int,
        default=DEFAULT_MAX_TOOL_ROUNDS,
        help=f"Maximum Responses API rounds that may execute local tools (default: {DEFAULT_MAX_TOOL_ROUNDS}).",
    )
    parser.add_argument("prompt", nargs="+", help="Question or instruction to send to the OpenAI API.")
    return parser


async def async_main(args: argparse.Namespace, api_key: str) -> int:
    config = args.config.expanduser().resolve()
    server = args.server.expanduser().resolve()
    if not config.is_file():
        raise ValueError(f"Configuration file not found: {config}")
    output_dir = local_output_directory(config)
    if not server.is_file():
        raise ValueError(f"MCP server script not found: {server}")
    if args.max_tool_rounds < 1 or args.max_tool_rounds > 10:
        raise ValueError("--max-tool-rounds must be between 1 and 10")

    try:
        from mcp import ClientSession
        from mcp.client.stdio import StdioServerParameters, stdio_client
    except ImportError as exc:
        raise RuntimeError(
            "MCP Python client is unavailable. Run this CLI with the Python environment that has mcp==1.30.0."
        ) from exc

    server_params = StdioServerParameters(
        command=sys.executable,
        args=[str(server), "serve", "--config", str(config)],
        cwd=str(server.parent),
    )
    async with stdio_client(server_params, errlog=sys.stderr) as (read_stream, write_stream):
        async with ClientSession(read_stream, write_stream) as session:
            await session.initialize()
            bridge = LocalMcpBridge(session, allow_open=args.open, output_dir=output_dir)
            await bridge.verify_tools()
            answer = await run_conversation(
                " ".join(args.prompt),
                model=args.model,
                api_key=api_key,
                bridge=bridge,
                max_tool_rounds=args.max_tool_rounds,
            )
            print(answer)
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    api_key = os.environ.get("OPENAI_API_KEY", "").strip()
    if not api_key:
        parser.error("Set OPENAI_API_KEY to your own OpenAI API key before running the CLI.")
    if not args.model:
        parser.error("Provide --model or set OPENAI_MODEL to a model available to your API account.")
    try:
        return asyncio.run(async_main(args, api_key))
    except (OpenAIRequestError, LocalMcpError, RuntimeError, ValueError) as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2
    except Exception as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        print("Stopped.", file=sys.stderr)
        return 130


if __name__ == "__main__":
    raise SystemExit(main())
