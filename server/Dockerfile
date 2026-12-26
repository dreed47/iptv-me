FROM python:3.12-slim

WORKDIR /app

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY . .

EXPOSE 5110

CMD ["uvicorn", "main:from_env", "--factory", "--host", "0.0.0.0", "--port", "5110", "--no-access-log", "--timeout-keep-alive", "5"]
