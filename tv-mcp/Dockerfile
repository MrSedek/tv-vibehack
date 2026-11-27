FROM python:3.12-slim
COPY --from=ghcr.io/astral-sh/uv:0.11.26 /uv /uvx /bin/
WORKDIR /app
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy UV_NO_CACHE=1 UV_PYTHON_DOWNLOADS=never \
    PATH="/app/.venv/bin:$PATH" PYTHONUNBUFFERED=1
# Dependencies first, so a code change does not reinstall them.
COPY pyproject.toml uv.lock ./
RUN uv sync --frozen --no-dev --no-install-project
COPY tvmcp ./tvmcp
RUN uv sync --frozen --no-dev
ENV STATE_DIR=/state
VOLUME /state
EXPOSE 8000
# The port the server listens on: PORT, blank or unset meaning 8000 (as in tvmcp/config.py).
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD ["python", "-c", "import os, urllib.request; port = os.environ.get('PORT', '').strip() or '8000'; urllib.request.urlopen(f'http://127.0.0.1:{port}/health', timeout=3)"]
CMD ["tvmcp", "serve"]
