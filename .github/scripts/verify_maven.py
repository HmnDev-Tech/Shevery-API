"""Verify a Shevery Maven directory offline before creating a release tag."""

import hashlib
import io
import json
import sys
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile

GROUP = "com.hamondev.shevery.api"
# Public compile dependencies and runtime-only dependencies.
MODULES = {
    "flow": ("com/hamondev/shevery/api/flow/ConnectionTimeoutException", {"api"}, set()),
    "aidl": ("moe/shizuku/server/IShizukuService", set(), set()),
    "shared": ("com/hamondev/shevery/api/SheveryApiConstants", set(), {"aidl"}),
    "api": ("com/hamondev/shevery/api/SheveryPrivilege", {"aidl", "shared"}, set()),
    "provider": ("com/hamondev/shevery/api/SheveryProvider", {"api"}, set()),
}


def verify_checksum(file):
    digest = hashlib.sha256(file.read_bytes()).hexdigest()
    if digest != Path(str(file) + ".sha256").read_text().strip():
        raise ValueError(f"SHA-256 mismatch for {file}")
    return digest


def verify(repository, version):
    for module, (entry, public, runtime) in MODULES.items():
        directory = repository.joinpath(*GROUP.split("."), module)
        metadata = directory / "maven-metadata.xml"
        verify_checksum(metadata)
        index = ET.parse(metadata)
        if version not in [v.text for v in index.findall("versioning/versions/version")]:
            raise ValueError(f"{module}:{version} missing from {metadata}")

        base = directory / version / f"{module}-{version}"
        suffixes = [".pom", ".module", ".aar", "-sources.jar", "-javadoc.jar"]
        files = {s: Path(str(base) + s) for s in suffixes}
        checksums = {s: verify_checksum(file) for s, file in files.items()}

        pom = ET.parse(files[".pom"])
        coords = [pom.findtext("{*}" + key) for key in ("groupId", "artifactId", "version", "packaging")]
        if coords != [GROUP, module, version, "aar"]:
            raise ValueError(f"Wrong coordinates in {base}.pom: {coords}")
        dependencies = {
            (dep.findtext("{*}artifactId"), dep.findtext("{*}version"), dep.findtext("{*}scope"))
            for dep in pom.findall("{*}dependencies/{*}dependency")
            if dep.findtext("{*}groupId") == GROUP
        }
        expected = {(d, version, "compile") for d in public} | {(d, version, "runtime") for d in runtime}
        if dependencies != expected:
            raise ValueError(f"Unexpected SDK dependencies in {base}.pom: {dependencies}")

        model = json.loads(files[".module"].read_bytes())
        component = model["component"]
        if (component["group"], component["module"], component["version"]) != (GROUP, module, version):
            raise ValueError(f"Wrong coordinates in {base}.module")
        usages = set()
        documentation = set()
        for variant in model["variants"]:
            attributes = variant["attributes"]
            artifacts = [(f["url"], f["sha256"]) for f in variant["files"]]
            if attributes["org.gradle.category"] == "documentation":
                kind = attributes["org.gradle.docstype"]
                suffix = f"-{kind}.jar"
                if artifacts != [(files[suffix].name, checksums[suffix])]:
                    raise ValueError(f"Invalid {kind} reference in {base}.module")
                documentation.add(kind)
                continue
            if attributes["org.gradle.category"] != "library":
                continue
            usage = attributes["org.gradle.usage"]
            usages.add(usage)
            required = public if usage == "java-api" else public | runtime
            actual = {(d["module"], d["version"]["requires"]) for d in variant.get("dependencies", [])
                      if d["group"] == GROUP}
            if actual != {(d, version) for d in required}:
                raise ValueError(f"Unexpected SDK dependencies in {base}.module ({usage}): {actual}")
            if artifacts != [(files[".aar"].name, checksums[".aar"])]:
                raise ValueError(f"Invalid AAR reference in {base}.module ({usage})")
        if documentation != {"sources", "javadoc"}:
            raise ValueError(f"Missing documentation variants in {base}.module")
        if usages != {"java-api", "java-runtime"}:
            raise ValueError(f"Unexpected variants in {base}.module: {usages}")

        with ZipFile(files[".aar"]) as aar:
            aar.read("AndroidManifest.xml")
            with ZipFile(io.BytesIO(aar.read("classes.jar"))) as classes:
                classes.read(entry + ".class")
                if module == "flow":
                    classes.read("com/hamondev/shevery/api/flow/SheveryFlow.class")
        with ZipFile(files["-sources.jar"]) as sources:
            sources.read(entry + ".java")
            if module == "flow":
                sources.read("com/hamondev/shevery/api/flow/SheveryFlow.kt")
        with ZipFile(files["-javadoc.jar"]) as docs:
            docs.read(entry + ".html")
        print(f"Verified {GROUP}:{module}:{version} ({files['.aar'].stat().st_size} bytes)")


if __name__ == "__main__":
    verify(Path(sys.argv[1]), sys.argv[2])
