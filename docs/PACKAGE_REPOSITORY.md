# DangoLabs package repository format, version 1

## Files

A repository is served over HTTPS (HTTP is supported for local development) or `file://`:

```text
repository/
  index.json
  index.json.sig
  repository.pub
  packages/
    name-version.tar
```

`index.json.sig` is a raw 64-byte Ed25519 signature over the exact bytes of `index.json`. `repository.pub` is base64-encoded 32-byte public key material. Clients never trust a key downloaded from the same repository without configuration: the key is pinned in `$HOME/.dango/repositories.json`.

## Index

```json
{
  "format": 1,
  "repository": "example",
  "packages": [
    {
      "name": "git",
      "version": "2.47.1",
      "description": "Git for Android bionic",
      "dependencies": { "openssl": "^3.0" },
      "url": "packages/git-2.47.1.tar",
      "sha256": "64 lowercase hexadecimal characters",
      "size": 123456
    }
  ]
}
```

`repository` must equal the configured repository name. `format` must be `1`. Versions and constraints use semver. Names contain ASCII alphanumerics, `-`, `_`, or `+`. Relative URLs resolve against the index URL; absolute HTTP(S)/file URLs are accepted. Each SHA-256 digest is checked after download and before extraction.

## Archives

Archives are uncompressed tar files rooted at `$PREFIX`. They may contain directories and regular files only. Absolute paths, `..`, links, and manager-owned `.dango` paths are rejected. File modes are preserved. Packages should put commands in `bin`, libraries in `lib`, and private helpers in `libexec`.

Native executables must target the device ABI and Android bionic at API 26 or later. A glibc executable is not made compatible by this packaging format.

## Client state and transactions

State is in `$PREFIX/.dango/installed.json`; concurrent operations use `$PREFIX/.dango/lock`. Downloads and transaction work are under the configured cache and `$PREFIX/.dango/transactions`.

Install resolves the dependency graph with constraint propagation and backtracking, then revalidates the final installed-plus-selected graph under the prefix lock. Missing/incompatible dependencies and selected downgrades are rejected; upgrade roots are constrained to their installed version or newer. It stages all files, rejects unmanaged/conflicting files, backs up replaced and removed files, commits on one filesystem, then atomically replaces installed metadata. Failures restore backups and remove newly committed files. Removal uses the same backup/rollback rule and rejects packages required by an installed dependent.

HTTP resume sends `Range: bytes=N-` for an existing partial download. The client appends only to a `206 Partial Content` response; a `200` response restarts the partial file. A complete `.part` file is verified and promoted without a `bytes=size-` request; a corrupt complete part is discarded and restarted. Signature or checksum failure never installs package files.

Generate and test the working example with `./packages/example-repo/build.sh`; see `packages/example-repo/README.md` for CLI configuration.
