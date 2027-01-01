"""Sign the tested SDK package and generate the GitHub update feed."""
from pathlib import Path
import hashlib
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
descriptor = root / "src/main/resources/META-INF/plugin.xml"
plugin = ET.parse(descriptor).getroot()
version = plugin.findtext("version", "")
if (plugin.findtext("id") != "dev.luke.assistant" or plugin.findtext("name") != "CodeTwill"
        or not re.fullmatch(r"\d+\.\d+\.\d+", version)
        or f'version = "{version}"' not in (root / "build.gradle.kts").read_text()):
    sys.exit("Unexpected plugin ID or version")

dist = root / "build/distributions"
archive = dist / f"assistant-{version}.zip"
source = archive.read_bytes()
evidence = root / "benchmarks" / ("release-" + version.rsplit(".", 1)[0]) / "ide-results.json"
if not evidence.is_file():
    sys.exit(f"Missing tested package fingerprints in {evidence}")
verified = json.loads(evidence.read_text())
with ZipFile(io.BytesIO(source)) as package:
    if [f.filename for f in package.infolist() if not f.is_dir()] != ["Assistant/lib/assistant.jar"]:
        sys.exit("Expected the tested SDK package with only Assistant/lib/assistant.jar")
    binary = package.read("Assistant/lib/assistant.jar")
    if (verified.get("zip") != hashlib.sha256(source).hexdigest()
            or verified.get("jar") != hashlib.sha256(binary).hexdigest()):
        sys.exit("ZIP or JAR fingerprint differs from the verified SDK package")
    with ZipFile(io.BytesIO(binary)) as jar:
        if jar.testzip() or jar.read("META-INF/plugin.xml") != descriptor.read_bytes():
            sys.exit("Invalid JAR or descriptor differs from the source tree")
        for filename in ("pluginIcon.svg", "pluginIcon_dark.svg"):
            logo = ET.fromstring(jar.read("META-INF/" + filename))
            if logo.get("width") != "40" or logo.get("height") != "40":
                sys.exit("Expected a 40 x 40 SVG plugin logo")
        if jar.read("LICENSE") != (root / "LICENSE").read_bytes():
            sys.exit("License mismatch")

key = Path(os.environ.get("CODETWILL_KEY", Path.home() / "Library/Application Support/CodeTwill/signing/private.pem"))
if not key.is_file() or key.resolve().is_relative_to(root):
    sys.exit("Set CODETWILL_KEY to a signing key outside the repository")
certificate = root / "scripts/marketplace.crt"
signer = root / ".buildkit/market/signer.jar"
if not signer.exists():
    signer.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["curl", "-fsSL", "--remove-on-error", "-o", signer,
                    "https://repo.maven.apache.org/maven2/org/jetbrains/marketplace-zip-signer/0.1.45/"
                    "marketplace-zip-signer-0.1.45-cli.jar"], check=True)
if hashlib.sha256(signer.read_bytes()).hexdigest() != "fc48b8a4165907e8164fc2a1256ed0d0fe6f7b25acb33ac48660ab13e7f64bb8":
    sys.exit("Unexpected signer checksum")
cli = ["java", "-jar", signer]
dist = root / "build/marketplace" / version
dist.mkdir(parents=True, exist_ok=True)
with tempfile.TemporaryDirectory(dir=dist) as tmp:
    candidate = Path(tmp) / archive.name
    candidate.write_bytes(source)
    signed = Path(tmp) / f"codetwill-{version}.zip"
    subprocess.run(cli + ["sign", "-cert-file", certificate, "-key-file", key, "-in", candidate, "-out", signed], check=True)
    subprocess.run(cli + ["verify", "-cert", certificate, "-in", signed], check=True)
    with ZipFile(io.BytesIO(source)) as before, ZipFile(signed) as after:
        if before.namelist() != after.namelist() or any(before.read(n) != after.read(n) for n in before.namelist()):
            sys.exit("Signed contents differ from the tested distribution")
    archive = signed.replace(dist / signed.name)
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
