#!/usr/bin/env python3
"""Generate Sherpa-ONNX BPE keyword tokens for Idraak's English wake phrase."""

from __future__ import annotations

import argparse
from pathlib import Path

import sentencepiece as spm


WAKE_PHRASE = "IDRAAK"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()

    if not args.model.is_file():
        raise SystemExit(f"SentencePiece model not found: {args.model}")

    processor = spm.SentencePieceProcessor(model_file=str(args.model))
    tokens = processor.encode(WAKE_PHRASE, out_type=str)
    if not tokens:
        raise SystemExit("SentencePiece returned no tokens for IDRAAK.")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(" ".join(tokens) + "\n", encoding="utf-8")
    print(f"Generated wake phrase tokens for {WAKE_PHRASE}: {' '.join(tokens)}")


if __name__ == "__main__":
    main()
