#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
export EPROVER_HOME="${EPROVER_HOME:-$HOME/risk-spectra/eprover}"
exec "$HOME/risk-spectra/.venv/bin/python" -m risk
