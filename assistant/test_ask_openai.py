"""Offline tests for the OpenAI Responses to local MCP tool round trip."""

import asyncio
import json
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest

import ask_openai


class FakeSession:
    def __init__(self):
        self.calls = []

    async def list_tools(self):
        names = ["list_sections", "preview_border", "open_border_overlay"]
        return SimpleNamespace(tools=[SimpleNamespace(name=name) for name in names])

    async def call_tool(self, name, arguments, read_timeout_seconds=None):
        self.calls.append((name, dict(arguments)))
        if name == "list_sections":
            data = [
                {
                    "section": "S40.tif",
                    "initial_level": 4,
                    "reviewer_note": "PRIVATE REVIEW NOTE",
                },
                {
                    "section": "/private/tmp/source.tif",
                    "initial_level": 5,
                    "reviewer_note": "ANOTHER PRIVATE NOTE",
                },
            ]
        elif name == "preview_border":
            data = {
                "section": arguments["section"],
                "status": "preview_ready",
                "selected_level": 4,
                "preview_id": "a" * 32,
                # This is deliberately untrusted; the bridge must ignore it.
                "overlay_path": "/untrusted/never-print.png",
                "reviewer_note": "PRIVATE PREVIEW NOTE",
                "warnings": [
                    "Half-section placement uses the selected visible atlas side. Check the cut edge, midline, and any remaining opposite-side tissue before judging placement.",
                    "PRIVATE WARNING /private/tmp/secret-warning.txt",
                ],
                "flags": {
                    "half_section": True,
                    "cut_edge": "untrusted non-boolean flag",
                    "path": "/private/tmp/flag.txt",
                },
            }
        elif name == "open_border_overlay":
            data = "Asked Fiji to open the draft overlay."
        else:
            raise AssertionError(f"Unexpected MCP call: {name}")
        return SimpleNamespace(isError=False, structuredContent=data, content=[])


