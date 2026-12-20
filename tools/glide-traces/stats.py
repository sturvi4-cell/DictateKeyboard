#!/usr/bin/env python3
"""Reads exported glide traces (tools/glide-traces/README.md) and prints what is in them.

    python3 stats.py DIR_OR_FILE [DIR_OR_FILE ...]

`load()` is the part to import: it returns the boards and the swipes, paths decoded.
"""
import collections
import gzip
import itertools
import json
import pathlib
import sys

UNITS_PER_KEY = 64


def _files(paths):
    for path in map(pathlib.Path, paths):
        if path.is_dir():
            yield from sorted(path.glob("traces-*.jsonl.gz"))
        else:
            yield path


def load(paths):
    """Returns (boards, swipes).

    boards: {board number: {"layout": str, "keys": [[code, cx, cy, w, h], ...]}}, in key units.
    swipes: the swipe lines in id order, each with `x`, `y` decoded to key units (floats) and `ms`
    to milliseconds since the first point. A swipe that is in two files is taken once.
    """
    boards, swipes = {}, {}
    for file in _files(paths):
        opener = gzip.open if file.suffix == ".gz" else open
        with opener(file, "rt", encoding="utf-8") as lines:
            for line in lines:
                if not line.strip():
                    continue
                row = json.loads(line)
                if row.get("type") == "board":
                    boards[row["board"]] = {"layout": row["layout"], "keys": row["keys"]}
                elif row.get("type") == "swipe":
                    row["x"] = [v / UNITS_PER_KEY for v in itertools.accumulate(row["x"])]
                    row["y"] = [v / UNITS_PER_KEY for v in itertools.accumulate(row["y"])]
                    row["ms"] = list(itertools.accumulate(row["ms"]))
                    swipes[row["id"]] = row
    return boards, [swipes[i] for i in sorted(swipes)]


def intended(swipe):
    """The word the user meant, when the trace says so; else None."""
    if swipe.get("meant"):
        return swipe["meant"]
    return swipe["word"] if swipe["out"] == "kept" else None


def main(paths):
    boards, swipes = load(paths)
    if not swipes:
        print("no swipes found")
        return 1
    print(f"{len(swipes)} swipes, ids {swipes[0]['id']}–{swipes[-1]['id']}, {len(boards)} board(s)")
    by_lang = collections.Counter(s["lang"] for s in swipes)
    print("languages: " + ", ".join(f"{lang} {n}" for lang, n in by_lang.most_common()))

    print("\nwhat became of the word:")
    outcomes = collections.Counter(s["out"] for s in swipes)
    for out, n in outcomes.most_common():
        print(f"  {out:9s} {n:7d}  {100 * n / len(swipes):5.1f}%")

    labelled = [(s, intended(s)) for s in swipes]
    labelled = [(s, w) for s, w in labelled if w]
    fold = str.casefold
    top1 = sum(1 for s, w in labelled if s["cands"] and fold(s["cands"][0]["w"]) == fold(w))
    top3 = sum(1 for s, w in labelled if any(fold(c["w"]) == fold(w) for c in s["cands"][:3]))
    listed = sum(1 for s, w in labelled if any(fold(c["w"]) == fold(w) for c in s["cands"]))
    if labelled:
        n = len(labelled)
        print(f"\nof the {n} swipes whose intended word is known:")
        print(f"  first candidate   {100 * top1 / n:5.1f}%")
        print(f"  in the first 3    {100 * top3 / n:5.1f}%")
        print(f"  among candidates  {100 * listed / n:5.1f}%")

    confusions = collections.Counter(
        (fold(s["word"]), fold(s["meant"])) for s in swipes if s.get("meant") and fold(s["meant"]) != fold(s["word"])
    )
    if confusions:
        print("\ncommonest confusions (written → meant):")
        for (wrote, meant), n in confusions.most_common(20):
            print(f"  {n:5d}  {wrote} → {meant}")

    points = sorted(len(s["x"]) for s in swipes)
    durations = sorted(s["ms"][-1] for s in swipes if s["ms"])
    print(f"\npoints per swipe: median {points[len(points) // 2]}, most {points[-1]}")
    if durations:
        print(f"duration: median {durations[len(durations) // 2]} ms")
    return 0


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(2)
    sys.exit(main(sys.argv[1:]))
