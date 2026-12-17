import csv
import importlib.util
import sys
from fractions import Fraction
from pathlib import Path

import pytest

tool = Path(__file__).resolve().parents[1] / "tools" / "evaluate_scores.py"
spec = importlib.util.spec_from_file_location("evaluate_scores", tool)
evaluator = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = evaluator
spec.loader.exec_module(evaluator)


def input_csv(tmp_path, shared=False):
    path = tmp_path / "synthetic.csv"
    with path.open("w", newline="", encoding="utf-8") as stream:
        writer = csv.writer(stream)
        writer.writerow(evaluator.FIELDS)
        for split, prefix in (("calibration", "cal"), ("evaluation", "test")):
            writer.writerow((split, "face", "genuine", f"{prefix}_1", prefix + "_a", "", 0.4))
            writer.writerow((split, "face", "impostor", f"{prefix}_2", f"{prefix}_a;{prefix}_b", "", 0.4))
            writer.writerow((split, "pad", "bona_fide", f"{prefix}_3", "cal_a" if shared else prefix + "_a", "", ""))
            writer.writerow((split, "pad", "attack", f"{prefix}_4", prefix + "_a", "fixture_a",
                             0.9 if prefix == "test" else 0.2))
    return path


def test_threshold_does_not_adjust_to_evaluation_and_ties_fail_closed(tmp_path):
    result = evaluator.evaluate(evaluator.load(input_csv(tmp_path)), Fraction(0), Fraction(0))
    assert result["thresholds"]["face"] > 0.4
    assert result["thresholds"]["pad"] < 0.9
    assert result["evaluation"]["FMR"]["rate"] == 0
    assert result["evaluation"]["FNMR"]["rate"] == 1
    assert result["evaluation"]["BPCER"]["no_response"] == 1
    assert result["evaluation"]["APCER_by_species"]["fixture_a"]["rate"] == 1


def test_overlapping_subjects_fail_closed(tmp_path):
    with pytest.raises(ValueError, match="same subject"):
        evaluator.load(input_csv(tmp_path, shared=True))
