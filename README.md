# Linux Sandbox Prototype v0.9

This repository stores the Android ARM64 Linux Sandbox prototype source archive.

The archive is split into numbered Base64 parts under `archive/` because GitHub's text-file API does not accept binary uploads. Join the parts in numeric order, decode the Base64 data, then extract the ZIP:

```sh
cat archive/linux-sandbox-prototype-v0.9.zip.b64.part-* | base64 -d > linux-sandbox-prototype-v0.9.zip
unzip linux-sandbox-prototype-v0.9.zip
```

Project status: source prototype only. No APK, compiler bundle, or verified phone build is included. The v0.9 build worker runs under the app UID and is not a security boundary. Review `README.md` inside the extracted project before use.
