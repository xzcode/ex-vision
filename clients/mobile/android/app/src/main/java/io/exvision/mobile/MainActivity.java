package io.exvision.mobile;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public final class MainActivity extends Activity {
    private SharedPreferences preferences;
    private final List<Profile> profiles = new ArrayList<>();
    private LinearLayout root;
    private WebView web;
    private ServerOrigin activeOrigin;
    private Profile activeProfile, resumeProfile;
    private PermissionRequest pendingPermission;
    private TextView connectionStatus;
    private boolean foreground;
    private final ExecutorService downloads = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>());
    private final AtomicReference<HttpURLConnection> downloadConnection = new AtomicReference<>();
    private Future<?> activeDownload;
    private int background, foregroundColor;
    private record Profile(String name, String origin, boolean allowHttp) { }

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = getSharedPreferences("vision-launcher", MODE_PRIVATE);
        loadProfiles(); cleanOldDownloads(); showHome();
    }
    private String tr(String en, String zh) {
        String lang = preferences.getString("language", "system");
        return ("zh-CN".equals(lang) || ("system".equals(lang) && Locale.getDefault().getLanguage().equals("zh"))) ? zh : en;
    }
    private void palette() {
        String theme = preferences.getString("theme", "system");
        boolean dark = theme.equals("black") || theme.equals("grey") || (theme.equals("system") && (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
        background = Color.parseColor(dark ? (theme.equals("grey") ? "#30343A" : "#101215") : (theme.equals("soft-white") ? "#F3F1EB" : "#FFFFFF"));
        foregroundColor = dark ? Color.WHITE : Color.parseColor("#17212A");
    }
    private int dp(int n) { return Math.round(getResources().getDisplayMetrics().density * n); }
    private void newRoot() {
        palette(); root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(background);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(dp(16) + insets.getSystemWindowInsetLeft(), dp(12) + insets.getSystemWindowInsetTop(), dp(16) + insets.getSystemWindowInsetRight(), dp(12) + insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(root); root.requestApplyInsets();
    }
    private TextView label(String value, int size) {
        TextView text = new TextView(this); text.setText(value); text.setTextColor(foregroundColor); text.setTextSize(size); text.setPadding(0, dp(8), 0, dp(8)); return text;
    }
    private Button button(String title, Runnable action) {
        Button button = new Button(this); button.setText(title); button.setAllCaps(false); button.setOnClickListener(view -> action.run()); return button;
    }
    private void showHome() {
        closeWeb(); newRoot();
        root.addView(label("EX VISION", 26)); root.addView(label(tr("Your private monitoring workspace", "你的私有监控工作台"), 16));
        ScrollView scroll = new ScrollView(this); LinearLayout content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content); root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        content.addView(label(tr("Servers", "服务器"), 20));
        if (profiles.isEmpty()) content.addView(label(tr("Add the gateway address of your EX Vision server. Sign in inside the workbench.", "添加 EX Vision 网关地址，进入工作台后登录。"), 15));
        for (Profile profile : profiles) {
            LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER_VERTICAL);
            Button open = button(profile.name + "\n" + profile.origin, () -> open(profile)); row.addView(open, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(button(tr("Edit", "编辑"), () -> editProfile(profile)));
            row.addView(button("×", () -> new AlertDialog.Builder(this).setMessage(tr("Remove this server profile?", "删除这个服务器配置？")).setPositiveButton(tr("Remove", "删除"), (dialog, which) -> { profiles.remove(profile); saveProfiles(); showHome(); }).setNegativeButton(tr("Cancel", "取消"), null).show()));
            content.addView(row);
        }
        content.addView(button(tr("Add server", "添加服务器"), () -> editProfile(null)));
        content.addView(label(tr("Appearance & language", "外观与语言"), 20));
        addPreference(content, "theme", new String[]{"system", "black", "grey", "white", "soft-white"}, new String[]{tr("System theme", "跟随系统主题"), tr("Black", "纯黑"), tr("Grey", "灰色"), tr("White", "白色"), tr("Soft white", "柔和白")});
        addPreference(content, "language", new String[]{"system", "en", "zh-CN"}, new String[]{tr("System language", "跟随系统语言"), "English", "简体中文"});
        content.addView(button(tr("Clear saved sign-ins and web data", "清除登录状态与网页数据"), () -> new AlertDialog.Builder(this).setMessage(tr("This signs this device out of every saved server. Server profiles remain.", "此操作会清除此设备上所有服务器的登录状态，保留服务器地址。" )).setPositiveButton(tr("Clear", "清除"), (dialog, which) -> {
            CookieManager.getInstance().removeAllCookies(done -> CookieManager.getInstance().flush()); WebStorage.getInstance().deleteAllData();
            File[] exports = new File(getCacheDir(), "exports").listFiles(); if (exports != null) for (File file : exports) file.delete();
        }).setNegativeButton(tr("Cancel", "取消"), null).show()));
        content.addView(label(tr("Connect over your LAN, VPN or HTTPS gateway. The app does not create a remote tunnel. Microphone access requires a trusted HTTPS connection.", "通过局域网、VPN 或 HTTPS 网关连接。本应用不会创建远程隧道。对讲麦克风需要可信 HTTPS 连接。"), 13));
    }
    private void addPreference(LinearLayout target, String key, String[] values, String[] names) {
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names) {
            @Override public View getView(int position, View convert, ViewGroup parent) { TextView text = (TextView) super.getView(position, convert, parent); text.setTextColor(foregroundColor); text.setPadding(dp(4), dp(14), dp(4), dp(14)); return text; }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); spinner.setAdapter(adapter);
        String selected = preferences.getString(key, "system");
        for (int i = 0; i < values.length; i++) if (values[i].equals(selected)) spinner.setSelection(i);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onNothingSelected(AdapterView<?> parent) { }
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!preferences.getString(key, "system").equals(values[position])) { preferences.edit().putString(key, values[position]).apply(); showHome(); }
            }
        }); target.addView(spinner);
    }
    private void editProfile(Profile existing) {
        LinearLayout fields = new LinearLayout(this); fields.setOrientation(LinearLayout.VERTICAL); fields.setPadding(dp(20), 0, dp(20), 0);
        EditText name = new EditText(this); name.setHint(tr("Server name", "服务器名称")); name.setSingleLine(true); name.setText(existing == null ? "" : existing.name); fields.addView(name);
        EditText address = new EditText(this); address.setHint("https://nvr.example:8443"); address.setSingleLine(true); address.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI); address.setText(existing == null ? "" : existing.origin); fields.addView(address);
        CheckBox allow = new CheckBox(this); allow.setText(tr("Allow unencrypted HTTP for this local IP address", "允许此局域网 IP 地址使用未加密 HTTP")); allow.setChecked(existing != null && existing.allowHttp); fields.addView(allow);
        TextView note = new TextView(this); note.setText(tr("HTTP exposes sign-in and video traffic to the local network. Use HTTPS for microphone access. Do not put passwords in this address.", "HTTP 会将登录和视频流量暴露给本地网络。麦克风需要 HTTPS。请勿在地址中包含密码。")); fields.addView(note);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(tr("Server profile", "服务器配置")).setView(fields).setPositiveButton(tr("Save", "保存"), null).setNegativeButton(tr("Cancel", "取消"), null).create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                ServerOrigin origin = ServerOrigin.parse(address.getText().toString(), allow.isChecked());
                String title = name.getText().toString().trim(); if (title.isEmpty()) title = origin.host;
                if (title.length() > 80) throw new IllegalArgumentException(tr("Name is too long", "名称过长"));
                if (existing != null) profiles.remove(existing); profiles.removeIf(item -> item.origin.equals(origin.origin));
                profiles.add(new Profile(title, origin.origin, allow.isChecked())); saveProfiles(); dialog.dismiss(); showHome();
            } catch (IllegalArgumentException error) { address.setError(tr("Use an HTTPS origin, or explicitly allow HTTP with a private IP. No path, query, fragment or password.", "请输入 HTTPS 源地址，或勾选 HTTP 并使用私有 IP。不可包含路径、查询参数、片段或密码。")); }
        })); dialog.show();
    }
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private void open(Profile profile) {
        closeWeb();
        try { activeOrigin = ServerOrigin.parse(profile.origin, profile.allowHttp); } catch (IllegalArgumentException e) { showHome(); return; }
        activeProfile = profile; newRoot();
        LinearLayout bar = new LinearLayout(this); bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(button(tr("Servers", "服务器"), this::showHome)); TextView title = label(profile.name, 16); bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(button(tr("Reload", "重新加载"), () -> { if (web != null) web.reload(); })); root.addView(bar);
        connectionStatus = label(profile.allowHttp && activeOrigin.scheme.equals("http") ? tr("Local HTTP · microphone unavailable", "本地 HTTP · 麦克风不可用") : tr("Connecting…", "连接中…"), 12); root.addView(connectionStatus);
        WebView view = new WebView(this); web = view; view.setBackgroundColor(background);
        WebSettings settings = view.getSettings(); settings.setJavaScriptEnabled(true); settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false); settings.setAllowContentAccess(false); settings.setAllowFileAccessFromFileURLs(false); settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW); settings.setSafeBrowsingEnabled(true); settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setSupportMultipleWindows(false); settings.setJavaScriptCanOpenWindowsAutomatically(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false);
        final ServerOrigin allowed = activeOrigin;
        ServiceWorkerController worker = ServiceWorkerController.getInstance();
        worker.getServiceWorkerWebSettings().setAllowFileAccess(false);
        worker.getServiceWorkerWebSettings().setAllowContentAccess(false);
        worker.getServiceWorkerWebSettings().setBlockNetworkLoads(false);
        worker.setServiceWorkerClient(new ServiceWorkerClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebResourceRequest request) {
                return allowed.matches(request.getUrl().toString()) ? null : blockedResource();
            }
        });
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView source, WebResourceRequest request) {
                if (allowed.matches(request.getUrl().toString())) return false;
                if (request.isForMainFrame() && request.hasGesture() && (request.getUrl().getScheme().equals("https") || request.getUrl().getScheme().equals("http"))) {
                    new AlertDialog.Builder(MainActivity.this).setMessage(tr("Open this external link in your browser?", "在浏览器打开此外部链接？")).setPositiveButton(tr("Open", "打开"), (dialog, which) -> {
                        try { startActivity(new Intent(Intent.ACTION_VIEW, request.getUrl())); } catch (Exception ignored) { }
                    }).setNegativeButton(tr("Cancel", "取消"), null).show();
                }
                return true;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView source, WebResourceRequest request) {
                if (allowed.matches(request.getUrl().toString())) return null;
                return blockedResource();
            }
            @Override public void onReceivedSslError(WebView source, SslErrorHandler handler, SslError error) {
                handler.cancel(); connectionStatus.setText(tr("Certificate validation failed. Install a trusted server certificate.", "证书验证失败，请为服务器配置可信证书。"));
            }
            @Override public void onReceivedError(WebView source, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) connectionStatus.setText(tr("Connection failed. Check your network and server, then reload.", "连接失败，请检查网络与服务器后重新加载。"));
            }
            @Override public void onPageFinished(WebView source, String url) {
                if (allowed.matches(url)) connectionStatus.setText(allowed.origin + (allowed.scheme.equals("http") ? tr(" · HTTP", " · 未加密") : ""));
            }
        });
        view.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest request) { runOnUiThread(() -> requestMicrophone(request, view, allowed)); }
            @Override public void onPermissionRequestCanceled(PermissionRequest request) { runOnUiThread(() -> { if (pendingPermission == request) pendingPermission = null; }); }
        });
        view.setDownloadListener((url, agent, disposition, mime, size) -> {
            if (!allowed.matches(url) || !"video/mp4".equalsIgnoreCase(mime)) { connectionStatus.setText(tr("Use the phone screenshot gesture to save a live image. Only MP4 export downloads are supported here.", "保存实时画面请使用手机系统截图。此处仅支持下载 MP4 导出。")); return; }
            new AlertDialog.Builder(this).setMessage(tr("Download this MP4 export to this device?", "将此 MP4 导出下载至本设备？")).setPositiveButton(tr("Download", "下载"), (dialog, which) -> {
                downloadExport(url, allowed, view);
            }).setNegativeButton(tr("Cancel", "取消"), null).show();
        });
        root.addView(view, new LinearLayout.LayoutParams(-1, 0, 1)); view.loadUrl(allowed.origin + "/#live");
    }
    private void requestMicrophone(PermissionRequest request, WebView requestingView, ServerOrigin origin) {
        boolean audioOnly = request.getResources().length == 1 && PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(request.getResources()[0]);
        if (!foreground || web != requestingView || !origin.scheme.equals("https") || !origin.matches(request.getOrigin().toString()) || !origin.matches(web.getUrl()) || !audioOnly || pendingPermission != null) { request.deny(); return; }
        pendingPermission = request;
        new AlertDialog.Builder(this).setTitle(tr("Microphone", "麦克风")).setMessage(tr("Allow this server to use the microphone for this talk session?", "允许此服务器在本次对讲中使用麦克风？" )).setPositiveButton(tr("Allow", "允许"), (dialog, which) -> {
            if (pendingPermission != request) return;
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) finishPermission(true);
            else requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 41);
        }).setNegativeButton(tr("Deny", "拒绝"), (dialog, which) -> finishPermission(false)).setOnCancelListener(dialog -> finishPermission(false)).show();
    }
    private void finishPermission(boolean approved) {
        PermissionRequest request = pendingPermission; pendingPermission = null;
        if (request == null) return;
        if (approved && foreground && web != null && activeOrigin != null && activeOrigin.matches(request.getOrigin().toString()) && activeOrigin.matches(web.getUrl())) request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE}); else request.deny();
    }
    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == 41) finishPermission(results.length == 1 && results[0] == PackageManager.PERMISSION_GRANTED);
    }
    private void closeWeb() {
        finishPermission(false);
        cancelDownload();
        if (web != null) {
            WebView old = web; web = null; old.stopLoading(); old.loadUrl("about:blank");
            if (old.getParent() instanceof ViewGroup group) group.removeView(old);
            old.removeAllViews(); old.destroy();
        }
        activeOrigin = null; activeProfile = null;
        ServiceWorkerController.getInstance().getServiceWorkerWebSettings().setBlockNetworkLoads(true);
    }
    private static WebResourceResponse blockedResource() { return new WebResourceResponse("text/plain", "UTF-8", 403, "Origin denied", java.util.Collections.emptyMap(), new ByteArrayInputStream(new byte[0])); }
    @Override protected void onResume() { super.onResume(); foreground = true; if (resumeProfile != null) { Profile profile = resumeProfile; resumeProfile = null; open(profile); } else if (web != null) { web.onResume(); web.setVisibility(View.VISIBLE); } }
    @Override protected void onPause() { foreground = false; finishPermission(false); if (web != null) { web.evaluateJavascript("window.dispatchEvent(new Event('pagehide'))", null); web.setVisibility(View.INVISIBLE); web.onPause(); } super.onPause(); }
    @Override protected void onStop() { if (activeProfile != null) { resumeProfile = activeProfile; closeWeb(); } super.onStop(); }
    @Override protected void onDestroy() { closeWeb(); downloads.shutdownNow(); super.onDestroy(); }
    @Override public void onBackPressed() { if (web != null) showHome(); else super.onBackPressed(); }
    private void loadProfiles() {
        try {
            JSONArray data = new JSONArray(preferences.getString("profiles", "[]"));
            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.getJSONObject(i);
                try { ServerOrigin origin = ServerOrigin.parse(item.getString("origin"), item.optBoolean("http")); profiles.add(new Profile(item.getString("name"), origin.origin, item.optBoolean("http"))); } catch (IllegalArgumentException ignored) { }
            }
        } catch (Exception ignored) { profiles.clear(); }
    }
    private void saveProfiles() {
        JSONArray data = new JSONArray();
        try { for (Profile profile : profiles) { JSONObject item = new JSONObject(); item.put("name", profile.name); item.put("origin", profile.origin); item.put("http", profile.allowHttp); data.put(item); } preferences.edit().putString("profiles", data.toString()).apply(); } catch (Exception ignored) { }
    }
    private void downloadExport(String url, ServerOrigin allowed, WebView requestingView) {
        if (web != requestingView || !foreground || !allowed.matches(url)) return;
        if (activeDownload != null && !activeDownload.isDone()) { connectionStatus.setText(tr("A download is already in progress", "已有下载正在进行")); return; }
        String cookie = CookieManager.getInstance().getCookie(url);
        connectionStatus.setText(tr("Downloading export… Keep the app open.", "正在下载导出…请保持应用在前台。"));
        try { activeDownload = downloads.submit(() -> {
            File destination = null; HttpURLConnection connection = null; boolean complete = false;
            try {
                File directory = new File(getCacheDir(), "exports"); if (!directory.isDirectory() && !directory.mkdirs()) throw new java.io.IOException();
                destination = new File(directory, UUID.randomUUID() + ".mp4");
                connection = (HttpURLConnection) new URL(url).openConnection();
                connection.setInstanceFollowRedirects(false); // Never forward session cookies to another origin.
                connection.setConnectTimeout(8000); connection.setReadTimeout(8000);
                if (cookie != null) connection.setRequestProperty("Cookie", cookie);
                downloadConnection.set(connection);
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                if (connection.getResponseCode() != 200 || connection.getContentType() == null || !connection.getContentType().split(";", 2)[0].trim().equalsIgnoreCase("video/mp4")) throw new java.io.IOException();
                long size = connection.getContentLengthLong();
                if (size > directory.getUsableSpace() - 16L * 1024 * 1024) throw new java.io.IOException();
                try (var input = connection.getInputStream(); var output = new FileOutputStream(destination)) {
                    byte[] buffer = new byte[64 * 1024]; int count; long received = 0;
                    while ((count = input.read(buffer)) != -1) {
                        if (Thread.currentThread().isInterrupted() || directory.getUsableSpace() < 16L * 1024 * 1024) throw new java.io.InterruptedIOException();
                        output.write(buffer, 0, count); received += count;
                    }
                    if (size >= 0 && received != size) throw new java.io.IOException();
                }
                complete = true; File finished = destination;
                runOnUiThread(() -> {
                    if (web != requestingView || !foreground) { finished.delete(); return; }
                    connectionStatus.setText(tr("Export ready to save or share", "导出已就绪，可保存或分享"));
                    Uri uri = Uri.parse("content://" + getPackageName() + ".exports/" + finished.getName());
                    Intent share = new Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(share, tr("Save or share export", "保存或分享导出")));
                });
            } catch (Exception error) {
                runOnUiThread(() -> { if (web == requestingView) connectionStatus.setText(tr("Export download stopped or failed. Check free space and try again.", "导出下载已停止或失败，请检查可用空间后重试。")); });
            } finally {
                if (!complete && destination != null) destination.delete();
                downloadConnection.compareAndSet(connection, null); if (connection != null) connection.disconnect();
            }
        }); } catch (RejectedExecutionException busy) { connectionStatus.setText(tr("The previous download is stopping. Try again shortly.", "上一个下载正在停止，请稍后重试。")); }
    }
    private void cancelDownload() {
        if (activeDownload != null) activeDownload.cancel(true);
        HttpURLConnection connection = downloadConnection.getAndSet(null); if (connection != null) connection.disconnect();
    }
    private void cleanOldDownloads() {
        File[] files = new File(getCacheDir(), "exports").listFiles();
        if (files != null) for (File file : files) if (file.lastModified() < System.currentTimeMillis() - 24L * 60 * 60 * 1000) file.delete();
    }
}
