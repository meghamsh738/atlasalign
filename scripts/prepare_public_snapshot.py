#!/usr/bin/env python3
"""Export an allowlisted, history-free community source tree. Never publishes."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]
TOP = {"README.md", "LICENSE", "THIRD_PARTY_NOTICES.md", "CITATION.cff", "CONTRIBUTING.md", "pom.xml", ".gitignore"}
SCRIPTS = {"test.sh", "test.py", "download_atlas.py", "finalize_deepslice_runtime.py", "package_beta.py", "verify_bundle.py", "smoke_bundle.py", "fresh_fiji_smoke.py", "prepare_public_snapshot.py"}
TESTS = {"test_download_atlas.py", "test_finalize_deepslice_runtime.py", "test_deepslice_worker.py", "test_release_packaging.py", "test_public_snapshot.py"}
DOCS = {"docs/SCIENTIFIC_INVARIANTS.md", "docs/TRANSFORM_CONVENTIONS.md"}
ASSISTANT_SOURCES = {
    "assistant/.gitignore", "assistant/Connect AtlasAlign.command", "assistant/README.md",
    "assistant/ask_openai.py", "assistant/atlasalign_assistant.py", "assistant/build_helper.py",
    "assistant/java/org/atlasalign/plugin/AssistantBorderPreview.java",
    "assistant/requirements.txt", "assistant/test_ask_openai.py", "assistant/test_connector.py",
}
PUBLIC_BINARY_SHA256 = {
    "atlasalign-plugin/src/main/resources/org/atlasalign/plugin/help/slide-marking.png": "555850fd4718bd98928c29117b46371604af5a7af5ee30ff7323fe2c9532a6d8",
    "atlasalign-plugin/src/main/resources/org/atlasalign/plugin/help/analysis-series.png": "c62356c0e1c757884fbe1154fee556103c01a63a20d5764b0f089aad6bb56ae4",
    "atlasalign-plugin/src/main/resources/org/atlasalign/plugin/help/cci.png": "e7454fbb6f294770bb2406bf978859bf8f713682b43271498b1f78636fdb6907",
    "atlasalign-plugin/src/main/resources/org/atlasalign/plugin/help/ilastik.png": "bd9d23024016ac366fef697d5f3af0bd192fe866351e68dbf2f150afd8a43844",
    "atlasalign-plugin/src/main/resources/org/atlasalign/plugin/help/outlining.png": "80535ce1b3a4e8f38109f068b2a870f1f53ca06b4bdee63af28ebf0188763883",
    "atlasalign-plugin/src/main/resources/org/atlasalign/plugin/help/regions.png": "310e5c011e25ee798a5eceac7dfcb7ca8e4b1964d070963704bb69ae1ffe0fba",
    "atlasalign-plugin/src/main/resources/org/atlasalign/plugin/help/trimming.png": "5c524d70faf6d3450eb41137014b93882d83dd0c5178f84fbbed0525ce7c5f12",
    "docs/community/media/demo-poster.png": "8c407121e184b1edcdf7dc90ce9cc35d281558043af457847bbc979a9f69bf15",
    "docs/community/media/s40-quickstart/atlasalign-quickstart-poster.png": "dca1624418b855e0af9e6cbe8afe6383d64588799e3c371c0ec6140b8e3d28ba",
    "docs/community/media/s40-quickstart/atlasalign-quickstart.mp4": "39ee242ae8587b3f97a516e4e9e6dae03b6251e826a89a89ad1facae883bd7ce",
}
# Keep sensitive path fragments split so this guard does not match itself.
BLOCKED_TEXT_FRAGMENTS = (
    "/" + "Users/",
    "/" + "Volumes/",
    "/" + "var/folders/",
    "/" + "private" + "/" + "var/folders/",
    "github.com/meghamsh738/" + "atlasalign-lite",
    "PRIVATE" + " KEY-----",
)


def selected(name):
    parts = Path(name).parts
    return (name in TOP or name in DOCS
            or name.startswith(("docs/community/", ".github/", "demo/"))
            or name in ASSISTANT_SOURCES or name == "python/deepslice_worker.py"
            or (len(parts) == 2 and parts[0] == "scripts" and parts[1] in SCRIPTS)
            or (len(parts) == 3 and parts[:2] == ("scripts", "tests") and parts[2] in TESTS)
            or (parts[0].startswith("atlasalign-") and (len(parts) == 2 and parts[1] == "pom.xml"
                or len(parts) > 2 and parts[1] == "src")))


def validate_candidate(name, data):
    """Reject private text markers and unreviewed or changed binary assets."""
    expected_hash = PUBLIC_BINARY_SHA256.get(name)
    actual_hash = hashlib.sha256(data).hexdigest()
    if expected_hash is not None and actual_hash != expected_hash:
        raise ValueError("Approved public binary changed; review and update its hash: " + name)
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError:
        if expected_hash is None:
            raise ValueError("Unreviewed binary candidate: " + name) from None
        if any(fragment.encode("utf-8") in data for fragment in BLOCKED_TEXT_FRAGMENTS):
            raise ValueError("Private-location/history marker in public candidate: " + name)
        return
    if expected_hash is not None:
        raise ValueError("Approved binary candidate is unexpectedly text: " + name)
    if any(fragment in text for fragment in BLOCKED_TEXT_FRAGMENTS):
        raise ValueError("Private-location/history marker in public candidate: " + name)


def export(destination):
    if destination.exists():
        raise ValueError("Snapshot destination must not already exist")
    names = subprocess.check_output(["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"], cwd=ROOT).decode().split("\0")
    candidates = sorted({name for name in names if name and selected(name)})
    records = []
    for name in candidates:
        source = ROOT / name
        if source.is_symlink() or not source.is_file():
            raise ValueError("Unsafe source entry: " + name)
        data = source.read_bytes()
        validate_candidate(name, data)
        records.append({"path": name, "sha256": hashlib.sha256(data).hexdigest()})
    destination.mkdir(parents=True)
    for item in records:
        target = destination / item["path"]
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(ROOT / item["path"], target)
    (destination / "AGENTS.md").write_text("# AtlasAlign Lite contributor instructions\n\nRead docs/SCIENTIFIC_INVARIANTS.md and docs/TRANSFORM_CONVENTIONS.md before image, coordinate or export changes. Source images are read-only. Preserve contributor notices. Run ./scripts/test.sh (Windows: python scripts/test.py). Keep laboratory data, weights and runtime caches out of source control.\n")
    (destination.parent / (destination.name + "-source-manifest.json")).write_text(json.dumps({"format": 1, "files": records, "generated": ["AGENTS.md"], "historyIncluded": False}, indent=2) + "\n")
    print("Prepared " + str(len(records)) + " source files at " + str(destination))

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    export(parser.parse_args().output.resolve())
