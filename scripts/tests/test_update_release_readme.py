from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from update_release_readme import readme_for_release


README = """# ModPorter

**[Download v0.5.4](https://github.com/CrabMods/modporter/releases/tag/v0.5.4)**

## Quick Start

### 1. Download & Verify `v0.5.4`

curl https://github.com/CrabMods/modporter/releases/download/v0.5.4/modporter-0.5.4-all.jar
curl https://github.com/CrabMods/modporter/releases/download/v0.5.4/SHA256SUMS
java -jar modporter-0.5.4-all.jar inspect

## Historical results

See the v0.5.4 benchmark and modporter-0.5.4-all.jar.
"""


class UpdateReleaseReadmeTests(unittest.TestCase):
    def test_updates_active_examples_and_keeps_historical_results(self):
        updated = readme_for_release(README, "v0.5.10")
        active, historical = updated.split("## Historical results")
        self.assertNotIn("0.5.4", active)
        self.assertIn("/download/v0.5.10/SHA256SUMS", active)
        self.assertIn("java -jar modporter-0.5.10-all.jar", active)
        self.assertIn("the v0.5.4 benchmark and modporter-0.5.4-all.jar", historical)

    def test_replays_and_older_releases_do_not_rewrite_the_file(self):
        self.assertEqual(readme_for_release(README, "v0.5.4"), README)
        self.assertEqual(readme_for_release(README, "v0.5.3"), README)
        with self.assertRaises(ValueError):
            readme_for_release(README, "v0.6.0-draft")
