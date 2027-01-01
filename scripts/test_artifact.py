"""Select one SDK ZIP for compilation, isolated IDE tests and inference."""
import hashlib
from io import BytesIO
import os
from pathlib import Path
import sys
from xml.etree import ElementTree
from zipfile import ZipFile


def payload(path):
    raw = path.read_bytes()
    with ZipFile(BytesIO(raw)) as archive:
        entries = [item for item in archive.infolist() if not item.is_dir()]
        if len(entries) != 1 or entries[0].filename != "Assistant/lib/assistant.jar":
            raise ValueError("Expected the single-JAR SDK distribution")
        jar = archive.read(entries[0])
    with ZipFile(BytesIO(jar)) as lib:
        if ElementTree.fromstring(lib.read("META-INF/plugin.xml")).findtext("id") != "dev.luke.assistant":
            raise ValueError("Unexpected plugin ID")
    return jar, hashlib.sha256(raw).hexdigest()


if __name__ == "__main__":
    if os.getenv("CODETWILL_TEST_ZIP"):
        path = Path(os.environ["CODETWILL_TEST_ZIP"])
    else:
        version = ElementTree.parse("src/main/resources/META-INF/plugin.xml").findtext("version")
        path = Path(f"build/distributions/assistant-{version}.zip")
    jar, digest = payload(path)
    if not os.getenv("CODETWILL_TEST_ZIP") and Path("build/local/Assistant/lib/assistant.jar").read_bytes() != jar:
        sys.exit("SDK package differs from the local build. Run scripts/build.sh or specify CODETWILL_TEST_ZIP.")
    with Path(sys.argv[1]).open("xb") as stream:
        stream.write(jar)
    print(f"ZIP {path} {digest} · JAR {hashlib.sha256(jar).hexdigest()}", file=sys.stderr)
    print(digest)
