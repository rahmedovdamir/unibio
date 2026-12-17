"""Офлайн-калибровка и оценка по таблице scores; изображения и векторы не читаются."""

import argparse
import csv
import hashlib
import io
import json
import math
import re
from collections import defaultdict
from dataclasses import dataclass
from fractions import Fraction
from pathlib import Path

FIELDS = ["split", "task", "label", "sample_id", "subject_ids", "species", "score"]
SAFE_ID = re.compile(r"[A-Za-z0-9_-]{1,80}")
CLASSES = {"face": {"genuine", "impostor"}, "pad": {"bona_fide", "attack"}}


@dataclass(frozen=True)
class Sample:
    task: str
    label: str
    species: str
    score: float | None


def load(path):
    with Path(path).open(encoding="utf-8", newline="") as stream:
        return read_scores(stream)


def read_scores(stream):
    splits = {"calibration": [], "evaluation": []}
    subjects = {name: set() for name in splits}
    samples = set()
    reader = csv.DictReader(stream)
    if reader.fieldnames != FIELDS:
        raise ValueError("Unexpected columns")
    for raw in reader:
        if None in raw or any(value is None for value in raw.values()):
            raise ValueError("Malformed row")
        split, task, label, sample_id, identity_keys, species, text = (raw[name] for name in FIELDS)
        ids = identity_keys.split(";")
        expected = 2 if label == "impostor" else 1
        if (split not in splits or label not in CLASSES.get(task, set())
                or not SAFE_ID.fullmatch(sample_id) or sample_id in samples
                or len(ids) != expected or len(set(ids)) != expected
                or any(not SAFE_ID.fullmatch(key) for key in ids)
                or (not SAFE_ID.fullmatch(species) if label == "attack" else bool(species))):
            raise ValueError("Malformed or duplicate sample")
        samples.add(sample_id)
        if len(samples) > 1_000_000:
            raise ValueError("Dataset exceeds one million samples")
        subjects[split].update(ids)
        score = float(text) if text else None
        if score is not None and (not math.isfinite(score) or not -1 <= score <= 1):
            raise ValueError("Score must be finite and in [-1, 1]")
        splits[split].append(Sample(task, label, species, score))
    if subjects["calibration"] & subjects["evaluation"]:
        raise ValueError("Calibration and evaluation include the same subject")
    return splits


def buckets(rows, task, label):
    groups = defaultdict(list)
    for row in rows:
        if row.task == task and row.label == label:
            groups[row.species].append(row.score)
    if not groups:
        raise ValueError("Missing task or class")
    return groups


def calibrate(groups, target):
    limits = []
    for group in groups:
        scored = sorted((value for value in group if value is not None), reverse=True)
        allowed = int(target * len(group))
        if not scored:
            raise ValueError("Calibration group has no scores")
        if allowed < len(scored):
            # Перепрыгиваем все случаи, совпавшие ровно на пороге.
            limits.append(math.nextafter(scored[allowed], math.inf))
    return max(limits, default=-1.0)


def counts(group, threshold, accepted_expected):
    accepted = sum(value is not None and value >= threshold for value in group)
    errors = len(group) - accepted if accepted_expected else accepted
    return {"errors": errors, "samples": len(group), "rate": errors / len(group),
            "no_response": sum(value is None for value in group)}


def evaluate(splits, face_fmr, pad_apcer):
    if not 0 <= face_fmr < 1 or not 0 <= pad_apcer < 1:
        raise ValueError("Calibration rate must be in [0, 1)")
    calibration, evaluation = splits["calibration"], splits["evaluation"]
    face_threshold = calibrate(buckets(calibration, "face", "impostor").values(), face_fmr)
    buckets(calibration, "face", "genuine")
    pad_threshold = calibrate(buckets(calibration, "pad", "attack").values(), pad_apcer)
    buckets(calibration, "pad", "bona_fide")
    face_negative = buckets(evaluation, "face", "impostor")[""]
    face_positive = buckets(evaluation, "face", "genuine")[""]
    pad_positive = buckets(evaluation, "pad", "bona_fide")[""]
    return {
        "thresholds": {"face": face_threshold, "pad": pad_threshold},
        "evaluation": {
            "FMR": counts(face_negative, face_threshold, False),
            "FNMR": counts(face_positive, face_threshold, True),
            "BPCER": counts(pad_positive, pad_threshold, True),
            "APCER_by_species": {
                species: counts(scores, pad_threshold, False)
                for species, scores in sorted(buckets(evaluation, "pad", "attack").items())
            },
        },
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scores", type=Path)
    parser.add_argument("--face-fmr", required=True, type=Fraction)
    parser.add_argument("--pad-apcer", required=True, type=Fraction)
    parser.add_argument("--model-version", required=True)
    parser.add_argument("--pad-version", required=True)
    parser.add_argument("--data-purpose", required=True, choices=["synthetic", "approved-evaluation"])
    args = parser.parse_args()
    try:
        # Хеш и метрики относятся к одним и тем же считанным байтам.
        if any(not re.fullmatch(r"[A-Za-z0-9_.-]{1,80}", value) for value in (args.model_version, args.pad_version)):
            raise ValueError("Unexpected model label")
        limit = 128 * 1024 * 1024
        with args.scores.open("rb") as stream:
            data = stream.read(limit + 1)
        if len(data) > limit:
            raise ValueError("CSV exceeds size limit")
        digest = hashlib.sha256(data).hexdigest()
        result = evaluate(read_scores(io.StringIO(data.decode("utf-8"))), args.face_fmr, args.pad_apcer)
    except (OSError, ValueError, csv.Error):
        parser.exit(2, "Оценка отклонена: проверьте CSV, непересечение датасетов и полноту классов.\n")
    result.update(scores_sha256=digest, model_version=args.model_version, pad_version=args.pad_version,
                  purpose=args.data_purpose, real_contour_approved=False)
    print(json.dumps(result, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
