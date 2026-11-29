#!/usr/bin/env python3
"""Read-only bounded upstream probe for #199; not a trust-on-first-use mechanism."""
import hashlib
import json
import pathlib
import sys
import tomllib
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
CENTRAL = "https://repo.maven.apache.org/maven2/"
PORTAL = "https://plugins.gradle.org/m2/"
ALLOWED_HOSTS = {"repo.maven.apache.org", "plugins.gradle.org", "plugins-artifacts.gradle.org",
                 "repo1.maven.org"}
MAX_BYTES = 256 * 1024


class RestrictedRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        url = urllib.parse.urlsplit(newurl)
        if url.scheme != "https" or url.hostname not in ALLOWED_HOSTS:
            raise urllib.error.URLError("unexpected redirect host")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def observe(opener, url, expected):
    row = {"sourceHost": urllib.parse.urlsplit(url).hostname, "expectedSha256": expected}
    try:
        with opener.open(url, timeout=15) as response:
            row["httpStatus"] = response.status
            row["finalHost"] = urllib.parse.urlsplit(response.url).hostname
            body = response.read(MAX_BYTES + 1)
            if len(body) > MAX_BYTES:
                row["outcome"] = "OVERSIZED"
                return row
            row["sha256"] = hashlib.sha256(body).hexdigest()
            row["sizeBytes"] = len(body)
            row["outcome"] = "MATCH" if row["sha256"] in expected else "MISMATCH"
    except urllib.error.HTTPError as exc:
        row.update(httpStatus=exc.code, outcome="HTTP_ERROR")
        exc.close()
    except (OSError, ValueError) as exc:
        row.update(outcome="UNAVAILABLE", errorClass=type(exc).__name__)
    return row


def hashes(root, group, name, version, artifact):
    for component in root.findall(".//{*}component"):
        if (component.get("group"), component.get("name"), component.get("version")) != (
            group, name, version
        ):
            continue
        for entry in component.findall("{*}artifact"):
            if entry.get("name") == artifact:
                values = [element.get("value") for element in entry.findall("{*}sha256")]
                if values and all(v and len(v) == 64 for v in values):
                    return values
    raise ValueError(f"missing pinned SHA-256 for {group}:{name}:{version}/{artifact}")


def main():
    version = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text(
        encoding="utf-8"))["versions"]["kotlin"]
    metadata = ET.parse(ROOT / "gradle/verification-metadata.xml").getroot()
    marker_group = "org.jetbrains.kotlin.plugin.compose"
    marker = marker_group + ".gradle.plugin"
    module_group = "org.jetbrains.kotlin"
    module = "compose-compiler-gradle-plugin"
    marker_file = f"{marker}-{version}.pom"
    module_file = f"{module}-{version}.module"
    marker_path = f"{marker_group.replace('.', '/')}/{marker}/{version}/{marker_file}"
    module_path = f"{module_group.replace('.', '/')}/{module}/{version}/{module_file}"
    marker_hashes = hashes(metadata, marker_group, marker, version, marker_file)
    module_hashes = hashes(metadata, module_group, module, version, module_file)
    opener = urllib.request.build_opener(RestrictedRedirect())
    rows = [
        {"artifact": "marker", **observe(opener, CENTRAL + marker_path, marker_hashes)},
        {"artifact": "marker", **observe(opener, PORTAL + marker_path, marker_hashes)},
        {"artifact": "implementation-module", **observe(opener, CENTRAL + module_path, module_hashes)},
    ]
    output = pathlib.Path(sys.argv[1])
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps({"schemaVersion": 1, "version": version,
                                  "observations": rows}, indent=2) + "\n", encoding="utf-8")
    # Observations can be negative; only the subsequent strict Gradle
    # build qualifies the selected resolution path. Never modify pins.
    print(json.dumps(rows, indent=2))


if __name__ == "__main__":
    main()
