# 3.11 to match CI and the wheels cvxpy, osqp and qdldl publish; 3.15 has none yet, so pip tries to compile them and fails.
FROM python:3.15-slim
WORKDIR /srv
ENV PYTHONUNBUFFERED=1
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY app ./app
COPY scripts ./scripts
# Compile to bytecode at build time, so a fresh container doesn't spend its first start doing it.
RUN python -m compileall -q app scripts
EXPOSE 8000
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]
