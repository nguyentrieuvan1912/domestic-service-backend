FROM python:3.12-slim-bookworm AS models
WORKDIR /models
COPY model.sha256 .
RUN python - <<'PY'
from pathlib import Path
from urllib.request import urlretrieve

base = "https://huggingface.co/g-group-ai-lab/gipformer-68M-rnnt/resolve/318322b009200f8e77a3751fa64638e5cc85a7dc"
for line in Path("model.sha256").read_text().splitlines():
    name = line.split()[1]
    url = (
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
        if name == "silero_vad.onnx" else f"{base}/{name}"
    )
    urlretrieve(url, name)
PY
RUN sha256sum -c model.sha256

FROM python:3.12-slim-bookworm
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/*
RUN pip install --no-cache-dir sherpa-onnx==2.0.3 numpy==2.5.5
COPY --from=models /models /models
WORKDIR /app
COPY server.py .
USER 65534:65534
EXPOSE 8080
CMD ["python", "server.py"]
