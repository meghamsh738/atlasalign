"""Build the portable preview helper against the user's AtlasAlign Fiji installation."""
import argparse
import subprocess
import shutil
import tempfile
from pathlib import Path

from atlasalign_assistant import HERE, fiji_classpath


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fiji", type=Path, required=True)
    parser.add_argument("--jdk", type=Path, required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as stage:
        classes = Path(stage) / "classes"
        classes.mkdir()
        sources = sorted((HERE / "java").rglob("*.java"))
        subprocess.run([str(args.jdk / "bin" / "javac"), "--release", "17", "-proc:none",
                        "-cp", fiji_classpath(args.fiji.resolve()), "-d", str(classes),
                        *map(str, sources)], check=True)
        jar = Path(stage) / "atlasalign-preview.jar"
        subprocess.run([str(args.jdk / "bin" / "jar"), "--create", "--file", str(jar),
                        "-C", str(classes), "."], check=True)
        shutil.copyfile(jar, HERE / jar.name)


if __name__ == "__main__":
    main()
