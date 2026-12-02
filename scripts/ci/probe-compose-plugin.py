#!/usr/bin/env python3
"""Read-only bounded upstream probe for #199/#204; never changes trust pins."""
import hashlib
import http.client
import json
import pathlib
import re
import sys
import time
import tomllib
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[2]
CENTRAL = "https://repo.maven.apache.org/maven2/"
PORTAL = "https://plugins.gradle.org/m2/"
GOOGLE = "https://dl.google.com/dl/android/maven2/"
ALLOWED_HOSTS = {
    "repo.maven.apache.org", "plugins.gradle.org", "plugins-artifacts.gradle.org",
    "repo1.maven.org", "dl.google.com", "maven.google.com",
}
MAX_BYTES = 256 * 1024
MAX_JAR_BYTES = 8 * 1024 * 1024
READ_CHUNK = 64 * 1024
MAX_VARIANT_JARS = 4
OBSERVATION_SECONDS = 30


class RestrictedRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        url = urllib.parse.urlsplit(newurl)
        if url.scheme != "https" or url.hostname not in ALLOWED_HOSTS:
            raise urllib.error.URLError("unexpected redirect host")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def observe(opener, url, expected, max_bytes=MAX_BYTES):
    """Hash complete response bytes only; absence of a pin is not a match."""
    started = time.monotonic()
    row = {
        "sourceHost": urllib.parse.urlsplit(url).hostname,
        "expectedSha256": expected,
        "maxBytes": max_bytes,
    }
    try:
        with opener.open(url, timeout=15) as response:
            row["httpStatus"] = response.status
            final = urllib.parse.urlsplit(response.url)
            row["finalHost"] = final.hostname
            if final.scheme != "https" or final.hostname not in ALLOWED_HOSTS:
                row["outcome"] = "UNEXPECTED_ENDPOINT"
                return row
            if response.status != 200:
                row["outcome"] = "HTTP_ERROR"
                return row
            declared = response.headers.get("Content-Length")
            if declared is not None:
                if not declared.isascii() or not declared.isdecimal():
                    row["outcome"] = "INVALID_LENGTH"
                    return row
                if int(declared) > max_bytes:
                    row["outcome"] = "OVERSIZED"
                    return row
            digest = hashlib.sha256()
            count = 0
            while True:
                if time.monotonic() - started >= OBSERVATION_SECONDS:
                    row["outcome"] = "DEADLINE"
                    return row
                chunk = response.read(min(READ_CHUNK, max_bytes + 1 - count))
                if not chunk:
                    break
                count += len(chunk)
                if count > max_bytes:
                    row["outcome"] = "OVERSIZED"
                    return row
                digest.update(chunk)
            row["sizeBytes"] = count
            if declared is not None and count != int(declared):
                row["outcome"] = "TRUNCATED_OR_LENGTH_MISMATCH"
                return row
            row["sha256"] = digest.hexdigest()
            if count == 0:
                row["outcome"] = "EMPTY"
            elif not expected:
                row["outcome"] = "UNPINNED"
            else:
                row["outcome"] = "MATCH" if row["sha256"] in expected else "MISMATCH"
    except urllib.error.HTTPError as exc:
        row.update(
            httpStatus=exc.code,
            finalHost=urllib.parse.urlsplit(exc.geturl()).hostname,
            outcome="HTTP_ERROR",
        )
        exc.close()
    except (OSError, ValueError, EOFError, http.client.HTTPException) as exc:
        row.update(outcome="UNAVAILABLE", errorClass=type(exc).__name__)
        if isinstance(exc, urllib.error.URLError):
            row["reasonClass"] = type(exc.reason).__name__
    finally:
        row["elapsedMs"] = round((time.monotonic() - started) * 1000)
    return row


