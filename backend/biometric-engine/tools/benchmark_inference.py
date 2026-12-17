"""CPU benchmark of pinned YuNet and SFace on procedural tensors, not face/PAD evaluation."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import platform
import resource
import threading
import time

import cv2 as cv
import numpy as np

from unibio_engine.opencv_model import MANIFEST, OpenCvModel, verify_model_files


def percentiles(seconds):
    return {f"p{p}_ms": round(float(np.percentile(seconds, p) * 1000), 2) for p in (50, 95, 99)}


def sample(operation, count):
    durations, refusals, errors = [], 0, 0
    for _ in range(count):
        start = time.perf_counter()
        try:
            refusals += not operation()
        except (RuntimeError, ValueError, cv.error):
            errors += 1
        durations.append(time.perf_counter() - start)
    return durations, refusals, errors


def summarize(result, wall):
    durations, refusals, errors = result
    return {"samples": len(durations), "samples_per_second": round(len(durations) / wall, 2),
            "refusals": refusals, "errors": errors, **percentiles(durations)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--models", type=Path, default=Path("models"))
    parser.add_argument("--iterations", type=int, default=50)
    args = parser.parse_args()
    if not 5 <= args.iterations <= 500:
        parser.error("--iterations must be between 5 and 500")

    # Hashes/versions are pinned; there are no URL inputs, live images, or saved embeddings.
    paths = verify_model_files(args.models)
    model = OpenCvModel(args.models)
    cap = cv.FaceRecognizerSF.create(str(paths["recognizer"]), "",
                                    cv.dnn.DNN_BACKEND_OPENCV, cv.dnn.DNN_TARGET_CPU)
    rng = np.random.default_rng(8149)
    frame = rng.integers(30, 180, size=(320, 320, 3), dtype=np.uint8)
    crop = rng.integers(30, 180, size=(112, 112, 3), dtype=np.uint8)
    lock = threading.Lock()

    def detect():
        with lock:
            return model.extract(frame).quality_passed

    def feature():
        with lock:
            vector = cap.feature(crop).reshape(-1)
            return vector.size == MANIFEST["embedding_dimension"] and bool(np.isfinite(vector).all())

    for use in (detect, feature):
        sample(use, 5)

    def phase(use):
        begin = time.perf_counter()
        result = sample(use, args.iterations)
        return summarize(result, time.perf_counter() - begin)

    detector, recognizer = phase(detect), phase(feature)
    with ThreadPoolExecutor(max_workers=2) as pool:
        started = threading.Barrier(2)
        def run(use, count):
            started.wait(timeout=5)
            return sample(use, count)

        begin = time.perf_counter()
        batch = pool.submit(run, detect, args.iterations * 2)
        interactive = pool.submit(run, feature, args.iterations)
        batch_result, interactive_result = batch.result(), interactive.result()
        mixed = time.perf_counter() - begin

    raw_rss = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
    report = {
        "platform": f"{platform.system()} {platform.machine()}", "logical_cpu": os.cpu_count(),
        "opencv": cv.__version__, "opencv_threads": cv.getNumThreads(),
        "model_version": MANIFEST["model_version"], "source": MANIFEST["source"],
        "models": {entry["role"]: entry["sha256"] for entry in MANIFEST["artifacts"]},
        "rss_peak_mib": round(raw_rss / (1024 * 1024 if platform.system() == "Darwin" else 1024), 2),
        "yunet_negative_only": detector, "sface_feature_only": recognizer,
        "contended_detector_batch": summarize(batch_result, mixed),
        "contended_sface_interactive": summarize(interactive_result, mixed),
        "limitations": "procedural tensors only; shared lock, two threads, bounded submissions; no PAD, "
                       "recognition accuracy, network, DB, live enrollment or production performance claims",
    }
    print(json.dumps(report, indent=2))
    if (detector["errors"] or recognizer["errors"] or batch_result[2] or interactive_result[2]
            or detector["refusals"] != args.iterations or recognizer["refusals"] or interactive_result[1]):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
