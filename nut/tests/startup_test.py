import unittest

from report_startup import inspect, status


def run(before=(), after=()):
    info = b"[07:00:00] [Server thread/INFO] "
    return [
        *before,
        info + b"[FML]: Forge Mod Loader has successfully loaded 295 mods",
        info + b"[InventoryProbe]: NutProbe ready seed=false inventories=208",
        info + b"[InventoryProbe]: NutProbe round=1 events=262 unique=262",
        info + b"[net.minecraft.server.MinecraftServer]: Stopping server",
        *after,
    ]


class StartupTest(unittest.TestCase):
    error = b"[06:00:00] [thread A/ERROR] [forge]: first"
    fatal = b"[06:00:10] [thread B/FATAL] [lib]: second"

    def test_exact_counts_independent_of_order_thread_and_timestamp(self):
        ref = inspect(run([self.error, self.fatal, self.error]))
        other = self.error.replace(b"thread A", b"C").replace(b"06:00", b"06:10")
        self.assertEqual(status(ref, inspect(run([other, other, self.fatal]))),
                         ((295, 2, 1, 0, 0, 0), True))
        changed = inspect(run([other, self.fatal, self.error + b" extra"]))
        self.assertEqual(status(ref, changed), ((295, 2, 1, 1, 1, 0), False))

    def test_post_ready_severity_and_dropped_messages(self):
        ref = inspect(run([self.error]))
        self.assertFalse(status(ref, inspect(run([self.error], [self.fatal])))[1])
        self.assertFalse(status(ref, inspect(run()))[1])
        self.assertFalse(status(ref, (294, ref[1], ref[2]))[1])
        self.assertFalse(status(ref, inspect(run([self.error.replace(b"ERROR", b"FATAL")])))[1])

    def test_incomplete_or_concatenated_logs(self):
        rows = run()
        for bad in ([], rows[:-1], rows[1:], rows + rows, run([b"?? /ERROR] unknown"])):
            with self.assertRaises(ValueError):
                inspect(bad)


if __name__ == "__main__":
    unittest.main()
