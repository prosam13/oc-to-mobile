# Build scripts

Helper scripts for people building the app themselves. You do not need them to use the app — ready-made APKs are on the [Releases](https://github.com/prosam13-ui/opencode_android/releases/latest) page.

| Script | What it does |
|---|---|
| `build.py` | Builds the APK without Gradle: `aapt2`, `javac`, `d8`, `zipalign`, `apksigner`. Flags: `--release`, `--install`, `--with-runtime`, `--version-code`, `--version-name`. |
| `fetch_runtime.py` | Downloads the environment opencode runs in: Termux bootstrap, `proot` and libraries, and opencode itself. Output goes to `app/assets/runtime/arm64-v8a/`. Run once before the first `--with-runtime` build. |
| `fetch_assets.py` | Pulls the opencode web UI (`index.html` and `/_assets/*`) from a running server into a local folder, for inspecting markup and strings. |
| `fetch_webui.py` | Same, but from a dev server: collects the UI into `_work/webui/` to find the strings patched by the app. |
| `make_icons.py` | Generates launcher icons for every screen density from a source image. |

Full build:

```
python tools/fetch_runtime.py
python tools/build.py --release --with-runtime --version-code 59 --version-name 0.3.36
```

Requires Python 3.10+, JDK 17 and Android SDK with `build-tools 34` and `platform 34`.
