FROM python:3.11-slim AS builder

ENV PIP_DISABLE_PIP_VERSION_CHECK=1 \
    PIP_NO_CACHE_DIR=1 \
    PATH="/opt/venv/bin:$PATH"

RUN apt-get update && apt-get install -y --no-install-recommends \
    build-essential \
    libopenjp2-7-dev \
    && rm -rf /var/lib/apt/lists/* \
    && python -m venv /opt/venv

WORKDIR /build
COPY requirements.txt .

RUN pip install setuptools wheel Cython==3.0.11 numpy==1.26.4 \
    && pip install --no-build-isolation -r requirements.txt

FROM python:3.11-slim AS runtime

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PATH="/opt/venv/bin:$PATH" \
    OMP_NUM_THREADS=2 \
    OPENBLAS_NUM_THREADS=2 \
    MKL_NUM_THREADS=2 \
    ORT_INTRA_OP_NUM_THREADS=2 \
    EKYC_MODEL_ROOT=/app/models \
    PORT=8090

RUN apt-get update && apt-get install -y --no-install-recommends \
    libopenjp2-7 \
    libgl1 \
    libglib2.0-0 \
    libgomp1 \
    && rm -rf /var/lib/apt/lists/*

COPY --from=builder /opt/venv /opt/venv

WORKDIR /app

# Pre-download buffalo_s (SCRFD 500M detector + w600k_mbf ArcFace 512-d) at image build time
# and remove unused landmark/genderage ONNX files to keep image and RAM footprint small.
RUN python -c "from insightface.app import FaceAnalysis; \
    app = FaceAnalysis(name='buffalo_s', root='/app/models', providers=['CPUExecutionProvider'], allowed_modules=['detection', 'recognition']); \
    app.prepare(ctx_id=-1, det_size=(640, 640)); \
    print('buffalo_s ready')" \
    && rm -f /app/models/models/buffalo_s/1k3d68.onnx \
             /app/models/models/buffalo_s/2d106det.onnx \
             /app/models/models/buffalo_s/genderage.onnx \
             /app/models/models/buffalo_s.zip

COPY app.py .

RUN useradd -r -u 10001 appuser && chown -R appuser:appuser /app
USER appuser

EXPOSE 8090

HEALTHCHECK --interval=30s --timeout=5s --start-period=25s --retries=3 \
    CMD python -c "import urllib.request; r = urllib.request.urlopen('http://127.0.0.1:8090/health', timeout=3); assert r.status == 200"

CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8090", "--workers", "1", "--no-access-log"]
