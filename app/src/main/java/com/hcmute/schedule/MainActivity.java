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
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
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
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public class MainActivity extends AppCompatActivity {

    private WebView webView;
    private WebView bgSyncWebView;
    private Dialog loginDialog;
    private Dialog lmsViewerDialog;
    private WebView lmsViewerWebView;
    private static final int CALENDAR_PERMISSION_CODE = 100;

    static final String PREF_WIDGET = "ute_widget_prefs";
    static final String KEY_WIDGET_TKB = "tkb_json";

    private static final String PREF_AUTH = "ute_auth_prefs";
    private static final String KEY_ENC_USER = "enc_user";
    private static final String KEY_ENC_PASS = "enc_pass";
    private static final String KEY_REMEMBER = "remember";
    private static final String KEYSTORE_ALIAS = "ute_account_key";
    private static final String LMS_MY_URL = "https://lms.hcmute.edu.vn/my/";
    private static final String LMS_LOGIN_URL = "https://lms.hcmute.edu.vn/login/index.php";

    private final String[] SYNC_URLS = new String[] {
            "https://online.hcmute.edu.vn/student/schedules",
            "https://online.hcmute.edu.vn/student/exam",
            "https://online.hcmute.edu.vn/student/marks",
            "https://online.hcmute.edu.vn/student/info",
            LMS_MY_URL
    };
    private final String[] SYNC_LABELS = new String[] {
            "TKB (1/5)",
            "Lịch thi (2/5)",
            "Bảng điểm (3/5)",
            "Thông tin SV (4/5)",
            "LMS (5/5)"
    };
    private int syncIndex = 0;
    private boolean isSyncing = false;
    private boolean pageHandled = false;
    private boolean hasAutoSyncedOnLaunch = false;
    private boolean lmsAutoLoginAttempted = false;
    private boolean lmsResultDelivered = false;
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
        bgSyncWebView.addJavascriptInterface(new LmsJsBridge(), "LmsBridge");

        webView = new WebView(this);
        configureWebView(webView, false);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        rootLayout.addView(bgSyncWebView);
        rootLayout.addView(webView);
        setContentView(rootLayout);

        if (ContextCompat.checkSelfPermission(this,
                Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[] { Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR },
                    CALENDAR_PERMISSION_CODE);
        }

        webView.addJavascriptInterface(new WebAppInterface(), "AndroidBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url != null && url.startsWith("file:///android_asset/index.html")) {
                    String cookies = CookieManager.getInstance().getCookie("https://online.hcmute.edu.vn");
                    boolean hasCookies = (cookies != null && !cookies.isEmpty());
                    if (hasCookies) {
                        view.evaluateJavascript("if(window.onLoginCompleted) window.onLoginCompleted();", null);
                        if (!hasAutoSyncedOnLaunch) {
                            hasAutoSyncedOnLaunch = true;
                            view.postDelayed(() -> startFullSyncInternal(), 400);
                        }
                    }
                    view.evaluateJavascript("if(window.onAuthReady) window.onAuthReady(" + hasCookies + ");", null);
                    // Silent update check (only shows dialog if a newer version exists)
                    new WebAppInterface().checkForUpdate(false);
                }
            }
        });
        webView.setWebChromeClient(new WebChromeClient());

        bgSyncWebView.setWebViewClient(new WebViewClient() {
            private boolean isOnlineLoginRedirect(String url) {
                if (url == null)
                    return false;
                String lower = url.toLowerCase(Locale.ROOT);
                return lower.contains("online.hcmute.edu.vn/login")
                        || lower.contains("accounts.google.com")
                        || lower.contains("signin")
                        || (lower.startsWith("https://online.hcmute.edu.vn")
                                && !lower.contains("/student"));
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (!isSyncing || pageHandled || url == null || url.equals("about:blank"))
                    return;

                String lower = url.toLowerCase(Locale.ROOT);
                boolean isLmsStep = (syncIndex < SYNC_URLS.length && LMS_MY_URL.equals(SYNC_URLS[syncIndex]));

                if (isLmsStep) {
                    if (lower.contains("lms.hcmute.edu.vn/login") || lower.contains("accounts.google.com")) {
                        if (!lmsAutoLoginAttempted && lower.contains("lms.hcmute.edu.vn/login")) {
                            lmsAutoLoginAttempted = true;
                            String[] creds = getDecryptedCredentialsPair();
                            view.evaluateJavascript(buildLmsAutoLoginScript(creds[0], creds[1]), null);
                            return;
                        }
                        if (lmsAutoLoginAttempted && lower.contains("lms.hcmute.edu.vn/login")) {
                            pageHandled = true;
                            cancelPageTimeout();
                            handleParsedData("{\"type\":\"lms_login_required\",\"data\":null}");
                            nextSyncStep();
                        }
                        return;
                    }

                    if (!lower.contains("lms.hcmute.edu.vn"))
                        return;

                    pageHandled = true;
                    lmsResultDelivered = false;
                    // Give async Moodle AJAX a generous timeout before moving on
                    cancelPageTimeout();
                    syncTimeoutRunnable = () -> {
                        if (isSyncing && !lmsResultDelivered) {
                            lmsResultDelivered = true;
                            nextSyncStep();
                        }
                    };
                    syncHandler.postDelayed(syncTimeoutRunnable, 12000);
                    injectParserAndExtractLmsAsync(view);
                    return;
                }

                if (isOnlineLoginRedirect(url)) {
                    abortSyncForExpiredSession();
                    return;
                }
                if (!url.contains("online.hcmute.edu.vn/student"))
                    return;

                pageHandled = true;
                cancelPageTimeout();

                boolean isScheduleStep = (syncIndex == 0 && url.contains("/student/schedules"));

                injectParserAndExtract(view, json -> {
                    if (!isSyncing)
                        return;
                    String prevWeekRange = "";
                    if (json != null && !json.equals("null")) {
                        try {
                            JSONObject obj = new JSONObject(json);
                            if ("login_required".equals(obj.optString("type"))) {
                                abortSyncForExpiredSession();
                                return;
                            }
                            JSONObject dataObj = obj.optJSONObject("data");
                            if (dataObj != null) {
                                prevWeekRange = dataObj.optString("weekRange", "").replaceAll("\\s+", "");
                            }
                        } catch (Exception ignored) {
                        }
                        handleParsedData(json);
                    }

                    if (!isScheduleStep) {
                        nextSyncStep();
                        return;
                    }

                    // Ở bước TKB: tự chọn tuần sau từ dropdown rồi polling mỗi 300ms (tối đa 6000ms)
                    final String normalizedPrevWeek = prevWeekRange;
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "var s=document.getElementById('sync-status-text'); if(s) s.textContent='⏳ Đang tải TKB tuần sau...';",
                            null));
                    view.evaluateJavascript(
                            "window.HcmuteParser && window.HcmuteParser.selectNextWeekSchedule ? window.HcmuteParser.selectNextWeekSchedule() : false",
                            switched -> {
                                if (!isSyncing)
                                    return;
                                if (!"true".equals(switched)) {
                                    nextSyncStep();
                                    return;
                                }
                                pollNextWeekSchedule(view, normalizedPrevWeek, 0);
                            });
                });
            }
        });

        webView.loadUrl("file:///android_asset/index.html");
    }

    private class LmsJsBridge {
        @JavascriptInterface
        public void onLmsJson(String json) {
            runOnUiThread(() -> {
                if (!isSyncing || lmsResultDelivered)
                    return;
                lmsResultDelivered = true;
                cancelPageTimeout();
                if (json != null && !json.isEmpty() && !json.equals("null")) {
                    handleParsedData(json);
                }
                nextSyncStep();
            });
        }
    }

    private void abortSyncForExpiredSession() {
        isSyncing = false;
        pageHandled = true;
        cancelPageTimeout();
        runOnUiThread(() -> {
            webView.evaluateJavascript("if(window.onSessionExpired) window.onSessionExpired();", null);
            Toast.makeText(MainActivity.this, "Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại!", Toast.LENGTH_LONG)
                    .show();
        });
    }

    private void pollNextWeekSchedule(WebView view, String prevWeekNormalized, int elapsedMs) {
        if (!isSyncing)
            return;
        final int intervalMs = 300;
        final int maxWaitMs = 6000;
        syncHandler.postDelayed(() -> {
            if (!isSyncing)
                return;
            view.evaluateJavascript(
                    "JSON.stringify(window.HcmuteParser ? window.HcmuteParser.parseCurrentPage() : null)",
                    nextResult -> {
                        if (!isSyncing)
                            return;
                        String nextJson = decodeEvaluateJavascriptResult(nextResult);
                        boolean weekChangedAndLoaded = false;
                        if (nextJson != null && !nextJson.equals("null")) {
                            try {
                                JSONObject obj = new JSONObject(nextJson);
                                JSONObject dataObj = obj.optJSONObject("data");
                                if (dataObj != null) {
                                    String curWeek = dataObj.optString("weekRange", "").replaceAll("\\s+", "");
                                    JSONArray items = dataObj.optJSONArray("items");
                                    int itemCount = items != null ? items.length() : 0;
                                    if (!curWeek.isEmpty() && !curWeek.equals(prevWeekNormalized) && itemCount > 0) {
                                        weekChangedAndLoaded = true;
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                        }

                        if (weekChangedAndLoaded) {
                            handleParsedData(nextJson);
                            nextSyncStep();
                        } else if (elapsedMs + intervalMs >= maxWaitMs) {
                            nextSyncStep();
                        } else {
                            pollNextWeekSchedule(view, prevWeekNormalized, elapsedMs + intervalMs);
                        }
                    });
        }, intervalMs);
    }

    private void loadCurrentSyncPage() {
        if (syncIndex >= SYNC_URLS.length) {
            isSyncing = false;
            cancelPageTimeout();
            runOnUiThread(() -> {
                if (bgSyncWebView != null) {
                    try {
                        bgSyncWebView.loadUrl("about:blank");
                        bgSyncWebView.clearHistory();
                    } catch (Exception ignored) {
                    }
                }
                webView.evaluateJavascript("if(window.onSyncFinished) window.onSyncFinished();", null);
                Toast.makeText(MainActivity.this, "Đã đồng bộ xong TKB, Lịch thi, Điểm & LMS!", Toast.LENGTH_SHORT)
                        .show();
            });
            return;
        }

        pageHandled = false;
        String label = SYNC_LABELS[syncIndex];
        runOnUiThread(() -> webView.evaluateJavascript(
                "var s=document.getElementById('sync-status-text'); if(s) s.textContent='⏳ Đang tải " + label + "...';",
                null));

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
                "Mozilla/5.0 (Linux; Android 14; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36");

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
    }

    private interface ExtractCallback {
        void onResult(String cleanJson);
    }

    /**
     * Safely decodes the JSON string literal returned by
     * WebView.evaluateJavascript.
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

            view.evaluateJavascript(parserJs, value -> view.postDelayed(() -> view.evaluateJavascript(
                    "JSON.stringify(window.HcmuteParser ? window.HcmuteParser.parseCurrentPage() : null)",
                    result -> callback.onResult(decodeEvaluateJavascriptResult(result))), 3000));
        } catch (Exception e) {
            e.printStackTrace();
            callback.onResult(null);
        }
    }

    private void handleParsedData(String cleanJson) {
        runOnUiThread(() -> {
            String quoted = JSONObject.quote(cleanJson);
            String jsCall = "if (window.onHcmuteData) { try { window.onHcmuteData(JSON.parse(" + quoted
                    + ")); } catch(e) {} }";
            webView.evaluateJavascript(jsCall, null);
        });
    }

    private long getCurrentVersionCode() {
        try {
            PackageInfo pInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return pInfo.getLongVersionCode();
            } else {
                // noinspection deprecation
                return pInfo.versionCode;
            }
        } catch (Exception e) {
            return 0;
        }
    }

    private String loadParserAssetJs() throws Exception {
        InputStream is = getAssets().open("hcmute_parser.js");
        BufferedReader reader = new BufferedReader(new InputStreamReader(is));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            sb.append(line).append("\n");
        }
        reader.close();
        return sb.toString();
    }

    private void injectParserAndExtractLmsAsync(WebView view) {
        try {
            String parserJs = loadParserAssetJs();
            view.evaluateJavascript(parserJs, value -> view.postDelayed(() -> view.evaluateJavascript(
                    "(function(){"
                            + "if(!window.HcmuteParser||!window.HcmuteParser.fetchLmsDataAsync){window.LmsBridge.onLmsJson('null');return;}"
                            + "window.HcmuteParser.fetchLmsDataAsync()"
                            + ".then(function(res){window.LmsBridge.onLmsJson(JSON.stringify(res));})"
                            + ".catch(function(){window.LmsBridge.onLmsJson(JSON.stringify(window.HcmuteParser.parseCurrentPage()));});"
                            + "})();",
                    null), 1200));
        } catch (Exception e) {
            e.printStackTrace();
            if (!lmsResultDelivered) {
                lmsResultDelivered = true;
                cancelPageTimeout();
                nextSyncStep();
            }
        }
    }

    private String[] getDecryptedCredentialsPair() {
        try {
            SharedPreferences prefs = getSharedPreferences(PREF_AUTH, MODE_PRIVATE);
            if (!prefs.getBoolean(KEY_REMEMBER, false))
                return new String[] { "", "" };
            return new String[] {
                    decryptSecret(prefs.getString(KEY_ENC_USER, "")),
                    decryptSecret(prefs.getString(KEY_ENC_PASS, ""))
            };
        } catch (Exception e) {
            return new String[] { "", "" };
        }
    }

    private String buildLmsAutoLoginScript(String username, String password) {
        String u = JSONObject.quote(username == null ? "" : username);
        String p = JSONObject.quote(password == null ? "" : password);
        return "(function(){"
                + "var tries=0;"
                + "var timer=setInterval(function(){"
                + "  tries++;"
                + "  if(tries>15){clearInterval(timer);return;}"
                + "  var sso=document.querySelector('a[href*=\"auth/oauth2\"], a[href*=\"/auth/google\"], a[href*=\"oauth2/login\"], a.potentialidp, button[name*=\"google\" i]');"
                + "  if(sso){clearInterval(timer);setTimeout(function(){sso.click();},250);return;}"
                + "  var uVal=" + u + ";var pVal=" + p + ";"
                + "  if(!uVal||!pVal)return;"
                + "  var userEl=document.querySelector('#username, input[name=\"username\"], input[type=\"email\"]');"
                + "  var passEl=document.querySelector('#password, input[type=\"password\"]');"
                + "  if(!userEl||!passEl)return;"
                + "  var hasCaptcha=!!document.querySelector('iframe[src*=\"recaptcha\"],iframe[src*=\"hcaptcha\"],iframe[src*=\"challenges.cloudflare\"],.g-recaptcha,.h-captcha,.cf-turnstile');"
                + "  if(hasCaptcha){clearInterval(timer);return;}"
                + "  clearInterval(timer);"
                + "  var setter=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;"
                + "  setter.call(userEl,uVal);userEl.dispatchEvent(new Event('input',{bubbles:true}));userEl.dispatchEvent(new Event('change',{bubbles:true}));"
                + "  setter.call(passEl,pVal);passEl.dispatchEvent(new Event('input',{bubbles:true}));passEl.dispatchEvent(new Event('change',{bubbles:true}));"
                + "  var btn=document.querySelector('#loginbtn, button[type=\"submit\"], input[type=\"submit\"]');"
                + "  if(btn){setTimeout(function(){btn.click();},300);}"
                + "},300);"
                + "})();";
    }

    private void startFullSyncInternal() {
        runOnUiThread(() -> {
            if (isSyncing)
                return;
            isSyncing = true;
            lmsAutoLoginAttempted = false;
            syncIndex = 0;
            webView.evaluateJavascript("if(window.onSyncStarted) window.onSyncStarted();", null);
            loadCurrentSyncPage();
        });
    }

    private void syncLmsOnlyInternal() {
        runOnUiThread(() -> {
            if (isSyncing)
                return;
            isSyncing = true;
            lmsAutoLoginAttempted = true;
            syncIndex = SYNC_URLS.length - 1;
            webView.evaluateJavascript("if(window.onSyncStarted) window.onSyncStarted();", null);
            loadCurrentSyncPage();
        });
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void openLmsLoginPopup(String targetUrl) {
        if (loginDialog != null && loginDialog.isShowing()) {
            loginDialog.dismiss();
        }
        final boolean[] lmsLoginDone = new boolean[] { false };
        final boolean[] lmsAutoTried = new boolean[] { false };
        String[] creds = getDecryptedCredentialsPair();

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
        title.setText("Đăng nhập LMS HCMUTE");
        title.setTextColor(Color.WHITE);
        title.setTextSize(15);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        Button closeBtn = new Button(this);
        closeBtn.setText("✕ Đóng");
        closeBtn.setTextColor(Color.parseColor("#0054a6"));
        closeBtn.setBackgroundColor(Color.WHITE);

        WebView lmsLoginWv = new WebView(this);
        configureWebView(lmsLoginWv, true);
        lmsLoginWv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        lmsLoginWv.setWebViewClient(new WebViewClient() {
            private void checkSuccess(String url) {
                if (lmsLoginDone[0] || url == null)
                    return;
                String lower = url.toLowerCase(Locale.ROOT);
                if (lower.contains("lms.hcmute.edu.vn")
                        && !lower.contains("/login")
                        && !lower.contains("accounts.google.com")
                        && (lower.contains("/my") || lower.contains("/course/")
                                || lower.endsWith("lms.hcmute.edu.vn/"))) {
                    lmsLoginDone[0] = true;
                    CookieManager.getInstance().flush();
                    runOnUiThread(() -> {
                        if (loginDialog != null && loginDialog.isShowing()) {
                            loginDialog.dismiss();
                        }
                        webView.evaluateJavascript("if(window.onLmsLoginCompleted) window.onLmsLoginCompleted();",
                                null);
                        Toast.makeText(MainActivity.this, "Đã đăng nhập LMS! Đang tải khóa học...", Toast.LENGTH_SHORT)
                                .show();
                        syncLmsOnlyInternal();
                    });
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                checkSuccess(url);
                if (!lmsLoginDone[0] && !lmsAutoTried[0] && url != null
                        && url.toLowerCase(Locale.ROOT).contains("lms.hcmute.edu.vn/login")) {
                    lmsAutoTried[0] = true;
                    view.evaluateJavascript(buildLmsAutoLoginScript(creds[0], creds[1]), null);
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                checkSuccess(url);
            }
        });

        closeBtn.setOnClickListener(v -> {
            CookieManager.getInstance().flush();
            loginDialog.dismiss();
        });

        topBar.addView(title);
        topBar.addView(closeBtn);
        container.addView(topBar);
        container.addView(lmsLoginWv);
        loginDialog.setContentView(container);
        loginDialog.show();
        lmsLoginWv.loadUrl((targetUrl == null || targetUrl.isEmpty()) ? LMS_LOGIN_URL : targetUrl);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void openLmsViewerDialog(String targetUrl, String pageTitle) {
        if (lmsViewerDialog != null && lmsViewerDialog.isShowing()) {
            lmsViewerDialog.dismiss();
        }
        String safeUrl = (targetUrl == null || targetUrl.trim().isEmpty()) ? LMS_MY_URL : targetUrl.trim();
        if (!safeUrl.startsWith("http://") && !safeUrl.startsWith("https://")) {
            safeUrl = "https://" + safeUrl;
        }
        final String initialUrl = safeUrl;

        lmsViewerDialog = new Dialog(this, android.R.style.Theme_Light_NoTitleBar_Fullscreen);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setBackgroundColor(Color.parseColor("#0054a6"));
        topBar.setPadding(12, 16, 12, 16);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        Button backBtn = new Button(this);
        backBtn.setText("←");
        backBtn.setTextColor(Color.WHITE);
        backBtn.setBackgroundColor(Color.TRANSPARENT);
        backBtn.setTextSize(18);
        backBtn.setMinWidth(0);
        backBtn.setMinimumWidth(0);
        backBtn.setPadding(16, 8, 16, 8);

        TextView titleView = new TextView(this);
        titleView.setText((pageTitle == null || pageTitle.trim().isEmpty()) ? "LMS HCMUTE" : pageTitle.trim());
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(14);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        Button refreshBtn = new Button(this);
        refreshBtn.setText("↻");
        refreshBtn.setTextColor(Color.WHITE);
        refreshBtn.setBackgroundColor(Color.TRANSPARENT);
        refreshBtn.setTextSize(18);
        refreshBtn.setMinWidth(0);
        refreshBtn.setMinimumWidth(0);
        refreshBtn.setPadding(14, 8, 14, 8);

        Button extBtn = new Button(this);
        extBtn.setText("↗");
        extBtn.setTextColor(Color.WHITE);
        extBtn.setBackgroundColor(Color.TRANSPARENT);
        extBtn.setTextSize(16);
        extBtn.setMinWidth(0);
        extBtn.setMinimumWidth(0);
        extBtn.setPadding(14, 8, 14, 8);

        Button closeBtn = new Button(this);
        closeBtn.setText("✕");
        closeBtn.setTextColor(Color.WHITE);
        closeBtn.setBackgroundColor(Color.TRANSPARENT);
        closeBtn.setTextSize(16);
        closeBtn.setMinWidth(0);
        closeBtn.setMinimumWidth(0);
        closeBtn.setPadding(16, 8, 16, 8);

        lmsViewerWebView = new WebView(this);
        configureWebView(lmsViewerWebView, false);
        lmsViewerWebView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        lmsViewerWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                CookieManager.getInstance().flush();
                // Make Moodle pages feel cleaner & mobile-app friendly
                view.evaluateJavascript(
                        "(function(){"
                                + "var m=document.querySelector('meta[name=\"viewport\"]');"
                                + "if(!m){m=document.createElement('meta');m.name='viewport';m.content='width=device-width, initial-scale=1.0';document.head.appendChild(m);}"
                                + "var s=document.getElementById('ute-mobile-css');"
                                + "if(!s){s=document.createElement('style');s.id='ute-mobile-css';"
                                + "s.textContent='body{overflow-x:hidden;} .pagelayout-standard #page.drawers .main-inner,.main-inner{padding-left:8px!important;padding-right:8px!important;margin-top:8px!important;} footer#page-footer{display:none!important;}';"
                                + "document.head.appendChild(s);}"
                                + "})();",
                        null);
                String t = view.getTitle();
                if (t != null && !t.trim().isEmpty()) {
                    titleView.setText(t.replace("| HCMUTE", "").trim());
                }
            }
        });

        lmsViewerWebView.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) -> {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                startActivity(i);
            } catch (Exception e) {
                Toast.makeText(MainActivity.this, "Không tải được tệp: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });

        backBtn.setOnClickListener(v -> {
            if (lmsViewerWebView != null && lmsViewerWebView.canGoBack()) {
                lmsViewerWebView.goBack();
            } else {
                lmsViewerDialog.dismiss();
            }
        });
        refreshBtn.setOnClickListener(v -> {
            if (lmsViewerWebView != null)
                lmsViewerWebView.reload();
        });
        extBtn.setOnClickListener(v -> {
            try {
                String current = (lmsViewerWebView != null && lmsViewerWebView.getUrl() != null)
                        ? lmsViewerWebView.getUrl()
                        : initialUrl;
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(current)));
            } catch (Exception e) {
                Toast.makeText(MainActivity.this, "Không mở được trình duyệt", Toast.LENGTH_SHORT).show();
            }
        });
        closeBtn.setOnClickListener(v -> lmsViewerDialog.dismiss());

        lmsViewerDialog.setOnDismissListener(d -> {
            if (lmsViewerWebView != null) {
                lmsViewerWebView.destroy();
                lmsViewerWebView = null;
            }
        });

        topBar.addView(backBtn);
        topBar.addView(titleView);
        topBar.addView(refreshBtn);
        topBar.addView(extBtn);
        topBar.addView(closeBtn);
        container.addView(topBar);
        container.addView(lmsViewerWebView);
        lmsViewerDialog.setContentView(container);
        lmsViewerDialog.show();
        lmsViewerWebView.loadUrl(initialUrl);
    }

    private SecretKey getOrCreateSecretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore");
        keyStore.load(null);
        if (keyStore.containsAlias(KEYSTORE_ALIAS)) {
            return (SecretKey) keyStore.getKey(KEYSTORE_ALIAS, null);
        }
        KeyGenerator keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build();
        keyGenerator.init(spec);
        return keyGenerator.generateKey();
    }

    private String encryptSecret(String plainText) {
        if (plainText == null || plainText.isEmpty())
            return "";
        try {
            SecretKey key = getOrCreateSecretKey();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            byte[] iv = cipher.getIV();
            byte[] encrypted = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(encrypted, Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    private String decryptSecret(String stored) {
        if (stored == null || !stored.contains(":"))
            return "";
        try {
            String[] parts = stored.split(":", 2);
            byte[] iv = Base64.decode(parts[0], Base64.NO_WRAP);
            byte[] encrypted = Base64.decode(parts[1], Base64.NO_WRAP);
            SecretKey key = getOrCreateSecretKey();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] decrypted = cipher.doFinal(encrypted);
            return new String(decrypted, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private void saveCredentialsInternal(String username, String password, boolean remember) {
        SharedPreferences prefs = getSharedPreferences(PREF_AUTH, MODE_PRIVATE);
        if (!remember || username == null || username.trim().isEmpty()) {
            prefs.edit().clear().apply();
            return;
        }
        String encUser = encryptSecret(username.trim());
        String encPass = encryptSecret(password == null ? "" : password);
        if (!encUser.isEmpty()) {
            prefs.edit()
                    .putString(KEY_ENC_USER, encUser)
                    .putString(KEY_ENC_PASS, encPass)
                    .putBoolean(KEY_REMEMBER, true)
                    .apply();
        }
    }

    private void clearSavedCredentialsInternal() {
        getSharedPreferences(PREF_AUTH, MODE_PRIVATE).edit().clear().apply();
    }

    private String buildAutoFillScript(String username, String password) {
        String u = JSONObject.quote(username);
        String p = JSONObject.quote(password);
        return "(function(){"
                + "var tries=0;"
                + "var timer=setInterval(function(){"
                + "  tries++;"
                + "  if(tries>20){clearInterval(timer);return;}"
                + "  var passInput=document.querySelector('input[type=\"password\"]');"
                + "  if(!passInput)return;"
                + "  var userInput=document.querySelector('input[type=\"email\"], input[name*=\"user\" i], input[name*=\"email\" i], input[name*=\"account\" i], input[name*=\"mssv\" i], input[type=\"text\"]');"
                + "  if(!userInput)return;"
                + "  clearInterval(timer);"
                + "  var setter=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set;"
                + "  function setVal(el,val){setter.call(el,val);el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));}"
                + "  setVal(userInput," + u + ");"
                + "  setVal(passInput," + p + ");"
                + "  var hasCaptcha=!!document.querySelector('iframe[src*=\"recaptcha\"],iframe[src*=\"hcaptcha\"],iframe[src*=\"challenges.cloudflare\"],.g-recaptcha,.h-captcha,.cf-turnstile');"
                + "  if(hasCaptcha)return;"
                + "  var form=passInput.closest('form');"
                + "  var btn=(form && form.querySelector('button[type=\"submit\"], input[type=\"submit\"]')) || document.querySelector('button[type=\"submit\"]');"
                + "  if(btn){setTimeout(function(){btn.click();},350);}"
                + "},300);"
                + "})();";
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void openLoginPopup(String targetUrl, String autoUser, String autoPass) {
        if (loginDialog != null && loginDialog.isShowing()) {
            loginDialog.dismiss();
        }

        final boolean[] loginSuccessHandled = new boolean[] { false };
        final boolean[] autoFillInjected = new boolean[] { false };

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
                if (loginSuccessHandled[0])
                    return;
                if (url != null && url.contains("online.hcmute.edu.vn/student") && !url.contains("login")) {
                    loginSuccessHandled[0] = true;
                    CookieManager.getInstance().flush();
                    runOnUiThread(() -> {
                        if (loginDialog != null && loginDialog.isShowing()) {
                            loginDialog.dismiss();
                        }
                        webView.evaluateJavascript("if(window.onLoginCompleted) window.onLoginCompleted();", null);
                        Toast.makeText(MainActivity.this, "Đăng nhập thành công! Đang tự động đồng bộ...",
                                Toast.LENGTH_SHORT).show();
                        // Automatically start full sync right after login
                        startFullSyncInternal();
                    });
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                checkLoginSuccess(url);
                if (!loginSuccessHandled[0] && !autoFillInjected[0]
                        && autoUser != null && !autoUser.isEmpty()
                        && autoPass != null && !autoPass.isEmpty()
                        && url != null && url.contains("online.hcmute.edu.vn")
                        && !url.contains("/student")) {
                    autoFillInjected[0] = true;
                    view.evaluateJavascript(buildAutoFillScript(autoUser, autoPass), null);
                }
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
                    public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                        return false;
                    }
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
                        CalendarContract.Calendars.CONTENT_URI, projection, selection, null, null);
                if (cursor != null && cursor.moveToFirst()) {
                    return cursor.getLong(0);
                }
            } catch (Exception e) {
                e.printStackTrace();
            } finally {
                if (cursor != null)
                    cursor.close();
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
            if (reminderMinutes == null || eventId <= 0)
                return;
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
                if (startDate == null || endDate == null)
                    continue;

                ContentValues values = new ContentValues();
                values.put(CalendarContract.Events.CALENDAR_ID, calId);
                values.put(CalendarContract.Events.TITLE, title);
                values.put(CalendarContract.Events.EVENT_LOCATION, location);
                values.put(CalendarContract.Events.DESCRIPTION, desc);
                values.put(CalendarContract.Events.DTSTART, startDate.getTime());
                values.put(CalendarContract.Events.DTEND, endDate.getTime());
                values.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().getID());
                values.put(CalendarContract.Events.HAS_ALARM,
                        (reminderMinutes != null && reminderMinutes.length > 0) ? 1 : 0);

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
                if (ContextCompat.checkSelfPermission(MainActivity.this,
                        Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                    showToast("Chưa cấp quyền Lịch! Vui lòng cấp quyền trong Cài đặt.");
                    return;
                }
                int count = deleteEventsByTagInternal(APP_TKB_TAG);
                getSharedPreferences(PREF_NAME, MODE_PRIVATE).edit().remove(KEY_LAST_WEEK).apply();
                showToast(count > 0 ? "Đã xóa " + count + " lịch học do app đồng bộ."
                        : "Không có lịch học app nào để xóa.");
            });
        }

        @JavascriptInterface
        public void syncTKBWeekBatch(String eventsJson, String currentWeekKey) {
            runOnUiThread(() -> {
                if (ContextCompat.checkSelfPermission(MainActivity.this,
                        Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                    showToast("Chưa cấp quyền Lịch! Vui lòng cấp quyền trong Cài đặt.");
                    return;
                }
                try {
                    SharedPreferences prefs = getSharedPreferences(PREF_NAME, MODE_PRIVATE);
                    deleteEventsByTagInternal(APP_TKB_TAG);
                    // Remind 15 minutes before class
                    int inserted = insertEventsBatchInternal(eventsJson, APP_TKB_TAG, new int[] { 15 });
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
                if (ContextCompat.checkSelfPermission(MainActivity.this,
                        Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                    showToast("Chưa cấp quyền Lịch! Vui lòng cấp quyền trong Cài đặt.");
                    return;
                }
                int count = deleteEventsByTagInternal(APP_EXAM_TAG);
                showToast(count > 0 ? "Đã xóa " + count + " lịch thi do app đồng bộ."
                        : "Không có lịch thi app nào để xóa.");
            });
        }

        @JavascriptInterface
        public void syncExamBatch(String eventsJson) {
            runOnUiThread(() -> {
                if (ContextCompat.checkSelfPermission(MainActivity.this,
                        Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                    showToast("Chưa cấp quyền Lịch! Vui lòng cấp quyền trong Cài đặt.");
                    return;
                }
                try {
                    deleteEventsByTagInternal(APP_EXAM_TAG);
                    // Remind 1 day (1440 min) and 1 hour (60 min) before exam
                    int inserted = insertEventsBatchInternal(eventsJson, APP_EXAM_TAG, new int[] { 1440, 60 });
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
                hasAutoSyncedOnLaunch = false;
                lmsAutoLoginAttempted = false;
                lmsResultDelivered = false;
                cancelPageTimeout();
                clearSavedCredentialsInternal();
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
        public void saveCredentials(String username, String password, boolean remember) {
            saveCredentialsInternal(username, password, remember);
        }

        @JavascriptInterface
        public String getSavedCredentials() {
            try {
                SharedPreferences prefs = getSharedPreferences(PREF_AUTH, MODE_PRIVATE);
                boolean remember = prefs.getBoolean(KEY_REMEMBER, false);
                if (!remember)
                    return "";
                String user = decryptSecret(prefs.getString(KEY_ENC_USER, ""));
                String pass = decryptSecret(prefs.getString(KEY_ENC_PASS, ""));
                if (user.isEmpty())
                    return "";
                JSONObject obj = new JSONObject();
                obj.put("username", user);
                obj.put("password", pass);
                obj.put("remember", true);
                return obj.toString();
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void clearSavedCredentials() {
            clearSavedCredentialsInternal();
        }

        @JavascriptInterface
        public void loginWithCredentials(String url, String username, String password, boolean remember) {
            saveCredentialsInternal(username, password, remember);
            runOnUiThread(() -> openLoginPopup(url, username, password));
        }

        @JavascriptInterface
        public void openExternalUrl(String url) {
            if (url == null || url.trim().isEmpty())
                return;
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
                return "v1.4";
            }
        }

        @JavascriptInterface
        public void openSchoolLogin(String url) {
            runOnUiThread(() -> openLoginPopup(url, null, null));
        }

        @JavascriptInterface
        public void openLmsLogin(String url) {
            runOnUiThread(() -> openLmsLoginPopup(url));
        }

        @JavascriptInterface
        public void openLmsPage(String url, String title) {
            runOnUiThread(() -> openLmsViewerDialog(url, title));
        }

        @JavascriptInterface
        public void syncLmsOnly() {
            syncLmsOnlyInternal();
        }

        @JavascriptInterface
        public void startFullSync() {
            startFullSyncInternal();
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
                    while ((line = br.readLine()) != null)
                        sb.append(line);
                    br.close();

                    JSONObject obj = new JSONObject(sb.toString());
                    int latestCode = obj.getInt("versionCode");
                    String latestName = obj.optString("versionName", String.valueOf(latestCode));
                    String apkUrl = obj.getString("apkUrl");
                    String changelog = obj.optString("changelog", "Có bản cập nhật mới.");

                    long currentCode = getCurrentVersionCode();

                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed())
                            return;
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
                            Toast.makeText(MainActivity.this, "Bạn đang dùng bản mới nhất (" + getAppVersion() + ")!",
                                    Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (Exception e) {
                    if (manual) {
                        runOnUiThread(() -> Toast
                                .makeText(MainActivity.this, "Không kiểm tra được cập nhật", Toast.LENGTH_SHORT)
                                .show());
                    }
                }
            }).start();
        }

        @JavascriptInterface
        public void addCalendarEvent(String title, String location, String description, String dateStr,
                String startTime, String endTime) {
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
        if (bgSyncWebView != null) {
            try {
                bgSyncWebView.loadUrl("about:blank");
                bgSyncWebView.clearHistory();
            } catch (Exception ignored) {
            }
        }
        if (loginDialog != null && loginDialog.isShowing()) {
            loginDialog.dismiss();
        }
        if (lmsViewerDialog != null && lmsViewerDialog.isShowing()) {
            lmsViewerDialog.dismiss();
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (lmsViewerDialog != null && lmsViewerDialog.isShowing()) {
            if (lmsViewerWebView != null && lmsViewerWebView.canGoBack()) {
                lmsViewerWebView.goBack();
            } else {
                lmsViewerDialog.dismiss();
            }
        } else if (loginDialog != null && loginDialog.isShowing()) {
            loginDialog.dismiss();
        } else if (webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}