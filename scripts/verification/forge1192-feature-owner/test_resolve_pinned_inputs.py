"""Local byte identity and role-order tests; not SDK/native tests."""
import hashlib
from pathlib import Path
import tempfile
import unittest

from resolve_pinned_inputs import resolve


class CacheSelection(unittest.TestCase):
    def test_physical_exact_bytes(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)
            early=root/"early"; early.mkdir()
            later=root/"later"; later.mkdir()
            expected=b"exact-file"
            name="named.jar"
            (early/name).write_bytes(b"not exact")
            actual=later/name
            actual.write_bytes(expected)
            digest=hashlib.sha256(expected).hexdigest()
            self.assertEqual(resolve((early,later),[(name,digest)])[(name,digest)],str(actual))
            with self.assertRaisesRegex(ValueError,"1 same-name local candidates"):
                resolve((early,),[(name,digest)])
            actual.unlink()
            (later/name).symlink_to(early/name)
            with self.assertRaisesRegex(ValueError,"1 same-name local candidates"):
                resolve((early,later),[(name,digest)])


if __name__=="__main__":
    unittest.main()
