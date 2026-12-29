import copy
import unittest

from scripts.tests.test_fabric_to_neoforge_1211_publication import _valid_suite, _hex, rs
import release_coverage


class PublicationTest(unittest.TestCase):
    def test_route_zip_controls_and_target_profile_are_bound(self):
        suite = _valid_suite()
        prod = suite["producerSha256"]
        suite.update(schema="modporter.neoforge-to-fabric-1211-observations.v1", componentsZipSha256=prod)
        suite["from"], suite["to"] = rs.NEO_TO_FABRIC1211
        suite["baselineProof"].update(loader="fabric", minecraft="1.21.1",
                                      loaderVersion="0.18.4", javaMajor=21)
        suite["refusals"][0]["testedProducer"] = prod
        verify = release_coverage.OBSERVATIONS[suite["schema"]]
        self.assertIs(verify, rs.verify_neoforge_to_fabric_1211_publication)
        verify(suite, prod, suite["tag"])
        for field, value in (("componentsZipSha256", _hex(999)), ("from", suite["to"]),
                             ("host", "Linux"), ("refusals", [])):
            with self.assertRaises(ValueError):
                verify(dict(suite, **{field: value}), prod, suite["tag"])
        for section, field, value in (("refusals", "testedProducer", _hex(999)),
                                      ("refusals", "portExit", True),
                                      ("refusals", "portExit", 1.0),
                                      ("refusals", "id", suite["cases"][0]["id"]),
                                      ("cases", "clientStrictVerified", False),
                                      ("cases", "serverBoot2Passed", False)):
            bad = copy.deepcopy(suite)
            bad[section][0][field] = value
            with self.assertRaises(ValueError):
                verify(bad, prod, suite["tag"])
        suite["baselineProof"]["loaderVersion"] = "other"
        with self.assertRaises(ValueError):
            verify(suite, prod, suite["tag"])
