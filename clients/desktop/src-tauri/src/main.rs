#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::sync::atomic::{AtomicU64, Ordering};
use tauri::{WebviewUrl, WebviewWindow, WebviewWindowBuilder};

static WINDOW_SEQUENCE: AtomicU64 = AtomicU64::new(1);

fn server_url(input: &str) -> Result<url::Url, String> {
    let mut url = url::Url::parse(input.trim()).map_err(|_| "Enter a valid server URL".to_string())?;
    if !matches!(url.scheme(), "http" | "https") || url.host_str().is_none() {
        return Err("Only HTTP and HTTPS servers are supported".into());
    }
    if !url.username().is_empty() || url.password().is_some() || url.query().is_some() {
        return Err("Do not include credentials or query parameters in the server URL".into());
    }
    // This release serves the management API and web workbench from the origin root.
    if url.path() != "/" && !url.path().is_empty() {
        return Err("Enter the server origin, without a subdirectory".into());
    }
    url.set_path("/");
    url.set_fragment(Some("live"));
    Ok(url)
}

#[tauri::command]
async fn open_server(window: WebviewWindow, app: tauri::AppHandle, server: String) -> Result<(), String> {
    // Defense in depth: the capability is local-main-only and the command also checks its caller.
    let caller = window.url().map_err(|_| "Cannot validate the launcher".to_string())?;
    let local = caller.scheme() == "tauri" || caller.host_str() == Some("tauri.localhost");
    if window.label() != "main" || !local {
        return Err("This action is only available in the local launcher".into());
    }
    let url = server_url(&server)?;
    let origin = url.origin();
    let title = format!("EX Vision · {}", url.host_str().unwrap_or("Server"));
    let sequence = WINDOW_SEQUENCE.fetch_add(1, Ordering::Relaxed);
    // No capability grants apply to monitor-* or to any remote origin.
    WebviewWindowBuilder::new(&app, format!("monitor-{sequence}"), WebviewUrl::External(url))
        .title(title)
        .inner_size(1440.0, 900.0)
        .min_inner_size(880.0, 560.0)
        .resizable(true)
        .on_navigation(move |target| target.origin() == origin)
        .build()
        .map_err(|error| format!("Unable to open the monitoring window: {error}"))?;
    Ok(())
}

fn main() {
    tauri::Builder::default()
        .invoke_handler(tauri::generate_handler![open_server])
        .run(tauri::generate_context!())
        .expect("error while running EX Vision desktop");
}

#[cfg(test)]
mod tests {
    use super::server_url;

    #[test]
    fn only_clean_http_origins_are_accepted() {
        assert_eq!(server_url("https://nvr.example:8443").unwrap().as_str(), "https://nvr.example:8443/#live");
        assert!(server_url("http://192.168.1.5:8088/").is_ok());
        for unsafe_url in ["file:///etc/passwd", "javascript:alert(1)", "https://user:pass@nvr.example/", "https://nvr.example/?token=secret", "https://nvr.example/subdir"] {
            assert!(server_url(unsafe_url).is_err(), "accepted {unsafe_url}");
        }
    }
}
