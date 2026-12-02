# EX Vision Desktop

The Tauri 2 launcher opens the self-hosted web workbench in an independent desktop window. Enter the **gateway origin**, for example `http://192.168.1.10:8090`. Open the same server again for a second display. Recent server origins are stored locally; camera credentials are never stored by the launcher.

## Build

Install the Tauri 2 prerequisites for the target operating system, Rust stable and Node 22.12+. Then run:

```sh
npm ci
npm run build
```

Installers are created under `src-tauri/target/release/bundle`. Windows x64, macOS Apple Silicon and Linux x64 builds have passed; download links and exact CI evidence are in [the verification record](../../docs/VERIFICATION.md). The checked-in `Cargo.lock` preserves the successful native build's dependency resolution. Unsigned Windows/macOS bundles may require platform trust handling; no signing identities are embedded in this project.

## Security and current boundaries

- Only the packaged local `main` window is granted the `open_server` command. A second Rust-side check validates the calling window and app origin.
- All `monitor-*` windows load remote web content without native command capabilities. They cannot read local files or execute commands through Tauri.
- Server navigation stays on the server's origin. Desktop playback uses the system webview, so available codecs differ by operating system. H.264 is the initial interoperability target.
- The launcher does not run a media server locally. Install the server/gateway stack separately.
- Native title bars are retained for reliable resizing, window management and accessibility. Custom EX title bars and tab detachment are outside M0–M5.
- Source is buildable through the desktop matrix; actual installer and hardware-decoder validation are tracked in the repository verification report.

References: [Tauri prerequisites](https://v2.tauri.app/start/prerequisites/), [capabilities](https://v2.tauri.app/security/capabilities/).
