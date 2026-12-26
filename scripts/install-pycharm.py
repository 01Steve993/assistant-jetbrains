"""Deploy the locally built CodeTwill to the current user's PyCharm only, without overwriting other plugins."""
from pathlib import Path
from tempfile import TemporaryDirectory
import hashlib
import io
import json
import os
import sys
import xml.etree.ElementTree as ET
from zipfile import ZipFile

home = Path(os.getenv("PYCHARM_HOME", str(Path.home() / "Applications/PyCharm.app/Contents")))
info = json.loads((home / "Resources/product-info.json").read_text())
selector = info["dataDirectoryName"]
if info["productCode"] != "PY" or not selector.startswith("PyCharm") or Path(selector).name != selector:
    sys.exit("Expected a PyCharm installation")
repo = Path(__file__).resolve().parents[1]
meta = ET.parse(repo / "src/main/resources/META-INF/plugin.xml").getroot()
version = meta.findtext("version")
plugin_id = "dev.luke.assistant"
archive = repo / "build/distributions" / f"assistant-{version}.zip"
config = Path.home() / "Library/Application Support/JetBrains" / selector
base = config / "plugins"
directory = base / "Assistant"
lib = directory / "lib/assistant.jar"
disabled = config / "disabled_plugins.txt"
if not base.is_dir() or directory.is_symlink() or (disabled.exists() and plugin_id in disabled.read_text().splitlines()):
    sys.exit("Check PyCharm profile and disabled plugins first")
with ZipFile(archive) as zip:
    if zip.testzip() or [n for n in zip.namelist() if not n.endswith("/")] != ["Assistant/lib/assistant.jar"]:
        sys.exit("Unexpected package layout")
    package = zip.read("Assistant/lib/assistant.jar")
with ZipFile(io.BytesIO(package)) as jar:
    definition = ET.fromstring(jar.read("META-INF/plugin.xml"))
    if (jar.testzip() or definition.findtext("id") != plugin_id or definition.findtext("name") != "CodeTwill"
            or definition.findtext("version") != version or any(n.startswith("sandbox/") for n in jar.namelist())):
        sys.exit("Unexpected plugin contents")
    support = definition.find("idea-version")
    if not int(support.get("since-build")) <= int(info["buildNumber"].split(".")[0]) <= int(support.get("until-build").split(".")[0]):
        sys.exit("Incompatible PyCharm version")
    for tag in definition.iter():
        for attribute in ("class", "instance", "implementation", "factoryClass"):
            if attribute in tag.attrib:
                jar.getinfo(tag.attrib[attribute].replace(".", "/") + ".class")
if directory.is_symlink() or (directory / "lib").is_symlink() or lib.is_symlink():
    sys.exit("Refusing to follow a plugin symlink")
if "--upgrade" in sys.argv and lib.is_file() and lib.read_bytes() != package:
    current = lib.read_bytes()
    with ZipFile(io.BytesIO(current)) as previous:
        old = ET.fromstring(previous.read("META-INF/plugin.xml"))
        if previous.testzip() or old.findtext("id") != plugin_id:
            sys.exit("Unexpected installed plugin. No files overwritten.")
        old_version = old.findtext("version")
    if not old_version or not all(s.isdigit() for s in old_version.split(".")):
        sys.exit("Invalid installed version")
    backup = repo / "build/distributions" / f"assistant-{old_version}.zip"
    if not backup.exists():
        with ZipFile(backup, "x") as previous:
            previous.writestr("Assistant/lib/assistant.jar", current)
    with ZipFile(backup) as previous:
        if previous.testzip() or previous.read("Assistant/lib/assistant.jar") != current:
            sys.exit("Existing backup does not match installed file. No files overwritten.")
    with TemporaryDirectory(dir=config) as tmp:
        staged = Path(tmp) / "assistant.jar"
        staged.write_bytes(package)
        if staged.read_bytes() != package or lib.read_bytes() != current:
            sys.exit("Plugin changed during upgrade")
        os.replace(staged, lib)
    print("Verified rollback package", backup)
if not directory.exists():
    with TemporaryDirectory(dir=config) as tmp:
        dest = Path(tmp) / "Assistant/lib"
        dest.mkdir(parents=True)
        (dest / "assistant.jar").write_bytes(package)
        dest.parent.rename(directory)
if not lib.is_file() or lib.is_symlink() or lib.read_bytes() != package:
    sys.exit("Different version already installed. No files overwritten.")
print("Installed and verified", plugin_id, version, "in", selector, info["buildNumber"])
print(lib)
print("ZIP SHA-256", hashlib.sha256(archive.read_bytes()).hexdigest())
print("JAR SHA-256", hashlib.sha256(package).hexdigest())
