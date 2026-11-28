FROM ghcr.io/astral-sh/uv:0.11.25 AS uv
FROM python:3.13-slim-bookworm

COPY --from=uv /uv /usr/local/bin/uv
RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates fonts-liberation libasound2 libdbus-glib-1-2 libegl1 \
    libgbm1 libgtk-3-0 libnss3 libx11-xcb1 libxt6 xvfb xauth \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
ENV UV_SYSTEM_CERTS=true UV_HTTP_RETRIES=5 UV_CONCURRENT_DOWNLOADS=1 UV_LINK_MODE=copy
COPY tools/projuris/pyproject.toml tools/projuris/uv.lock ./
ARG PROJURIS_PYPI_INDEX=https://pypi.org/simple
RUN --mount=type=cache,target=/root/.cache/uv \
    uv export --locked --no-dev --no-emit-project -o /tmp/projuris-requirements.txt \
    && uv venv .venv \
    && uv pip sync --require-hashes --index-url "$PROJURIS_PYPI_INDEX" /tmp/projuris-requirements.txt \
    && .venv/bin/invisible-playwright fetch
COPY tools/projuris/session.py tools/projuris/summary_filters.py tools/projuris/probe.py ./

ENV PROJURIS_HEADLESS=true PROJURIS_PROFILE_DIR=/data/firefox-profile
ENTRYPOINT ["/app/.venv/bin/python"]
CMD ["session.py"]
