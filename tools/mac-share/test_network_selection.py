import subprocess
import unittest
from unittest.mock import patch

from share import detect_host


class NetworkSelectionTest(unittest.TestCase):
    def select(self, default, interfaces, addresses):
        def run(command, **kwargs):
            if command[0] == "/sbin/route":
                output = f"  interface: {default}" if default else None
            elif command[1] == "getiflist":
                output = " ".join(interfaces)
            else:
                self.assertIn(command[2], addresses, "Unexpected interface probe")
                output = addresses[command[2]]
            return subprocess.CompletedProcess(command, 0 if output else 1, stdout=output or "")

        with patch("share.subprocess.run", side_effect=run):
            return detect_host()

    def test_vpn_default_falls_back_to_wifi_even_with_unconfigured_ethernet(self):
        self.assertEqual(self.select("utun4", ["en3", "utun4", "en0"],
                                     {"en3": None, "en0": "192.168.1.27"}), "192.168.1.27")

    def test_prefers_active_default_ethernet_to_other_lan(self):
        self.assertEqual(self.select("en7", ["en0", "en7"], {"en7": "10.1.2.3"}), "10.1.2.3")

    def test_local_network_works_without_an_internet_route(self):
        self.assertEqual(self.select(None, ["en0", "en5"],
                                     {"en0": "169.254.1.1", "en5": "172.20.1.9"}), "172.20.1.9")

    def test_tunnel_only_shows_recovery_action(self):
        with self.assertRaisesRegex(ValueError, "Start Sharing"):
            self.select("utun4", ["lo0", "utun4", "en0"], {"en0": None})
