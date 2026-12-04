# Example signed repository

Run `./packages/example-repo/build.sh`. It creates deterministic uncompressed tar archives, `index.json`, an Ed25519 signature, and the corresponding public key. The checked-in private key is intentionally public example material; never use it for a real repository.

Repository layout:

- `index.json`: UTF-8 JSON with `format: 1`, `repository`, and `packages`. Each package has `name`, semver `version`, `description`, a map of dependency names to semver constraints, archive `url`, lowercase SHA-256 `sha256`, and byte `size`.
- `index.json.sig`: raw 64-byte Ed25519 signature over the exact bytes of `index.json`.
- `repository.pub`: base64-encoded 32-byte Ed25519 public key.
- `packages/*.tar`: regular files rooted at `$PREFIX`; no absolute paths, traversal, links, or manager-owned `.dango` paths.

Clients configure `name`, `url`, and base64 `public_key` in `$HOME/.dango/repositories.json`. HTTPS and local `file://` repositories are supported. The signature authenticates the index; SHA-256 authenticates each archive. HTTP resumable downloads use `Range` and require a `206 Partial Content` response before appending.
