FROM python:3.12.16-slim-trixie

WORKDIR /app

# For the Watch page, which plays shows in a browser
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg && rm -rf /var/lib/apt/lists/*

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY . .

EXPOSE 5110

CMD ["uvicorn", "main:from_env", "--factory", "--host", "0.0.0.0", "--port", "5110", "--no-access-log", "--timeout-keep-alive", "5", "--timeout-graceful-shutdown", "3"]
