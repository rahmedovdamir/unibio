FROM python:3.12.16-slim-bookworm AS codegen
WORKDIR /backend/biometric-engine
COPY biometric-engine/codegen-requirements.lock ./
RUN pip install --no-cache-dir --require-hashes -r codegen-requirements.lock
COPY shared/src/main/proto/ /backend/shared/src/main/proto/
COPY biometric-engine/tools/generate_proto.py tools/generate_proto.py
COPY biometric-engine/src/ src/
RUN python tools/generate_proto.py

FROM python:3.12.16-slim-bookworm
ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PYTHONPATH=/app/src \
    OPENBLAS_NUM_THREADS=1 \
    OMP_NUM_THREADS=1 \
    ENGINE_MODEL_DIR=/app/models
WORKDIR /app
COPY biometric-engine/requirements.lock ./
RUN pip install --no-cache-dir --require-hashes -r requirements.lock \
    && groupadd --system --gid 10001 engine \
    && useradd --system --uid 10001 --gid engine --no-create-home engine
COPY --from=codegen --chown=10001:10001 /backend/biometric-engine/src/ src/
USER 10001:10001
EXPOSE 9092
HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=3 \
    CMD ["python", "-m", "unibio_engine.healthcheck"]
CMD ["python", "-m", "unibio_engine.server"]
