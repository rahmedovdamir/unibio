import io
import struct
import zlib

import numpy as np
import pytest
from PIL import Image

from unibio_engine.pipeline import (
    MAX_FRAMES,
    MAX_IMAGE_BYTES,
    IncompatibleModel,
    InvalidInput,
    Pipeline,
    PresentationDecision,
)
from unibio_engine.synthetic import DIMENSION, MODEL_VERSION, PAD_MODEL_VERSION, SyntheticModel, fixture_png


@pytest.fixture
def pipeline():
    return Pipeline(SyntheticModel())


def test_extract_is_deterministic_normalized_and_does_not_replace_reference(pipeline):
    reference = pipeline.extract(fixture_png(3, 0), MODEL_VERSION)
    probe = pipeline.extract(fixture_png(3, 2), MODEL_VERSION)
    assert reference.quality_passed and reference.quality_score == 1
    assert reference.embedding.shape == (DIMENSION,)
    assert reference.embedding.dtype == np.float32
    assert np.linalg.norm(reference.embedding) == pytest.approx(1)
    np.testing.assert_array_equal(reference.embedding, probe.embedding)
    reference.embedding[:] = 0
    assert np.linalg.norm(pipeline.extract(fixture_png(3), MODEL_VERSION).embedding) == pytest.approx(1)


def test_well_formed_nonfixture_does_not_produce_a_template(pipeline):
    image = io.BytesIO()
    Image.new("RGB", (64, 64), "white").save(image, format="PNG")
    result = pipeline.extract(image.getvalue(), MODEL_VERSION)
    assert not result.quality_passed
    assert result.embedding.size == 0


@pytest.mark.parametrize("payload", [b"", b"not-an-image", b"x" * (MAX_IMAGE_BYTES + 1), fixture_png(0)[:50]])
def test_invalid_or_oversized_input_is_rejected(pipeline, payload):
    with pytest.raises(InvalidInput):
        pipeline.extract(payload, MODEL_VERSION)


def test_dimensions_are_rejected_before_pixel_decode(pipeline):
    signature = b"\x89PNG\r\n\x1a\n"
    header = struct.pack(">IIBBBBB", 100_000, 100_000, 8, 2, 0, 0, 0)

    def chunk(name, data):
        return struct.pack(">I", len(data)) + name + data + struct.pack(">I", zlib.crc32(name + data))

    bomb = signature + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(b"x")) + chunk(b"IEND", b"")
    with pytest.raises(InvalidInput):
        pipeline.extract(bomb, MODEL_VERSION)


@pytest.mark.parametrize("mode", ["RGBA", "L"])
def test_unsupported_image_mode_is_rejected(pipeline, mode):
    image = io.BytesIO()
    Image.new(mode, (64, 64)).save(image, format="PNG")
    with pytest.raises(InvalidInput):
        pipeline.extract(image.getvalue(), MODEL_VERSION)


def test_reencoded_png_matches_pixels_without_trusting_png_metadata(pipeline):
    image = Image.open(io.BytesIO(fixture_png(2)))
    output = io.BytesIO()
    image.save(output, format="PNG", compress_level=0)
    assert pipeline.extract(output.getvalue(), MODEL_VERSION).quality_passed


def test_synthetic_sequence_passes_and_static_or_mixed_sequence_fails(pipeline):
    frames = [fixture_png(2, phase) for phase in range(3)]
    assert (
        pipeline.evaluate_presentation(frames, "server-challenge", PAD_MODEL_VERSION)
        == PresentationDecision.PASS
    )
    assert (
        pipeline.evaluate_presentation([frames[0]] * 3, "challenge", PAD_MODEL_VERSION)
        == PresentationDecision.FAIL
    )
    frames[2] = fixture_png(3, 2)
    assert pipeline.evaluate_presentation(frames, "challenge", PAD_MODEL_VERSION) == PresentationDecision.FAIL


def test_unknown_frames_are_inconclusive(pipeline):
    image = io.BytesIO()
    Image.new("RGB", (64, 64)).save(image, format="PNG")
    frames = [image.getvalue()] * 3
    assert (
        pipeline.evaluate_presentation(frames, "challenge", PAD_MODEL_VERSION)
        == PresentationDecision.INCONCLUSIVE
    )


@pytest.mark.parametrize(
    "frames,context",
    [
        ([], "challenge"),
        ([fixture_png(0)] * (MAX_FRAMES + 1), "challenge"),
        ([fixture_png(0)], ""),
        ([fixture_png(0)], "я" * 129),
    ],
)
def test_capture_requires_bounded_frames_and_context(pipeline, frames, context):
    with pytest.raises(InvalidInput):
        pipeline.evaluate_presentation(frames, context, PAD_MODEL_VERSION)


def test_cosine_similarity_is_computed_without_a_business_threshold(pipeline):
    a = pipeline.extract(fixture_png(0), MODEL_VERSION).embedding
    b = pipeline.extract(fixture_png(1), MODEL_VERSION).embedding
    assert pipeline.compare(a * 2, a * 5, MODEL_VERSION, MODEL_VERSION) == pytest.approx(1)
    assert pipeline.compare(a, -a, MODEL_VERSION, MODEL_VERSION) == pytest.approx(-1)
    assert pipeline.compare(a, b, MODEL_VERSION, MODEL_VERSION) == pytest.approx(
        float(np.dot(a, b)), abs=1e-6
    )


@pytest.mark.parametrize(
    "bad",
    [[0.0] * DIMENSION, [1.0] * (DIMENSION - 1), [float("nan")] * DIMENSION, [float("inf")] * DIMENSION],
)
def test_invalid_embeddings_are_rejected(pipeline, bad):
    with pytest.raises(InvalidInput):
        pipeline.compare(bad, [1.0] * DIMENSION, MODEL_VERSION, MODEL_VERSION)


def test_each_embedding_and_pad_model_version_is_checked(pipeline):
    with pytest.raises(IncompatibleModel):
        pipeline.extract(fixture_png(0), "unknown-version")
    for versions in [("older", MODEL_VERSION), (MODEL_VERSION, "newer")]:
        with pytest.raises(IncompatibleModel):
            pipeline.compare([1.0] * DIMENSION, [1.0] * DIMENSION, *versions)
    with pytest.raises(IncompatibleModel):
        pipeline.evaluate_presentation([fixture_png(0)], "challenge", "unknown-pad")


def test_jpeg_exif_orientation_is_applied_before_inference():
    image = Image.new("RGB", (80, 64))
    exif = Image.Exif()
    exif[274] = 6
    payload = io.BytesIO()
    image.save(payload, format="JPEG", exif=exif)
    assert Pipeline.decode(payload.getvalue()).shape == (80, 64, 3)
