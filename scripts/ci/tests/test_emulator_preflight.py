"""Exercise the actual shell preflight functions without SDK/network/emulator."""
import os
import pathlib
import subprocess
import tempfile
import unittest

SCRIPT = pathlib.Path(__file__).resolve().parents[1] / "prepare-emulator.sh"


class EmulatorPreflightTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = pathlib.Path(self.temp.name)
        self.manager = self.root / "sdkmanager"
        self.manager.write_text("""#!/bin/bash
set -eu
n=0
if [[ -f "$COUNTER" ]]; then n=$(cat "$COUNTER"); fi
n=$((n+1))
echo "$n" > "$COUNTER"
if [[ "$n" -lt "$SUCCEED_AFTER" ]]; then
    echo 'Error on ZipFile unknown archive'
    exit 1
fi
if [[ "$MAKE_FILE" == 1 ]]; then echo ok > "$PACKAGE_FILE"; fi
""")
        self.manager.chmod(0o755)
        self.env = dict(os.environ, COUNTER=str(self.root / "attempts"),
                        PACKAGE_FILE=str(self.root / "package"),
                        SUCCEED_AFTER="2", MAKE_FILE="1")

    def shell(self, body):
        return subprocess.run(
            ["bash", "-c", 'source "$1"; shift; sleep() { :; }; ' + body,
             "_", str(SCRIPT), str(self.manager), str(self.root)],
            env=self.env, text=True, capture_output=True, timeout=15,
        )

    def install(self):
        return self.shell(
            'sdk_install_with_retry "$1" emulator "$2/logs" test -s "$PACKAGE_FILE"')

    def test_retry_after_failed_archive(self):
        result = self.install()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("2", (self.root / "attempts").read_text().strip())
        self.assertIn("unknown archive", (self.root / "logs/sdk-install-emulator-attempt-1.log").read_text())
        self.assertTrue((self.root / "logs/sdk-install-emulator-attempt-2.log").exists())

    def test_exhausted_retries_fail_closed(self):
        self.env["SUCCEED_AFTER"] = "9"
        result = self.install()
        self.assertNotEqual(0, result.returncode)
        self.assertEqual("3", (self.root / "attempts").read_text().strip())
        self.assertIn("failed provisioning", result.stderr)

    def test_success_without_required_files_is_not_success(self):
        self.env.update(SUCCEED_AFTER="1", MAKE_FILE="0")
        result = self.install()
        self.assertNotEqual(0, result.returncode)
        self.assertEqual("3", (self.root / "attempts").read_text().strip())

    def test_existing_valid_package_never_downloads(self):
        (self.root / "package").write_text("ok")
        self.assertEqual(0, self.install().returncode)
        self.assertFalse((self.root / "attempts").exists())

    def test_partial_image_directory_rejected(self):
        image = self.root / "image"
        image.mkdir()
        (image / "source.properties").write_text("Pkg.Revision=7")
        self.assertNotEqual(0, self.shell('sdk_image_ready "$2/image"').returncode)
        (image / "system.img").write_bytes(b"fixture")
        self.assertEqual(0, self.shell('sdk_image_ready "$2/image"').returncode)

    def test_boot_flag_alone_does_not_qualify(self):
        self.fake_adb("Error: settings provider not installed")
        self.assertNotEqual(0, self.shell('emulator_services_ready "$2/adb"').returncode)

    def test_ready_services_qualify(self):
        self.fake_adb("1")
        self.assertEqual(0, self.shell('emulator_services_ready "$2/adb"').returncode)

    def fake_adb(self, settings_output):
        adb = self.root / "adb"
        adb.write_text("""#!/bin/bash
case "$*" in
  'shell getprop sys.boot_completed') echo 1 ;;
  'shell pm path android') echo package:/system/framework/framework-res.apk ;;
  'shell settings get global device_provisioned') echo "$SETTINGS_OUTPUT" ;;
  *) exit 1 ;;
esac
""")
        adb.chmod(0o755)
        self.env["SETTINGS_OUTPUT"] = settings_output

    def test_stability_counter_resets_after_failure(self):
        result = self.shell("""
n=0
emulator_services_ready() {
    n=$((n+1))
    [[ "$n" -ne 3 ]]
}
wait_for_emulator_services unused
test "$n" -eq 6
""")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(2, result.stdout.count("emulator services ready 1/3"))
        self.assertIn("emulator services not ready", result.stdout)


if __name__ == "__main__":
    unittest.main()