def pinned_artifacts(root, group, name, version):
    """Return only exact checked-in SHA-256 pins, not new trust material."""
    matches = [
        component for component in root.findall(".//{*}component")
        if (component.get("group"), component.get("name"), component.get("version"))
        == (group, name, version)
    ]
    if len(matches) != 1:
        raise ValueError(f"expected exactly one component for {group}:{name}:{version}")
    result = {}
    for entry in matches[0].findall("{*}artifact"):
        artifact = entry.get("name")
        values = [element.get("value") for element in entry.findall("{*}sha256")]
        if not values:
            continue
        if not artifact or not re.fullmatch(r"[A-Za-z0-9._-]+", artifact):
            raise ValueError("invalid pinned artifact name")
        if artifact in result or not all(v and re.fullmatch(r"[0-9a-f]{64}", v) for v in values):
            raise ValueError(f"invalid or duplicate SHA-256 pins for {artifact}")
        result[artifact] = values
    return result


def build_probes(metadata, version):
    if not re.fullmatch(r"[A-Za-z0-9._-]+", version):
        raise ValueError("invalid Kotlin version")
    marker_group = "org.jetbrains.kotlin.plugin.compose"
    marker = marker_group + ".gradle.plugin"
    module_group = "org.jetbrains.kotlin"
    module = "compose-compiler-gradle-plugin"
    marker_file = f"{marker}-{version}.pom"
    module_file = f"{module}-{version}.module"
    pom_file = f"{module}-{version}.pom"
    marker_pins = pinned_artifacts(metadata, marker_group, marker, version)
    module_pins = pinned_artifacts(metadata, module_group, module, version)
    if marker_file not in marker_pins or module_file not in module_pins:
        raise ValueError("missing mandatory marker/module SHA-256")
    jars = sorted(
        name for name in module_pins
        if name.startswith(f"{module}-{version}") and name.endswith(".jar")
    )
    if not 1 <= len(jars) <= MAX_VARIANT_JARS:
        raise ValueError("unexpected number of pinned implementation variant JARs")

    def probe(role, repository, group, name, file, pins, limit=MAX_BYTES):
        path = f"{group.replace('.', '/')}/{name}/{version}/{file}"
        return {
            "artifact": role, "file": file,
            "url": repository + path, "expected": pins, "limit": limit,
        }

    rows = [
        probe("marker", CENTRAL, marker_group, marker, marker_file, marker_pins[marker_file]),
        probe("marker", PORTAL, marker_group, marker, marker_file, marker_pins[marker_file]),
    ]
    # Google is the first configured plugin repository. A 404 there may be
    # normal; a timeout/5xx is a distinct observation, not a Gradle verdict.
    for repository in (GOOGLE, CENTRAL, PORTAL):
        rows.append(probe("implementation-pom", repository, module_group, module,
                          pom_file, module_pins.get(pom_file, [])))
        rows.append(probe("implementation-module", repository, module_group, module,
                          module_file, module_pins[module_file]))
    for jar in jars:
        rows.append(probe("implementation-variant-jar", CENTRAL, module_group, module,
                          jar, module_pins[jar], MAX_JAR_BYTES))
    return rows


def main():
    version = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text(
        encoding="utf-8"))["versions"]["kotlin"]
    metadata = ET.parse(ROOT / "gradle/verification-metadata.xml").getroot()
    opener = urllib.request.build_opener(RestrictedRedirect())
    rows = [
        {
            "artifact": probe["artifact"], "file": probe["file"],
            **observe(opener, probe["url"], probe["expected"], probe["limit"]),
        }
        for probe in build_probes(metadata, version)
    ]
    output = pathlib.Path(sys.argv[1])
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text(json.dumps({"schemaVersion": 2, "version": version,
                                  "observations": rows}, indent=2) + "\n", encoding="utf-8")
    # Negative observations are retained. The strict Gradle build, not this
    # diagnostic, qualifies actual resolution. Never infer new trust pins.
    print(json.dumps(rows, indent=2))


if __name__ == "__main__":
    main()
