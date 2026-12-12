"""
Proves the exported model.json gives the same answers as scikit-learn, using plain Python
only (the same steps the TypeScript Edge Function runs). Also tests the text clean-up.

Run from the repository root after `python ml/train.py`:
    python -m unittest discover -s ml -p "test_*.py"
"""
import json
import sys
import unittest
from pathlib import Path

ML = Path(__file__).resolve().parent
sys.path.insert(0, str(ML))
import features  # noqa: E402

TOLERANCE = 1e-4  # weights are rounded to 6 decimals in model.json


class CleanTest(unittest.TestCase):
    def test_lowercase_and_punctuation(self):
        self.assertEqual(features.clean("  Klinik BUKA pukul berapa?!  "), "klinik buka pukul berapa")

    def test_slang(self):
        self.assertEqual(features.clean("nk cnsel appt esk"), "nak cancel appointment esok")
        self.assertEqual(features.clean("x boleh datang"), "tak boleh datang")
        self.assertEqual(features.clean("camne nak check-in"), "macam mana nak check in")

    def test_slang_to_two_words(self):
        self.assertEqual(features.clean("harini"), "hari ini")

    def test_empty_and_symbols(self):
        self.assertEqual(features.clean(""), "")
        self.assertEqual(features.clean("?!..."), "")
        self.assertEqual(features.features(""), [])

    def test_features(self):
        feats = features.features("hi doctor")
        self.assertIn("w:hi", feats)
        self.assertIn("w:hi doctor", feats)
        self.assertIn("c: hi", feats)
        self.assertIn("c:hi ", feats)
        self.assertIn("c: doct", feats)
        self.assertNotIn("c:i d", feats)  # character n-grams never cross words


class ExportAgreementTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        model_path = ML / "model.json"
        samples_path = ML / "export_samples.json"
        if not model_path.exists() or not samples_path.exists():
            raise unittest.SkipTest("Run python ml/train.py first.")
        cls.model = features.load_model(model_path)
        cls.samples = json.loads(samples_path.read_text(encoding="utf-8"))

    def test_slang_in_model_matches_code(self):
        self.assertEqual(self.model["slang"], features.SLANG)

    def test_samples_match_scikit_learn(self):
        self.assertGreaterEqual(len(self.samples), 5)
        for sample in self.samples:
            with self.subTest(text=sample["text"]):
                intent, confidence, probs, _ = features.predict(self.model, sample["text"])
                self.assertEqual(intent, sample["intent"])
                self.assertAlmostEqual(confidence, sample["confidence"], delta=TOLERANCE)
                for label, p in sample["probs"].items():
                    self.assertAlmostEqual(probs[label], p, delta=TOLERANCE)

    def test_matches_a_fresh_scikit_learn_model(self):
        """Retrain the exported model and compare on messages that are not in export_samples.json."""
        import train
        rows = train.read_csv(train.DATASET)
        pipe = train.make_pipeline(self.model["C"]).fit([t for t, _ in rows], [l for _, l in rows])
        messages = ["boleh tolong cancelkan booking saya", "what time u open tmr",
                    "nak jumpa dr syirah", "lupa password", "hello hello"]
        for text, row in zip(messages, pipe.predict_proba(messages)):
            with self.subTest(text=text):
                intent, _, probs, _ = features.predict(self.model, text)
                self.assertEqual(intent, pipe.classes_[row.argmax()])
                for label, p in zip(pipe.classes_, row):
                    self.assertAlmostEqual(probs[label], float(p), delta=TOLERANCE)

    def test_gibberish_is_fallback(self):
        """Unknown input must never become an action."""
        for text in ["zzqx vvkk", "asdkjh qwe", "hjkl", "xyzzy plugh"]:
            with self.subTest(text=text):
                intent, _, _, _ = features.predict(self.model, text)
                self.assertEqual(intent, "FALLBACK")

    def test_empty_text_has_no_features_and_is_fallback(self):
        intent, _, _, known = features.predict(self.model, "   ")
        self.assertEqual(known, 0)
        self.assertEqual(intent, "FALLBACK")


if __name__ == "__main__":
    unittest.main()