class AskOpenAITests(unittest.TestCase):
    def test_only_safe_tools_are_available_by_default(self):
        self.assertEqual(
            [tool["name"] for tool in ask_openai.openai_tools(allow_open=False)],
            ["list_sections", "preview_border"],
        )
        self.assertEqual(
            [tool["name"] for tool in ask_openai.openai_tools(allow_open=True)],
            ["list_sections", "preview_border", "open_border_overlay"],
        )
        self.assertTrue(all(tool["strict"] for tool in ask_openai.openai_tools(True)))
        self.assertIn("Half sections", ask_openai.SYSTEM_INSTRUCTIONS)

    def test_prompt_paths_are_redacted_before_api_request(self):
        prompt = (
            "Compare '/private/tmp/section with spaces.tif' to C:\\Lab\\S40.tif, "
            "~/Lab/S41.tif, " + r"\\server\share\S42.tif" + " and //server/share/S43.tif"
        )
        redacted = ask_openai.redact_prompt_paths(prompt)
        self.assertNotIn("/private/tmp", redacted)
        self.assertNotIn("C:\\Lab", redacted)
        self.assertNotIn("~/Lab", redacted)
        self.assertNotIn("\\\\server", redacted)
        self.assertNotIn("//server", redacted)
        self.assertEqual(redacted.count("[local path omitted]"), 5)

    def test_local_output_directory_uses_configuration_relative_path(self):
        with tempfile.TemporaryDirectory() as directory:
            project = Path(directory) / "project"
            project.mkdir()
            config = project / "assistant.json"
            config.write_text(json.dumps({"output": "../previews"}), encoding="utf-8")
            self.assertEqual(
                ask_openai.local_output_directory(config),
                (Path(directory) / "previews").resolve(),
            )

    def test_offline_responses_round_trip_keeps_paths_and_notes_local(self):
        session = FakeSession()
        printed_paths = []
        with tempfile.TemporaryDirectory() as directory:
            output_dir = Path(directory) / "previews"
            preview_id = "a" * 32
            preview_dir = output_dir / preview_id
            preview_dir.mkdir(parents=True)
            overlay = preview_dir / "overlay.png"
            overlay.write_bytes(ask_openai.PNG_SIGNATURE + b"offline fixture")
            (preview_dir / "result.json").write_text(
                json.dumps({"status": "preview_ready"}),
                encoding="utf-8",
            )
            bridge = ask_openai.LocalMcpBridge(
                session,
                allow_open=False,
                path_printer=printed_paths.append,
                output_dir=output_dir,
            )
            self.assertEqual(asyncio.run(bridge.verify_tools()), None)

            responses = [
            {
                "status": "completed",
                "output": [
                    {
                        "type": "function_call",
                        "name": "list_sections",
                        "arguments": "{}",
                        "call_id": "call-sections",
                    }
                ],
            },
            {
                "status": "completed",
                "output": [
                    {
                        "type": "function_call",
                        "name": "preview_border",
                        "arguments": json.dumps(
                            {
                                "section": "S40.tif",
                                "channel": 1,
                                "z": 1,
                                "t": 1,
                                "initial_level": 4,
                            }
                        ),
                        "call_id": "call-preview",
                    }
                ],
            },
            {
                "status": "completed",
                "output": [
                    {
                        "type": "message",
                        "role": "assistant",
                        "content": [{"type": "output_text", "text": "The draft preview is ready."}],
                    }
                ],
            },
            ]
            requests = []

            def fake_transport(payload, api_key):
                requests.append(payload)
                return responses.pop(0)

            answer = asyncio.run(
                ask_openai.run_conversation(
                    "Show sections, then preview S40 from /private/tmp/secret.tif",
                    model="test-model-from-caller",
                    api_key="test-key",
                    bridge=bridge,
                    transport=fake_transport,
                )
            )

            self.assertEqual(answer, "The draft preview is ready.")
            self.assertEqual(len(requests), 3)
            self.assertTrue(all(request["store"] is False for request in requests))
            self.assertTrue(all(request["model"] == "test-model-from-caller" for request in requests))
            self.assertEqual(
                [name for name, _ in session.calls],
                ["list_sections", "preview_border"],
            )
            self.assertEqual(session.calls[-1][1]["section"], "S40.tif")
            self.assertEqual(printed_paths, [str(overlay.resolve())])

            serialized_requests = json.dumps(requests)
            self.assertNotIn("PRIVATE REVIEW NOTE", serialized_requests)
            self.assertNotIn("PRIVATE PREVIEW NOTE", serialized_requests)
            self.assertNotIn("PRIVATE WARNING", serialized_requests)
            self.assertNotIn("/private/tmp/secret-warning.txt", serialized_requests)
            self.assertNotIn("/private/tmp/flag.txt", serialized_requests)
            self.assertNotIn("/private/tmp/source.tif", serialized_requests)
            self.assertNotIn("/untrusted/never-print.png", serialized_requests)
            self.assertNotIn(str(output_dir), serialized_requests)
            self.assertNotIn("/private/tmp/secret.tif", serialized_requests)
            self.assertIn("configured_section_2", serialized_requests)
            self.assertIn("preview_ready", serialized_requests)
            returned_tools = [
                json.loads(item["output"])
                for request in requests
                for item in request["input"]
                if item.get("type") == "function_call_output"
            ]
            self.assertTrue(any(item.get("overlay_available") is True for item in returned_tools))
            preview_result = next(item for item in returned_tools if item.get("preview_id"))
            self.assertEqual(preview_result.get("flags"), {"half_section": True})
            self.assertEqual(
                preview_result.get("warnings"),
                [
                    "Half-section placement uses the selected visible atlas side. Check the cut edge, midline, and any remaining opposite-side tissue before judging placement."
                ],
            )
            self.assertNotIn("/untrusted/never-print.png", "".join(printed_paths))
            self.assertNotIn("/untrusted/never-print.png", answer)

    def test_preview_remains_usable_when_local_png_is_missing(self):
        session = FakeSession()
        printed_paths = []
        with tempfile.TemporaryDirectory() as directory:
            bridge = ask_openai.LocalMcpBridge(
                session,
                allow_open=False,
                path_printer=printed_paths.append,
                output_dir=Path(directory) / "previews",
            )
            result = asyncio.run(
                bridge.call(
                    "preview_border",
                    {"section": "S40.tif", "channel": 1, "z": 1, "t": 1, "initial_level": 4},
                )
            )
        self.assertEqual(result["status"], "preview_ready")
        self.assertFalse(result["overlay_available"])
        self.assertIn("PNG could not be verified", result["message"])
        self.assertNotIn("a" * 32, bridge.preview_ids)
        self.assertEqual(printed_paths, [])

    def test_open_tool_requires_flag_and_session_preview_id(self):
        session = FakeSession()
        bridge = ask_openai.LocalMcpBridge(session, allow_open=True, path_printer=lambda _: None)
        not_enabled = ask_openai.LocalMcpBridge(session, allow_open=False, path_printer=lambda _: None)
        denied = asyncio.run(not_enabled.call("open_border_overlay", {"preview_id": "a" * 32}))
        self.assertEqual(denied["status"], "error")

        no_prior_preview = asyncio.run(bridge.call("open_border_overlay", {"preview_id": "a" * 32}))
        self.assertEqual(no_prior_preview["status"], "error")
        self.assertEqual(session.calls, [])

    def test_real_stdio_mcp_client_reads_local_section_list_only(self):
        from mcp import ClientSession
        from mcp.client.stdio import StdioServerParameters, stdio_client

        async def exercise(root):
            fiji = root / "Fiji"
            (fiji / "plugins").mkdir(parents=True)
            (fiji / "jars").mkdir()
            (fiji / "plugins" / "atlasalign-plugin-test.jar").touch()
            atlas = root / "atlas"
            atlas.mkdir()
            section_file = root / "section.tif"
            section_file.touch()
            config = root / "config.json"
            config.write_text(
                json.dumps(
                    {
                        "fiji": str(fiji),
                        "atlas": str(atlas),
                        "output": str(root / "previews"),
                        "share_previews": True,
                        "sections": [
                            {
                                "id": "S40.tif",
                                "file": str(section_file),
                                "initial_level": 4,
                                "reviewer_note": "LOCAL-ONLY NOTE",
                            }
                        ],
                    }
                ),
                encoding="utf-8",
            )
            server = Path(ask_openai.HERE / "atlasalign_assistant.py")
            params = StdioServerParameters(
                command=sys.executable,
                args=[str(server), "serve", "--config", str(config)],
                cwd=str(server.parent),
            )
            with (root / "server-stderr.log").open("w", encoding="utf-8") as errlog:
                async with stdio_client(params, errlog=errlog) as (read_stream, write_stream):
                    async with ClientSession(read_stream, write_stream) as client_session:
                        await client_session.initialize()
                        bridge = ask_openai.LocalMcpBridge(
                            client_session,
                            allow_open=False,
                            path_printer=lambda _: self.fail("Listing sections must not print file paths."),
                        )
                        await bridge.verify_tools()
                        result = await bridge.call("list_sections", {})
                        self.assertEqual(
                            result,
                            {"sections": [{"section": "S40.tif", "initial_level": 4}]},
                        )
                        self.assertNotIn("LOCAL-ONLY NOTE", json.dumps(result))

        with tempfile.TemporaryDirectory() as directory:
            asyncio.run(exercise(Path(directory)))

    def test_tool_loop_stops_at_round_limit(self):
        session = FakeSession()
        bridge = ask_openai.LocalMcpBridge(session, allow_open=False, path_printer=lambda _: None)
        responses = [
            {
                "output": [
                    {
                        "type": "function_call",
                        "name": "list_sections",
                        "arguments": "{}",
                        "call_id": "call-1",
                    }
                ]
            },
            {
                "output": [
                    {
                        "type": "function_call",
                        "name": "list_sections",
                        "arguments": "{}",
                        "call_id": "call-2",
                    }
                ]
            },
        ]

        def fake_transport(payload, api_key):
            return responses.pop(0)

        with self.assertRaisesRegex(ask_openai.OpenAIRequestError, "1-round"):
            asyncio.run(
                ask_openai.run_conversation(
                    "List sections",
                    model="test-model",
                    api_key="test-key",
                    bridge=bridge,
                    transport=fake_transport,
                    max_tool_rounds=1,
                )
            )
        self.assertEqual(len(session.calls), 1)


if __name__ == "__main__":
    unittest.main()
