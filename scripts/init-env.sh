#!/usr/bin/env bash
# Creates .env with random secrets. Never overwrites an existing file.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -e .env ]]; then echo ".env already exists, leaving it alone"; exit 0; fi
umask 077
secret() { openssl rand -hex 32; }
sed -e "s/^POSTGRES_PASSWORD=.*/POSTGRES_PASSWORD=$(secret)/" \
    -e "s/^REDIS_PASSWORD=.*/REDIS_PASSWORD=$(secret)/" \
    -e "s/^JWT_SECRET=.*/JWT_SECRET=$(secret)/" \
    -e "s/^GRAFANA_PASSWORD=.*/GRAFANA_PASSWORD=$(secret)/" .env.example > .env
echo "Created .env"
