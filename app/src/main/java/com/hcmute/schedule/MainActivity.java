package com.hcmute.schedule;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private WebView webView;
    private Dialog loginDialog;
    private static final int CALENDAR_PERMISSION_CODE = 100;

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

        configureWebView(webView);
        webView.addJavascriptInterface(new WebAppInterface(), "AndroidBridge");
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());

        // Vào thẳng giao diện chính của app (không cần đăng nhập trước)
        webView.loadUrl("file:///android_asset/index.html");
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView(WebView wv) {
        WebSettings settings = wv.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false); // Ép mọi popup SSO mở ngay trong cùng WebView để không bị màn hình trắng
        settings.setUserAgentString(settings.getUserAgentString().replace("; wv", ""));

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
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
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        // Thanh tiêu đề của Popup
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setBackgroundColor(Color.parseColor("#0054a6"));
        topBar.setPadding(24, 24, 24, 24);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Đăng nhập HCMUTE");
        title.setTextColor(Color.WHITE);
        title.setTextSize(16);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f
        );
        title.setLayoutParams(titleParams);

        Button closeBtn = new Button(this);
        closeBtn.setText("✕ Xong & Quay lại");
        closeBtn.setTextColor(Color.parseColor("#0054a6"));
        closeBtn.setBackgroundColor(Color.WHITE);
        closeBtn.setOnClickListener(v -> {
            CookieManager.getInstance().flush();
            loginDialog.dismiss();
            Toast.makeText(MainActivity.this, "Đã lưu phiên đăng nhập!", Toast.LENGTH_SHORT).show();
            webView.evaluateJavascript("onLoginCompleted()", null);
        });

        topBar.addView(title);
        topBar.addView(closeBtn);

        // WebView bên trong Popup
        WebView popupWebView = new WebView(this);
        configureWebView(popupWebView);
        popupWebView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f
        ));
        popupWebView.setWebChromeClient(new WebChromeClient());
        popupWebView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                view.loadUrl(request.getUrl().toString());
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                CookieManager.getInstance().flush();
                if (url.startsWith("https://online.hcmute.edu.vn/student")) {
                    title.setText("Đã đăng nhập ✓");
                }
            }
        });

        container.addView(topBar);
        container.addView(popupWebView);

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
        public void fetchPage(String targetUrl) {
            runOnUiThread(() -> openLoginPopup(targetUrl));
        }

        @JavascriptInterface
        public void addCalendarEvent(String title, String location, String description, String dateStr, String startTime, String endTime) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault());
                Date startDate = sdf.parse(dateStr + " " + startTime);
                Date endDate = sdf.parse(dateStr + " " + endTime);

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
