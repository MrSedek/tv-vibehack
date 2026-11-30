FROM python:3.12-alpine
WORKDIR /app
COPY server.py plugin.js index.html ./
EXPOSE 8765
USER nobody
CMD ["python3", "-u", "server.py"]
