import unittest

from report_combined import sparse_observation, verify_compat, verify_saves
from pack_lab import table_flags

# Short synthetic transcripts only. Never check in server console captures.
COMPAT = """Forge Mod Loader has successfully loaded 301 mods
Done (1s)
NutCompat PASS inventory
[NutWatcher] encode failed entity=crazypants.enderzoo.charge.EntityPrimedCharge field=2 type=2
[NutCharge] Restored registered EnderZoo charge metadata on read
NutCompat detached=3 originalNulls=3 identical=3 unavailableLookups=3
[NutCharge] Unverified charge registration, using original input
NutCompat PASS charge
NutCompat PASS worldEdit
NutCompat checks finished
Save complete.
Stopping server
Unloading dimension 0
"""
SAVE = ("[NutSave] merged=true complete=true worlds=86 requests=258 attempts=3 gzipWorkers=2 "
        "zlibRetriesTotal=0 zlibFallbacksTotal=0 gzipFallbacksTotal=0 gzipBlocksTotal=20 zlibChunksTotal=33")
AUTO = SAVE + " itemDataHits=84 itemDataInvalidations=0"
RUN = f"""NutProbe ticketIndustry round=0 chunks=96 policyClasses=0
{AUTO}
NutProbe ticketIndustry round=1 chunks=96 policyClasses=3
NutProbe round=1 events=86 unique=86
NutProbe writer round=1 status=idle
{AUTO}
NutProbe ticketIndustry round=2 chunks=96 policyClasses=3
NutProbe round=2 events=86 unique=86
CONSOLE: Forcing save..
Save complete.
Stopping server
{SAVE}
"""


class CombinedTest(unittest.TestCase):
    def test_one_switch_only(self):
        for stock, value in [(True, "false"), (False, "true")]:
            self.assertEqual(table_flags(stock, None, None),
                             ("-Dnut.sparseChunks=" + value, "-Dnut.rangeChecks=" + value))
            for setting in ["on", "off"]:
                sparse, ranges = table_flags(stock, setting, None)
                self.assertEqual(sparse, "-Dnut.sparseChunks=" + str(setting == "on").lower())
                self.assertEqual(ranges, "-Dnut.rangeChecks=" + value)
        self.assertEqual(table_flags(True, None, "sparseChunks"), table_flags(True, None, None))
        for stock, setting in ((False, None), (True, "on"), (True, "off")):
            with self.assertRaises(RuntimeError):
                table_flags(stock, setting, "sparseChunks")

    def test_all_probes(self):
        verify_compat(COMPAT)
        self.assertEqual(verify_saves(RUN, 2), {"rounds": 2, "hits": 168, "shutdownRequests": 258, "shutdownAttempts": 3})

    def test_failed_run_stays_failed(self):
        for bad in ("NutCompat FAILED charge", "NutProbe FAILED", "Exception in thread", "[Worker/ERROR]",
                    "[Server/FATAL]", "NutCompat PASS inventory", "[NutWatcher] encode failed"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                verify_compat(COMPAT + bad)

    def test_missing_or_disordered_marker(self):
        for key in ("field=2", "identical=3", "Unverified charge registration", "PASS worldEdit",
                    "Save complete.", "Unloading dimension"):
            with self.subTest(key=key), self.assertRaises(ValueError):
                verify_compat(COMPAT.replace(key, "missing"))
        with self.assertRaises(ValueError):
            verify_compat(COMPAT.replace("NutCompat PASS inventory", "") + "NutCompat PASS inventory")

    def test_incomplete_saves(self):
        for key, wrong in (("zlibFallbacksTotal=0", "zlibFallbacksTotal=1"), ("merged=true", "merged=false"),
                           ("requests=258", "requests=255"), ("unique=86", "unique=85"), ("chunks=96", "chunks=95"),
                           ("round=2 events=", "round=1 events="), ("status=idle", "status=nextSave"),
                           ("Save complete.", SAVE), ("attempts=3", "attempts=258")):
            with self.subTest(key=key), self.assertRaises(ValueError):
                verify_saves(RUN.replace(key, wrong, 1), 2)
        with self.assertRaises(ValueError):
            verify_saves(RUN + SAVE, 2)
        with self.assertRaises(ValueError):
            verify_saves(RUN.rstrip() + " itemDataHits=84", 2)

    def test_no_performance_claim_for_short_runs(self):
        with self.assertRaises(ValueError):
            sparse_observation(RUN, 400, 2, 147)
