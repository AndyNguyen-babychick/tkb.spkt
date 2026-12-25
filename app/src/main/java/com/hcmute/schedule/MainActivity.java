package com.hcmute.schedule;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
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
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

public class MainActivity extends AppCompatActivity {

    private WebView webView;
    private WebView bgSyncWebView;
    private Dialog loginDialog;
    private static final int CALENDAR_PERMISSION_CODE = 100;

    static final String PREF_WIDGET = "ute_widget_prefs";
    static final String KEY_WIDGET_TKB = "tkb_json";

    private final String[] SYNC_URLS = new String[] {
        "https://online.hcmute.edu.vn/student/schedules",
        "https://online.hcmute.edu.vn/student/exam",
        "https://online.hcmute.edu.vn/student/marks",
        "https://online.hcmute.edu.vn/student/info"
    };
    private final String[] SYNC_LABELS = new String[] {
        "TKB (1/4)",
        "Lịch thi (2/4)",
        "Bảng điểm (3/4)",
        "Thông tin SV (4/4)"
    };
    private int syncIndex = 0;
    private boolean isSyncing = false;
    private boolean pageHandled = false;
    private final Handler syncHandler = new Handler(Looper.getMainLooper());
    private Runnable syncTimeoutRunnable;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FrameLayout rootLayout = new FrameLayout(this);
        rootLayout.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        bgSyncWebView = new WebView(this);
        configureWebView(bgSyncWebView, false);
        bgSyncWebView.setAlpha(0f);
        bgSyncWebView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        webView = new WebView(this);
        configureWebView(webView, false);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        rootLayout.addView(bgSyncWebView);
        rootLayout.addView(webView);
        setContentView(rootLayout);

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_CALENDAR)
                != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR},
                    CALENDAR_PERMISSION_CODE);
        }

        webView.addJavascriptInterface(new WebAppInterface(), "AndroidBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url != null && url.startsWith("file:///android_asset/index.html")) {
                    // Check cookie state right after UI loads
                    String cookies = CookieManager.getInstance().getCookie("https://online.hcmute.edu.vn");
                    if (cookies != null && !cookies.isEmpty()) {
                        view.evaluateJavascript("if(window.onLoginCompleted) window.onLoginCompleted();", null);
                    }
                    // Silent update check (only shows dialog if a newer version exists)
                    new WebAppInterface().checkForUpdate(false);
                }
            }
        });
        webView.setWebChromeClient(new WebChromeClient());

        bgSyncWebView.setWebViewClient(new WebViewClient() {
            private boolean isLoginRedirect(String url) {
                if (url == null) return false;
                String lower = url.toLowerCase(Locale.ROOT);
                return lower.contains("/login")
                        || lower.contains("accounts.google.com")
                        || lower.contains("signin")
                        || (lower.startsWith("https://online.hcmute.edu.vn")
                            && !lower.contains("/student"));
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (!isSyncing || pageHandled || url == null || url.equals("about:blank")) return;

                if (isLoginRedirect(url)) {
                    abortSyncForExpiredSession();
                    return;
                }
                if (!url.contains("online.hcmute.edu.vn/student")) return;

                pageHandled = true;
                cancelPageTimeout();

                injectParserAndExtract(view, json -> {
                    if (!isSyncing) return;
                    if (json != null && !json.equals("null")) {
                        try {
                            JSONObject obj = new JSONObject(json);
                            if ("login_required".equals(obj.optString("type"))) {
                                abortSyncForExpiredSession();
                                return;
                            }
                        } catch (Exception ignored) {
                        }
                        handleParsedData(json);
                    }
                    nextSyncStep();
                });
            }
        });

        webView.loadUrl("file:///android_asset/index.html");
    }

    private void abortSyncForExpiredSession() {
        isSyncing = false;
        pageHandled = true;
        cancelPageTimeout();
        runOnUiThread(() -> {
            webView.evaluateJavascript("if(window.onSessionExpired) window.onSessionExpired();", null);
            Toast.makeText(MainActivity.this, "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại!", Toast.LENGTH_LONG).show();
        });
    }

    private void loadCurrentSyncPage() {
        if (syncIndex >= SYNC_URLS.length) {
            isSyncing = false;
            cancelPageTimeout();
            runOnUiThread(() -> {
                webView.evaluateJavascript("if(window.onSyncFinished) window.onSyncFinished();", null);
                Toast.makeText(MainActivity.this, "Đã đồng bộ xong TKB, Lịch thi & Điểm!", Toast.LENGTH_SHORT).show();
            });
            return;
        }

        pageHandled = false;
        String label = SYNC_LABELS[syncIndex];
        runOnUiThread(() -> webView.evaluateJavascript(
            "var s=document.getElementById('sync-status-text'); if(s) s.textContent='⏳ Đang tải " + label + "...';",
            null
        ));

        cancelPageTimeout();
        syncTimeoutRunnable = () -> {
            if (isSyncing && !pageHandled) {
                pageHandled = true;
                nextSyncStep();
            }
        };
        syncHandler.postDelayed(syncTimeoutRunnable, 12000);

        bgSyncWebView.loadUrl(SYNC_URLS[syncIndex]);
    }

    private void nextSyncStep() {
        syncIndex++;
        loadCurrentSyncPage();
    }

    private void cancelPageTimeout() {
        if (syncTimeoutRunnable != null) {
            syncHandler.removeCallbacks(syncTimeoutRunnable);
            syncTimeoutRunnable = null;
        }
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

    /**
     * Safely decodes the JSON string literal returned by WebView.evaluateJavascript.
     */
    private String decodeEvaluateJavascriptResult(String result) {
        if (result == null || result.equals("null") || result.equals("undefined")) {
            return null;
        }
        try {
            Object parsed = new JSONTokener(result).nextValue();
            if (parsed == null || parsed == JSONObject.NULL) {
                return null;
            }
            if (parsed instanceof String) {
                String inner = ((String) parsed).trim();
                if (inner.isEmpty() || inner.equals("null") || inner.equals("undefined")) {
                    return null;
                }
                return inner;
            }
            return parsed.toString();
        } catch (Exception e) {
            return null;
        }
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

            view.evaluateJavascript(parserJs, value ->
                view.postDelayed(() ->
                    view.evaluateJavascript(
                        "JSON.stringify(window.HcmuteParser ? window.HcmuteParser.parseCurrentPage() : null)",
                        result -> callback.onResult(decodeEvaluateJavascriptResult(result))
                    ), 3000)
            );
        } catch (Exception e) {
            e.printStackTrace();
            callback.onResult(null);
        }
    }

    private void handleParsedData(String cleanJson) {
        runOnUiThread(() -> {
            String quoted = JSONObject.quote(cleanJson);
            String jsCall = "if (window.onHcmuteData) { try { window.onHcmuteData(JSON.parse(" + quoted + ")); } catch(e) {} }";
            webView.evaluateJavascript(jsCall, null);
        });
    }

    private long getCurrentVersionCode() {
        try {
            PackageInfo pInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return pInfo.getLongVersionCode();
            } else {
                //noinspection deprecation
                return pInfo.versionCode;
            }
        } catch (Exception e) {
            return 0;
        }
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
        private static final String APP_TKB_TAG = "[UTE_TKB_APP]";
        private static final String APP_EXAM_TAG = "[UTE_EXAM_APP]";
        private static final String PREF_NAME = "ute_calendar_sync";
        private static final String KEY_LAST_WEEK = "last_synced_week";

        private long getDefaultCalendarId() {
            Cursor cursor = null;
            try {
                String[] projection = new String[] { CalendarContract.Calendars._ID };
                String selection = CalendarContract.Calendars.VISIBLE + " = 1";
                cursor = getContentResolver().query(
                    CalendarContract.Calendars.CONTENT_URI, projection, selection, null, null
                );
                if (cursor != null && cursor.moveToFirst()) {
                    return cursor.getLong(0);
                }
            } catch (Exception e) {
                e.printStackTrace();
            } finally {
                if (cursor != null) cursor.close();
            }
            return 1L;
        }

        private int deleteEventsByTagInternal(String tag) {
            int deletedCount = 0;
            try {
                ContentResolver cr = getContentResolver();
                String selection = CalendarContract.Events.DESCRIPTION + " LIKE ?";
                String[] selectionArgs = new String[] { "%" + tag + "%" };
                deletedCount = cr.delete(CalendarContract.Events.CONTENT_URI, selection, selectionArgs);
            } catch (Exception e) {
                e.printStackTrace();
            }
            return deletedCount;
        }

        private void insertReminders(ContentResolver cr, long eventId, int[] reminderMinutes) {
            if (reminderMinutes == null || eventId <= 0) return;
            for (int minutes : reminderMinutes) {
                try {
                    ContentValues rv = new ContentValues();
                    rv.put(CalendarContract.Reminders.EVENT_ID, eventId);
                    rv.put(CalendarContract.Reminders.MINUTES, minutes);
                    rv.put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT);
                    cr.insert(CalendarContract.Reminders.CONTENT_URI, rv);
                } catch (Exception ignored) {
                }
            }
        }

        private int insertEventsBatchInternal(String eventsJson, String tag, int[] reminderMinutes) throws Exception {
            JSONArray arr = new JSONArray(eventsJson);
            SimpleDateFormat sdf = new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault());
            long calId = getDefaultCalendarId();
            ContentResolver cr = getContentResolver();
            int inserted = 0;

            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.getJSONObject(i);
                String title = obj.getString("title");
                String location = obj.optString("location", "");
                String desc = obj.optString("description", "") + "\n" + tag;
                String dateStr = obj.getString("date").trim();
                String startTime = obj.getString("start").trim();
                String endTime = obj.getString("end").trim();

                Date startDate = sdf.parse(dateStr + " " + startTime);
                Date endDate = sdf.parse(dateStr + " " + endTime);
                if (startDate == null || endDate == null) continue;

                ContentValues values = new ContentValues();
                values.put(CalendarContract.Events.CALENDAR_ID, calId);
                values.put(CalendarContract.Events.TITLE, title);
                values.put(CalendarContract.Events.EVENT_LOCATION, location);
                values.put(CalendarContract.Events.DESCRIPTION, desc);
                values.put(CalendarContract.Events.DTSTART, startDate.getTime());
                values.put(CalendarContract.Events.DTEND, endDate.getTime());
                values.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
                values.put(CalendarContract.Events.HAS_ALARM, (reminderMinutes != null && reminderMinutes.length > 0) ? 1 : 0);

                Uri uri = cr.insert(CalendarContract.Events.CONTENT_URI, values);
                if (uri != null) {
                    inserted++;
                    try {
                        String idSegment = uri.getLastPathSegment();
                        if (idSegment != null) {
                            insertReminders(cr, Long.parseLong(idSegment), reminderMinutes);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            return inserted;
        }

        @JavascriptInterface
        public void deleteAllSyncedTKB() {
            runOnUiThread(() -> {
                if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.WRITE_CALENDAR)
                        != PackageManager.PERMISSION_GRANTED) {
                    showToast("Chưa cấp quyền Lịch! Vui lòng cấp quyền trong Cài đặt.");
                    return;
                }
                int count = deleteEventsByTagInternal(APP_TKB_TAG);
                getSharedPreferences(PREF_NAME, MODE_PRIVATE).edit().remove(KEY_LAST_WEEK).apply();
                showToast(count > 0 ? "Đã xóa " + count + " lịch học do app đồng bộ." : "Không có lịch học app nào để xóa.");
            });
        }

        @JavascriptInterface
        public void syncTKBWeekBatch(String eventsJson, String currentWeekKey) {
            runOnUiThread(() -> {
                if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.WRITE_CALENDAR)
                        != PackageManager.PERMISSION_GRANTED) {
                    showToast("Chưa cấp quyền Lịch! Vui lòng cấp quyền trong Cài đặt.");
                    return;
                }
                try {
                    SharedPreferences prefs = getSharedPreferences(PREF_NAME, MODE_PRIVATE);
                    deleteEventsByTagInternal(APP_TKB_TAG);
                    // Remind 15 minutes before class
                    int inserted = insertEventsBatchInternal(eventsJson, APP_TKB_TAG, new int[]{15});
                    prefs.edit().putString(KEY_LAST_WEEK, currentWeekKey).apply();
                    showToast("Đã đồng bộ " + inserted + " buổi học (nhắc trước 15 phút)!");
                } catch (Exception e) {
                    showToast("Lỗi đồng bộ lịch học: " + e.getMessage());
                }
            });
        }

        @JavascriptInterface
        public void deleteAllSyncedExam() {
            runOnUiThread(() -> {
                if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.WRITE_CALENDAR)
                        != PackageManager.PERMISSION_GRANTED) {
                    showToast("Chưa cấp quyền Lịch! Vui lòng cấp quyền trong Cài đặt.");
                    return;
                }
                int count = deleteEventsByTagInternal(APP_EXAM_TAG);
                showToast(count > 0 ? "Đã xóa " + count + " lịch thi do app đồng bộ." : "Không có lịch thi app nào để xóa.");
            });
        }

        @JavascriptInterface
        public void syncExamBatch(String eventsJson) {
            runOnUiThread(() -> {
                if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.WRITE_CALENDAR)
                        != PackageManager.PERMISSION_GRANTED) {
                    showToast("Chưa cấp quyền Lịch! Vui lòng cấp quyền trong Cài đặt.");
                    return;
                }
                try {
                    deleteEventsByTagInternal(APP_EXAM_TAG);
                    // Remind 1 day (1440 min) and 1 hour (60 min) before exam
                    int inserted = insertEventsBatchInternal(eventsJson, APP_EXAM_TAG, new int[]{1440, 60});
                    showToast("Đã đồng bộ " + inserted + " buổi thi (nhắc trước 1 ngày & 1 giờ)!");
                } catch (Exception e) {
                    showToast("Lỗi đồng bộ lịch thi: " + e.getMessage());
                }
            });
        }

        @JavascriptInterface
        public void updateWidgetData(String tkbJson) {
            try {
                getSharedPreferences(PREF_WIDGET, MODE_PRIVATE)
                        .edit()
                        .putString(KEY_WIDGET_TKB, tkbJson == null ? "[]" : tkbJson)
                        .apply();
                ScheduleWidgetProvider.updateAllWidgets(MainActivity.this);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        @JavascriptInterface
        public void logoutAndClearData() {
            runOnUiThread(() -> {
                isSyncing = false;
                cancelPageTimeout();
                try {
                    CookieManager.getInstance().removeAllCookies(null);
                    CookieManager.getInstance().flush();
                } catch (Exception ignored) {
                }
                try {
                    bgSyncWebView.clearCache(true);
                    bgSyncWebView.clearHistory();
                    bgSyncWebView.loadUrl("about:blank");
                } catch (Exception ignored) {
                }
                getSharedPreferences(PREF_WIDGET, MODE_PRIVATE).edit().clear().apply();
                ScheduleWidgetProvider.updateAllWidgets(MainActivity.this);
                showToast("Đã đăng xuất và xóa dữ liệu đã lưu.");
            });
        }

        @JavascriptInterface
        public void openExternalUrl(String url) {
            if (url == null || url.trim().isEmpty()) return;
            String trimmed = url.trim();
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                trimmed = "https://" + trimmed;
            }
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(trimmed));
                startActivity(i);
            } catch (Exception e) {
                showToast("Không mở được liên kết: " + e.getMessage());
            }
        }

        @JavascriptInterface
        public String getAppVersion() {
            try {
                PackageInfo pInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
                return "v" + pInfo.versionName + " (" + getCurrentVersionCode() + ")";
            } catch (Exception e) {
                return "v1.3";
            }
        }

        @JavascriptInterface
        public void openSchoolLogin(String url) {
            runOnUiThread(() -> openLoginPopup(url));
        }

        @JavascriptInterface
        public void startFullSync() {
            runOnUiThread(() -> {
                if (isSyncing) return;
                isSyncing = true;
                syncIndex = 0;
                loadCurrentSyncPage();
            });
        }

        @JavascriptInterface
        public void checkForUpdate(boolean manual) {
            new Thread(() -> {
                try {
                    String jsonUrl = "https://raw.githubusercontent.com/AndyNguyen-babychick/tkb.spkt/main/version.json";
                    HttpURLConnection conn = (HttpURLConnection) new URL(jsonUrl).openConnection();
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(6000);

                    BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();

                    JSONObject obj = new JSONObject(sb.toString());
                    int latestCode = obj.getInt("versionCode");
                    String latestName = obj.optString("versionName", String.valueOf(latestCode));
                    String apkUrl = obj.getString("apkUrl");
                    String changelog = obj.optString("changelog", "Có bản cập nhật mới.");

                    long currentCode = getCurrentVersionCode();

                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (latestCode > currentCode) {
                            new AlertDialog.Builder(MainActivity.this)
                                .setTitle("Có bản cập nhật mới (" + latestName + ")")
                                .setMessage(changelog + "\n\nNhấn Cập nhật để tải APK về cài đè.")
                                .setPositiveButton("Cập nhật", (d, w) -> {
                                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl));
                                    startActivity(i);
                                })
                                .setNegativeButton("Để sau", null)
                                .show();
                        } else if (manual) {
                            Toast.makeText(MainActivity.this, "Bạn đang dùng bản mới nhất (" + getAppVersion() + ")!", Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (Exception e) {
                    if (manual) {
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, "Không kiểm tra được cập nhật", Toast.LENGTH_SHORT).show());
                    }
                }
            }).start();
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
    protected void onDestroy() {
        cancelPageTimeout();
        if (loginDialog != null && loginDialog.isShowing()) {
            loginDialog.dismiss();
        }
        super.onDestroy();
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