import unittest

from report_profile import verify_server


class ServerEventReportTest(unittest.TestCase):
    def setUp(self):
        self.text = "\n".join((
            "[Nut-Profile/INFO] [NutProfile] window=1 ticks=2 preCalls=2 postCalls=2 preNs=130 postNs=100 "
            "serverHandlers=8 serverHandlerNs=190 serverOverflow=0",
            "[Nut-Profile/INFO] [NutServerEvent] window=1 phase=START method=A.begin calls=2 totalNs=105 peakNs=55",
            "[Nut-Profile/INFO] [NutServerEvent] window=1 phase=END method=B.end calls=2 totalNs=72 peakNs=44"))

    def test_complete(self):
        verify_server(self.text, 1)

    def test_observation_errors(self):
        for old, new in (("postCalls=2", "postCalls=1"), ("preCalls=2", "preCalls=3"), ("serverOverflow=0", "serverOverflow=1"),
                         ("serverHandlers=8", "serverHandlers=3"), ("serverHandlerNs=190", "serverHandlerNs=250"),
                         ("serverHandlerNs=190", "serverHandlerNs=160"), ("peakNs=55", "peakNs=52"),
                         ("phase=END", "phase=START"), ("preNs=130", "preNs=100"), ("B.end", "anonymous"),
                         ("[Nut-Profile/INFO] [NutServerEvent]", "[Server thread/INFO] [NutServerEvent]")):
            with self.subTest(old=old), self.assertRaises(RuntimeError):
                verify_server(self.text.replace(old, new), 1)
        with self.assertRaises(RuntimeError):
            verify_server(self.text, 2)


if __name__ == "__main__":
    unittest.main()
