"""Generate the JetBrains update feed for the tested SDK distribution without rebuilding it."""
from pathlib import Path
import hashlib
import io
import re
import sys
import xml.etree.ElementTree as ET
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
descriptor = root / "src/main/resources/META-INF/plugin.xml"
plugin = ET.parse(descriptor).getroot()
version = plugin.findtext("version", "")
if plugin.findtext("id") != "dev.luke.assistant" or not re.fullmatch(r"\d+\.\d+\.\d+", version):
    sys.exit("Unexpected plugin ID or version")

dist = root / "build/distributions"
archive = dist / f"assistant-{version}.zip"
with ZipFile(archive) as package:
    if [f.filename for f in package.infolist() if not f.is_dir()] != ["Assistant/lib/assistant.jar"]:
        sys.exit("Expected the tested SDK package with only Assistant/lib/assistant.jar")
    with ZipFile(io.BytesIO(package.read("Assistant/lib/assistant.jar"))) as jar:
        if jar.testzip() or jar.read("META-INF/plugin.xml") != descriptor.read_bytes():
            sys.exit("Invalid JAR or descriptor differs from the source tree")

url = f"https://github.com/01Steve993/assistant-jetbrains/releases/download/v{version}/{archive.name}"
feed = ET.Element("plugins")
entry = ET.SubElement(feed, "plugin", id=plugin.findtext("id"), version=version, url=url)
for tag in ("name", "vendor", "idea-version", "description", "depends"):
    for element in plugin.findall(tag):
        entry.append(element)
ET.indent(feed)
manifest = dist / "updatePlugins.xml"
ET.ElementTree(feed).write(manifest, encoding="UTF-8", xml_declaration=True)
checksums = dist / "SHA256SUMS"
checksums.write_text("".join(f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.name}\n"
                             for p in (archive, manifest)))
print(f"Release v{version}", archive, manifest, checksums, sep="\n")
