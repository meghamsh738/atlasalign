"""Install the two SciJava-hosted dependencies using Fiji's identical release jars."""
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
from urllib.request import urlopen


MIRROR = "https://downloads.micron.ox.ac.uk/fiji_update/mirrors/sites-fiji/jars/"
TIMESTAMP = "20220912165414"
# SHA-256 of the original Maven releases. The adjacent POMs are their published descriptors.
LIBRARIES = {
    "base-18.09.0": "c73d01ffb427e5b7008003b4eaf9303c1febd883100bf81752ba71f41c701148",
    "jhdf5-19.04.1": "0c20636d3388ebaa3c941f6a2c867fc0420ebbc2a5768c14f008f87069e6cecc",
}


def main():
    descriptors = Path(__file__).resolve().parent
    maven = os.environ.get("MAVEN_BIN") or ("mvn.cmd" if os.name == "nt" else "mvn")
    command = [maven, "--batch-mode", "--no-transfer-progress"]
    if os.environ.get("MAVEN_REPOSITORY"):
        command.append("-Dmaven.repo.local=" + str(Path(os.environ["MAVEN_REPOSITORY"]).resolve()))
    with tempfile.TemporaryDirectory() as temporary:
        for name, digest in LIBRARIES.items():
            jar = Path(temporary, name + ".jar")
            with urlopen(MIRROR + jar.name + "-" + TIMESTAMP, timeout=60) as response:
                data = response.read()
            if hashlib.sha256(data).hexdigest() != digest:
                raise ValueError(f"{jar.name} differs from the published Maven release")
            jar.write_bytes(data)
            subprocess.run(command + [
                "org.apache.maven.plugins:maven-install-plugin:3.1.4:install-file",
                "-Dfile=" + str(jar), "-DpomFile=" + str(descriptors / (name + ".pom")),
            ], cwd=temporary, check=True)


if __name__ == "__main__":
    main()
