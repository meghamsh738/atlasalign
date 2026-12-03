import json
from pathlib import Path
import tempfile
import unittest

from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client
import sys
from atlasalign_assistant import Connector, HERE


class ConnectorTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        (self.root / "jars").mkdir()
        (self.root / "plugins").mkdir()
        (self.root / "plugins" / "atlasalign-plugin-test.jar").touch()
        (self.root / "sample.tif").touch()
        self.config = self.root / "config.json"
        self.data = {"sections": [{"id": "untitled", "file": "sample.tif", "reviewer_note": "private note"}],
                     "output": "drafts", "java": "/usr/bin/false", "atlas": ".", "fiji": "."}
        self.config.write_text(json.dumps(self.data))

    async def test_real_stdio_discovery_limits_sections_and_sharing(self):
        params = StdioServerParameters(command=sys.executable,
                                      args=[str(HERE / "atlasalign_assistant.py"), "serve",
                                            "--config", str(self.config)])
        async with stdio_client(params) as (read, write), ClientSession(read, write) as session:
            await session.initialize()
            found = await session.list_tools()
            self.assertEqual({tool.name for tool in found.tools},
                             {"list_sections", "preview_border", "open_border_overlay"})
            listed = await session.call_tool("list_sections", {})
            self.assertIn("untitled", listed.content[0].text)
            self.assertNotIn("sample.tif", listed.content[0].text)
            self.assertNotIn("private note", listed.content[0].text)
            denied = await session.call_tool("preview_border", {"section": "../not-registered.tif"})
            self.assertTrue(denied.isError)
            invalid = await session.call_tool("preview_border", {"section": "untitled", "z": 0})
            self.assertTrue(invalid.isError)
            self.assertFalse((self.root / "drafts").exists())

    async def test_overlay_requires_a_valid_local_run(self):
        connector = Connector(self.config)
        run_id = "0" * 32
        directory = connector.output / run_id
        directory.mkdir(parents=True)
        for key in ["../outside", "missing", run_id]:
            with self.assertRaises(ValueError):
                connector.overlay(key)
        (directory / "overlay.png").touch()
        for status in ("failed", "setup_only", "preview_ready"):
            (directory / "result.json").write_text(json.dumps({"status": status}))
            if status == "failed":
                with self.assertRaises(ValueError):
                    connector.overlay(run_id)
            else:
                self.assertEqual(connector.overlay(run_id), directory / "overlay.png")
        link_id = "a" * 32
        (connector.output / link_id).symlink_to(directory, target_is_directory=True)
        with self.assertRaises(ValueError):
            connector.overlay(link_id)

    async def test_sharing_requires_permission_for_each_overlay(self):
        self.data["share_previews"] = True
        self.config.write_text(json.dumps(self.data))
        connector = Connector(self.config)
        for key in ("1"*32, "2"*32):
            root = connector.output / key
            root.mkdir(parents=True)
            (root / "overlay.png").touch()
            (root / "result.json").write_text('{"status":"preview_ready"}')
        connector.approve_image("1"*32)
        self.assertEqual(connector.shareable_overlay("1"*32).name, "overlay.png")
        with self.assertRaises(ValueError):
            connector.shareable_overlay("2"*32)

    async def test_browser_can_only_receive_pixels_when_enabled(self):
        self.data["share_previews"] = True
        self.config.write_text(json.dumps(self.data))
        params = StdioServerParameters(command=sys.executable, args=[
            str(HERE / "atlasalign_assistant.py"), "serve", "--config", str(self.config)])
        async with stdio_client(params) as (read, write), ClientSession(read, write) as session:
            await session.initialize()
            self.assertIn("share_border_overlay", {t.name for t in (await session.list_tools()).tools})


if __name__ == "__main__":
    unittest.main()
