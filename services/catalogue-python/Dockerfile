# catalogue-python: FastAPI on Python 3.12, run as a non-root user.
FROM python:3.12-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY app ./app
RUN useradd --system --no-create-home --shell /usr/sbin/nologin app
USER app
EXPOSE 8000
# Exec form: uvicorn receives Docker's stop signal and finishes requests in progress (checklist C-09).
# --host 0.0.0.0: reachable from the orchestrator and gateway (checklist C-04).
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000", "--timeout-graceful-shutdown", "10"]
