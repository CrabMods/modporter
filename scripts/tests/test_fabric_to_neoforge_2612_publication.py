import copy
import unittest

from scripts.tests.test_fabric_to_neoforge_1211_publication import _valid_suite, _hex, rs
import release_coverage


class PublicationTest(unittest.TestCase):
    def test_route_zip_controls_and_target_profile_are_bound(self):
        suite = _valid_suite()
        prod = suite["producerSha256"]
        suite.update(schema="modporter.fabric-to-neoforge-2612-observations.v1", componentsZipSha256=prod)
        suite["from"], suite["to"] = rs.FABRIC_TO_NEO2612
        suite["baselineProof"].update(loader="neoforge", minecraft="26.1.2",
                                      loaderVersion="26.1.2.126", javaMajor=25)
        suite["refusals"][0]["testedProducer"] = prod
        verify = release_coverage.OBSERVATIONS[suite["schema"]]
        self.assertIs(verify, rs.verify_fabric_to_neoforge_2612_publication)
        verify(suite, prod, suite["tag"])
        for field, value in (("componentsZipSha256", _hex(999)), ("from", suite["to"]),
                             ("host", "Linux"), ("refusals", [])):
            with self.assertRaises(ValueError):
                verify(dict(suite, **{field: value}), prod, suite["tag"])
        for section, field, value in (("refusals", "testedProducer", _hex(999)),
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
