#!/usr/bin/env python3
"""Generate and validate Sherpa-ONNX BPE wake-word variants for Idraak."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

import sentencepiece as spm


# Common acoustic/transcription variants. Each is checked against the exact
# model vocabulary before it can be passed to Sherpa.
WAKE_PHRASES = ("IDRAAK", "IDRAK", "ADRAAK", "ADRAK")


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
            "Generated wake-word variant is incompatible with the downloaded KWS model ("
            + "; ".join(details)
            + "). Refusing to package unsupported tokens."
        )


def generate_keyword_lines(phrases, tokens_file: Path, processor) -> list[str]:
    """Return unique, vocabulary-verified lines; the primary phrase is mandatory."""
    lines: list[str] = []
    primary_phrase = phrases[0] if phrases else None

    for phrase in phrases:
        tokens = processor.encode(phrase, out_type=str)
        if not tokens:
            error = SystemExit(f"SentencePiece returned no tokens for wake phrase {phrase}.")
            if phrase == primary_phrase:
                raise error
            print(str(error) + " Skipping this optional variant.", file=sys.stderr)
            continue

        try:
            validate_model_tokens(tokens, tokens_file, processor)
        except SystemExit as error:
            if phrase == primary_phrase:
                raise
            print(f"Skipping unsupported wake phrase variant {phrase}: {error}", file=sys.stderr)
            continue

        line = " ".join(tokens)
        if line not in lines:
            lines.append(line)

    if not lines:
        raise SystemExit("No supported Idraak wake phrase could be generated.")
    return lines


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", required=True, type=Path)
    parser.add_argument("--tokens", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()

    if not args.model.is_file():
        raise SystemExit(f"SentencePiece model not found: {args.model}")

    processor = spm.SentencePieceProcessor(model_file=str(args.model))
    lines = generate_keyword_lines(WAKE_PHRASES, args.tokens, processor)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("Validated Idraak wake-word variants:")
    for line in lines:
        print("  " + line)


if __name__ == "__main__":
    main()
