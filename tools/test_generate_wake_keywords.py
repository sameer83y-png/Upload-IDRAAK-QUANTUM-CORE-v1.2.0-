import tempfile
import unittest
from pathlib import Path

from generate_wake_keywords import validate_model_tokens


class FakeSentencePiece:
    def __init__(self, ids):
        self.ids = ids

    def unk_id(self):
        return 0

    def piece_to_id(self, token):
        return self.ids.get(token, 0)


class WakeKeywordValidationTests(unittest.TestCase):
    def write_vocab(self, directory, rows):
        path = Path(directory) / "tokens.txt"
        path.write_text("\n".join(rows) + "\n", encoding="utf-8")
        return path

    def test_accepts_tokens_when_model_ids_match(self):
        with tempfile.TemporaryDirectory() as directory:
            vocab = self.write_vocab(directory, ["<unk> 0", "▁ID 1", "RAAK 2"])
            validate_model_tokens(["▁ID", "RAAK"], vocab, FakeSentencePiece({"▁ID": 1, "RAAK": 2}))

    def test_rejects_token_missing_from_model_vocabulary(self):
        with tempfile.TemporaryDirectory() as directory:
            vocab = self.write_vocab(directory, ["<unk> 0", "▁ID 1"])
            with self.assertRaises(SystemExit):
                validate_model_tokens(["▁ID", "RAAK"], vocab, FakeSentencePiece({"▁ID": 1, "RAAK": 0}))

    def test_rejects_sentencepiece_id_mismatch(self):
        with tempfile.TemporaryDirectory() as directory:
            vocab = self.write_vocab(directory, ["<unk> 0", "▁ID 1"])
            with self.assertRaises(SystemExit):
                validate_model_tokens(["▁ID"], vocab, FakeSentencePiece({"▁ID": 7}))


if __name__ == "__main__":
    unittest.main()
