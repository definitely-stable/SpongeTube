"""Offline tests of the exact diagnostic implementation."""
import hashlib
import importlib.util
import io
import pathlib
import unittest
import urllib.error
import xml.etree.ElementTree as ET

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "probe-compose-plugin.py"
SPEC = importlib.util.spec_from_file_location("compose_probe", SCRIPT)
probe = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(probe)

URL = probe.CENTRAL + "artifact"
PIN = hashlib.sha256(b"artifact").hexdigest()


class Response(io.BytesIO):
    status = 200
    url = URL
    headers = {}


class Opener:
    def __init__(self, value):
        self.value = value

    def open(self, url, timeout):
        if isinstance(self.value, Exception):
            raise self.value
        return self.value


class ComposeProbeTests(unittest.TestCase):
    def test_exact_pinned_bytes_match(self):
        row = probe.observe(Opener(Response(b"artifact")), URL, [PIN])
        self.assertEqual("MATCH", row["outcome"])
        self.assertEqual(PIN, row["sha256"])
        self.assertEqual(8, row["sizeBytes"])

    def test_wrong_bytes_do_not_match(self):
        self.assertEqual("MISMATCH", probe.observe(Opener(Response(b"x")), URL, [PIN])["outcome"])

    def test_unpinned_pom_is_not_match(self):
        row = probe.observe(Opener(Response(b"artifact")), URL, [])
        self.assertEqual("UNPINNED", row["outcome"])
        self.assertEqual(PIN, row["sha256"])

    def test_oversized_body_not_hashed_as_complete(self):
        row = probe.observe(Opener(Response(b"12345")), URL, [PIN], max_bytes=4)
        self.assertEqual("OVERSIZED", row["outcome"])
        self.assertNotIn("sha256", row)

    def test_truncated_body_is_not_a_complete_digest(self):
        response = Response(b"artifact")
        response.headers = {"Content-Length": "9"}
        row = probe.observe(Opener(response), URL, [PIN])
        self.assertEqual("TRUNCATED_OR_LENGTH_MISMATCH", row["outcome"])
        self.assertNotIn("sha256", row)

    def test_declared_oversized_body_is_not_read(self):
        response = Response(b"artifact")
        response.headers = {"Content-Length": "999"}
        row = probe.observe(Opener(response), URL, [PIN], max_bytes=8)
        self.assertEqual("OVERSIZED", row["outcome"])
        self.assertNotIn("sha256", row)

    def test_empty_body_is_not_match(self):
        row = probe.observe(Opener(Response(b"")), URL, [hashlib.sha256(b"").hexdigest()])
        self.assertEqual("EMPTY", row["outcome"])

    def test_http_failure_preserves_status(self):
        error = urllib.error.HTTPError(URL, 503, "unavailable", {}, io.BytesIO())
        row = probe.observe(Opener(error), URL, [PIN])
        self.assertEqual("HTTP_ERROR", row["outcome"])
        self.assertEqual(503, row["httpStatus"])
        self.assertNotIn("sha256", row)

    def test_unavailable_reports_reason_class_not_text(self):
        error = urllib.error.URLError(TimeoutError("private diagnostic detail"))
        row = probe.observe(Opener(error), URL, [PIN])
        self.assertEqual("UNAVAILABLE", row["outcome"])
        self.assertEqual("TimeoutError", row["reasonClass"])
        self.assertNotIn("private diagnostic detail", str(row))

    def test_unexpected_final_host_rejected(self):
        response = Response(b"artifact")
        response.url = "https://unexpected.invalid/artifact"
        self.assertEqual("UNEXPECTED_ENDPOINT", probe.observe(Opener(response), URL, [PIN])["outcome"])

    def test_real_repository_pins_drive_variant_selection(self):
        root = ET.parse(probe.ROOT / "gradle/verification-metadata.xml").getroot()
        version = probe.tomllib.loads((probe.ROOT / "gradle/libs.versions.toml").read_text())["versions"]["kotlin"]
        rows = probe.build_probes(root, version)
        self.assertEqual(2, sum(r["artifact"] == "marker" for r in rows))
        self.assertEqual(3, sum(r["artifact"] == "implementation-module" for r in rows))
        self.assertEqual(3, sum(r["artifact"] == "implementation-pom" for r in rows))
        jars = [r for r in rows if r["artifact"] == "implementation-variant-jar"]
        self.assertTrue(jars)
        self.assertTrue(all(r["expected"] and r["limit"] == probe.MAX_JAR_BYTES for r in jars))
        self.assertTrue(any(r["url"].startswith(probe.GOOGLE) for r in rows))

    def test_missing_component_rejected(self):
        with self.assertRaises(ValueError):
            probe.build_probes(ET.fromstring("<verification-metadata/>"), "2.2.10")


if __name__ == "__main__":
    unittest.main()
