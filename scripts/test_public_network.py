"""Exercise the actual Python sitecustomize in an isolated interpreter, without network requests."""

import os
from pathlib import Path
import subprocess
import sys
import unittest


class NetworkPolicyTest(unittest.TestCase):
    def test_dns64(self):
        path = Path(__file__).resolve().parents[1] / "app/src/main/java/app/snaptok/security/PublicNetworkGuard.kt"
        script = path.read_text().split('val PYTHON_SITECUSTOMIZE: String = """', 1)[1].split('""".trimIndent()', 1)[0]
        checks = """
assert _is_public_ip('2606:4700:4700::1111')
for ipv4 in ('93.184.216.34', '8.8.8.8'):
    assert _is_public_ip('64:ff9b::' + ipv4)
for ipv4 in ('127.0.0.1', '10.1.2.3', '100.64.0.1', '192.0.0.9', '192.0.2.1', '169.254.1.1', '192.168.1.1'):
    assert not _is_public_ip('64:ff9b::' + ipv4)
assert not _is_public_ip('64:ff9b:1::1')
"""
        subprocess.run([sys.executable, "-I", "-c", script + checks], check=True,
                       env={**os.environ, "SNAPTOK_BLOCK_PRIVATE_NET": "1"})


if __name__ == "__main__":
    unittest.main()
