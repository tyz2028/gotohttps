package com.example.remoterelay;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

/**
 * 安卓控制端：一个可配置地址的 WebView 壳，加载托管在中继服务器上的浏览器主控端页面。
 * 首次打开让用户输入主控端地址并保存到本地，之后直接进入，便于分发同一个 APK 给不同服务器。
 */
public class MainActivity extends Activity {
    private static final String PREF = "relay";
    private static final String KEY_URL = "controller_url";
    private static final String DEFAULT_URL = "https://yc.angid.eu.org/";

    private SharedPreferences prefs;
    private WebView web;
    private LinearLayout setup;
    private EditText urlInput;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREF, Context.MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0e1116"));
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setup = new LinearLayout(this);
        setup.setOrientation(LinearLayout.VERTICAL);
        setup.setPadding(40, 80, 40, 40);
        urlInput = new EditText(this);
        urlInput.setHint("主控端地址，例如 https://your-host.com/relay/web/index.html");
        urlInput.setText(prefs.getString(KEY_URL, DEFAULT_URL));
        urlInput.setSingleLine(true);
        Button go = new Button(this);
        go.setText("打开控制端");
        go.setOnClickListener(v -> {
            String url = urlInput.getText().toString().trim();
            if (!url.startsWith("https://")) {
                Toast.makeText(this, "请使用 https 地址", Toast.LENGTH_SHORT).show();
                return;
            }
            prefs.edit().putString(KEY_URL, url).apply();
            openWeb(url);
        });
        setup.addView(urlInput);
        setup.addView(go);

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());

        root.addView(setup, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(web, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        String saved = prefs.getString(KEY_URL, DEFAULT_URL);
        if (saved.startsWith("https://")) {
            openWeb(saved);
        } else {
            web.setVisibility(android.view.View.GONE);
        }
    }

    private void openWeb(String url) {
        setup.setVisibility(android.view.View.GONE);
        web.setVisibility(android.view.View.VISIBLE);
        web.loadUrl(url);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack() && web.getVisibility() == android.view.View.VISIBLE) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
