#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
cd "$ROOT"
cargo run -p dango-package --bin dango-repo -- \
  --input packages/example-repo \
  --key packages/example-repo/example-signing.key \
  --output packages/example-repo/dist
printf 'Add this repository configuration, replacing /absolute/path:\n'
printf '[{"name":"dango-example","url":"file:///absolute/path/packages/example-repo/dist","public_key":"%s"}]\n' "$(cat packages/example-repo/dist/repository.pub)"
