#!/usr/bin/env python3
"""Generate and validate Sherpa-ONNX BPE keyword tokens for Idraak."""

from __future__ import annotations

import argparse
from pathlib import Path

import sentencepiece as spm


WAKE_PHRASE = "IDRAAK"


def read_token_ids(tokens_file: Path) -> dict[str, int]:
    if not tokens_file.is_file():
        raise SystemExit(f"Model token vocabulary not found: {tokens_file}")

    token_ids: dict[str, int] = {}
    for line_number, line in enumerate(tokens_file.read_text(encoding="utf-8").splitlines(), 1):
        fields = line.rsplit(maxsplit=1)
        if len(fields) != 2:
            continue
        try:
            token_id = int(fields[1])
        except ValueError:
            continue
        token_ids[fields[0]] = token_id

    if not token_ids:
        raise SystemExit(f"Model token vocabulary is empty or invalid: {tokens_file}")
    return token_ids


def validate_model_tokens(tokens: list[str], tokens_file: Path, processor) -> None:
    token_ids = read_token_ids(tokens_file)
    unknown_id = processor.unk_id()
    missing: list[str] = []
    mismatched: list[str] = []

    for token in tokens:
        sentencepiece_id = processor.piece_to_id(token)
        model_id = token_ids.get(token)
        if model_id is None:
            missing.append(token)
        elif sentencepiece_id == unknown_id or model_id != sentencepiece_id:
            mismatched.append(token)

    if missing or mismatched:
        details = []
        if missing:
            details.append("missing from tokens.txt: " + ", ".join(missing))
        if mismatched:
            details.append("SentencePiece ID differs from tokens.txt: " + ", ".join(mismatched))
        raise SystemExit(
            "Generated IDRAAK keyword is incompatible with the downloaded KWS model ("
            + "; ".join(details)
            + "). Refusing to package a wake phrase that can crash stream creation."
        )


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", required=True, type=Path)
    parser.add_argument("--tokens", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()

    if not args.model.is_file():
        raise SystemExit(f"SentencePiece model not found: {args.model}")

    processor = spm.SentencePieceProcessor(model_file=str(args.model))
    tokens = processor.encode(WAKE_PHRASE, out_type=str)
    if not tokens:
        raise SystemExit("SentencePiece returned no tokens for IDRAAK.")

    validate_model_tokens(tokens, args.tokens, processor)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(" ".join(tokens) + "\n", encoding="utf-8")
    print(f"Validated IDRAAK wake phrase tokens: {' '.join(tokens)}")


if __name__ == "__main__":
    main()
