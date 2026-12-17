package com.hcmute.schedule;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Message;
import android.provider.CalendarContract;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private WebView webView;
    private WebView bgSyncWebView; // WebView chạy ngầm để đồng bộ 3 trang
    private Dialog loginDialog;
    private static final int CALENDAR_PERMISSION_CODE = 100;

    private final String[] SYNC_URLS = new String[] {
        "https://online.hcmute.edu.vn/student/schedules",
        "https://online.hcmute.edu.vn/student/exam",
        "https://online.hcmute.edu.vn/student/marks"
    };
    private int syncIndex = 0;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        webView = new WebView(this);
        setContentView(webView);

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_CALENDAR)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR},
                    CALENDAR_PERMISSION_CODE);
        }

        configureWebView(webView, false);
        webView.addJavascriptInterface(new WebAppInterface(), "AndroidBridge");
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());

        // Khởi tạo WebView ẩn dùng để đồng bộ ngầm sau khi đã đăng nhập
        bgSyncWebView = new WebView(this);
        configureWebView(bgSyncWebView, false);
        bgSyncWebView.setVisibility(View.GONE);
        bgSyncWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url == null || !url.contains("online.hcmute.edu.vn/student")) return;

                injectParserAndExtract(view, json -> {
                    if (json != null && !json.equals("null")) {
                        handleParsedData(json);
                    }
                    syncIndex++;
                    if (syncIndex < SYNC_URLS.length) {
                        bgSyncWebView.loadUrl(SYNC_URLS[syncIndex]);
                    } else {
                        runOnUiThread(() -> {
                            webView.evaluateJavascript("if(window.onSyncFinished) window.onSyncFinished();", null);
                            Toast.makeText(MainActivity.this, "Đã đồng bộ xong TKB, Lịch thi & Điểm!", Toast.LENGTH_SHORT).show();
                        });
                    }
                });
            }
        });

        webView.loadUrl("file:///android_asset/index.html");

        // Tự động kiểm tra xem đã có cookie đăng nhập từ trước chưa để bật sáng nút Đồng bộ
        webView.postDelayed(() -> {
            String cookies = CookieManager.getInstance().getCookie("https://online.hcmute.edu.vn");
            if (cookies != null && !cookies.isEmpty()) {
                webView.evaluateJavascript("if(window.onLoginCompleted) window.onLoginCompleted();", null);
            }
        }, 800);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView(WebView wv, boolean supportMultiWindow) {
        WebSettings settings = wv.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setSaveFormData(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(supportMultiWindow);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setUserAgentString(
            "Mozilla/5.0 (Linux; Android 14; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        );

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
    }

    private interface ExtractCallback {
        void onResult(String cleanJson);
    }

    private void injectParserAndExtract(WebView view, ExtractCallback callback) {
        try {
            InputStream is = getAssets().open("hcmute_parser.js");
            BufferedReader reader = new BufferedReader(new InputStreamReader(is));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append("\n");
            }
            reader.close();
            String parserJs = sb.toString();

            view.evaluateJavascript(parserJs, value -> {
                view.postDelayed(() -> {
                    view.evaluateJavascript(
                        "JSON.stringify(window.HcmuteParser.parseCurrentPage())",
                        result -> {
                            if (result == null || result.equals("null")) {
                                callback.onResult(null);
                                return;
                            }
                            String cleanJson = result;
                            if (cleanJson.startsWith("\"") && cleanJson.endsWith("\"")) {
                                cleanJson = cleanJson.substring(1, cleanJson.length() - 1)
                                    .replace("\\\"", "\"")
                                    .replace("\\\\", "\\");
                            }
                            callback.onResult(cleanJson);
                        }
                    );
                }, 2500);
            });
        } catch (Exception e) {
            e.printStackTrace();
            callback.onResult(null);
        }
    }

    private void handleParsedData(String cleanJson) {
        runOnUiThread(() -> {
            String jsCall = "if (window.onHcmuteData) { window.onHcmuteData(" + cleanJson + "); }";
            webView.evaluateJavascript(jsCall, null);
        });
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void openLoginPopup(String targetUrl) {
        if (loginDialog != null && loginDialog.isShowing()) {
            loginDialog.dismiss();
        }

        loginDialog = new Dialog(this, android.R.style.Theme_Light_NoTitleBar_Fullscreen);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setBackgroundColor(Color.parseColor("#0054a6"));
        topBar.setPadding(24, 24, 24, 24);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Đăng nhập HCMUTE");
        title.setTextColor(Color.WHITE);
        title.setTextSize(15);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        Button closeBtn = new Button(this);
        closeBtn.setText("✕ Đóng");
        closeBtn.setTextColor(Color.parseColor("#0054a6"));
        closeBtn.setBackgroundColor(Color.WHITE);

        FrameLayout webContainer = new FrameLayout(this);
        webContainer.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        WebView popupWebView = new WebView(this);
        configureWebView(popupWebView, true);
        popupWebView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        popupWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }

            private void checkLoginSuccess(String url) {
                if (url != null && url.contains("online.hcmute.edu.vn/student") && !url.contains("login")) {
                    CookieManager.getInstance().flush();
                    runOnUiThread(() -> {
                        if (loginDialog != null && loginDialog.isShowing()) {
                            loginDialog.dismiss();
                        }
                        webView.evaluateJavascript("if(window.onLoginCompleted) window.onLoginCompleted();", null);
                        Toast.makeText(MainActivity.this, "Đã đăng nhập! Nhấn Đồng bộ để tải dữ liệu.", Toast.LENGTH_SHORT).show();
                    });
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                checkLoginSuccess(url);
            }

            // Bắt thêm cả chuyển trang nội bộ của React SPA (khi URL đổi mà không reload trang)
            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                checkLoginSuccess(url);
            }
        });

        popupWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                WebView childWebView = new WebView(MainActivity.this);
                configureWebView(childWebView, false);
                childWebView.setLayoutParams(new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                childWebView.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) { return false; }
                });
                childWebView.setWebChromeClient(new WebChromeClient() {
                    @Override
                    public void onCloseWindow(WebView window) {
                        webContainer.removeView(window);
                        window.destroy();
                    }
                });
                webContainer.addView(childWebView);
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(childWebView);
                resultMsg.sendToTarget();
                return true;
            }
        });

        closeBtn.setOnClickListener(v -> {
            CookieManager.getInstance().flush();
            loginDialog.dismiss();
        });

        webContainer.addView(popupWebView);
        topBar.addView(title);
        topBar.addView(closeBtn);
        container.addView(topBar);
        container.addView(webContainer);

        loginDialog.setContentView(container);
        loginDialog.show();
        popupWebView.loadUrl(targetUrl);
    }

    public class WebAppInterface {

        @JavascriptInterface
        public void openSchoolLogin(String url) {
            runOnUiThread(() -> openLoginPopup(url));
        }

        @JavascriptInterface
        public void startFullSync() {
            runOnUiThread(() -> {
                syncIndex = 0;
                bgSyncWebView.loadUrl(SYNC_URLS[0]);
            });
        }

        @JavascriptInterface
        public void addCalendarEvent(String title, String location, String description, String dateStr, String startTime, String endTime) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault());
                Date startDate = sdf.parse(dateStr.trim() + " " + startTime.trim());
                Date endDate = sdf.parse(dateStr.trim() + " " + endTime.trim());

                if (startDate == null || endDate == null) {
                    showToast("Sai định dạng ngày giờ: " + dateStr);
                    return;
                }

                Intent intent = new Intent(Intent.ACTION_INSERT)
                        .setData(CalendarContract.Events.CONTENT_URI)
                        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startDate.getTime())
                        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endDate.getTime())
                        .putExtra(CalendarContract.Events.TITLE, title)
                        .putExtra(CalendarContract.Events.EVENT_LOCATION, location)
                        .putExtra(CalendarContract.Events.DESCRIPTION, description);

                startActivity(intent);
            } catch (Exception e) {
                showToast("Lỗi thêm lịch: " + e.getMessage());
            }
        }

        @JavascriptInterface
        public void showToast(String message) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show());
        }
    }

    @Override
    public void onBackPressed() {
        if (loginDialog != null && loginDialog.isShowing()) {
            loginDialog.dismiss();
        } else if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}