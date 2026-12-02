#!/usr/bin/env bash
# First-time setup for the Linux side of Mobile Remote, from a copy of this repo.
# (Without the repo: curl -fsSL https://maxt-apps.vercel.app/mobile-remote/install.sh | bash)
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
exec "$here/mobileremote" setup
