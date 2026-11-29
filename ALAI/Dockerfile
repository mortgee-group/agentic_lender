FROM python:3.12-slim-bookworm
WORKDIR /opt/alai
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 HOME=/tmp OTEL_SDK_DISABLED=true CREWAI_DISABLE_TRACING=true
COPY requirements.txt ./
RUN python -m pip install --no-cache-dir -r requirements.txt && python -m pip check
COPY app/ ./app/
COPY ai/ ./ai/
COPY config.py model-release.json ./
COPY ml/model/daft_housing_model_knn.joblib ml/model/daft_housing_model_rf.joblib ./ml/model/
USER 10001:10001
EXPOSE 8080
CMD ["sh","-c","exec python -m uvicorn app.main:app --host 0.0.0.0 --port ${PORT:-8080}"]
