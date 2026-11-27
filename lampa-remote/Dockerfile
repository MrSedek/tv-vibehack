FROM python:3.12-alpine
WORKDIR /app
COPY server.py ./
COPY web ./web
EXPOSE 8765
USER nobody
CMD ["python3", "-u", "server.py"]
