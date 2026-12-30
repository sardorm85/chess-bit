package uz.bit.chess;

import android.app.Activity;
import android.content.pm.ApplicationInfo;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** Показывает программу из файлов внутри APK. В интернет страница не выходит. */
public class MainActivity extends Activity {
    /** Адрес, который Google отвёл для файлов внутри приложений: звёзды хранятся за ним. */
    static final String HOST = "appassets.androidplatform.net";
    private WebView web;
    private Net net;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(47, 111, 228));
        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams p = getWindow().getAttributes();
            p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(p);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            /* экранная клавиатура не должна закрывать поле ввода */
            root.setOnApplyWindowInsetsListener((v, in) -> {
                Insets ime = in.getInsets(WindowInsets.Type.ime());
                v.setPadding(0, 0, 0, ime.bottom);
                return in;
            });
        }
        fullscreen();

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setTextZoom(100);
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) WebView.setWebContentsDebuggingEnabled(true);
        web.setWebViewClient(new Client());
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        net = new Net(this, web);
        web.addJavascriptInterface(net, "BitNative");
        web.loadUrl("https://" + HOST + "/index.html");
    }

    private class Client extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
            return !HOST.equals(r.getUrl().getHost());
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            String host = r.getUrl().getHost(), path = r.getUrl().getPath();
            if ("fonts.googleapis.com".equals(host)) path = "/fonts.css";
            else if (!HOST.equals(host)) return empty();
            if (path == null || !path.matches("/[A-Za-z0-9_-]+\\.[a-z0-9]+")) return empty();
            String ext = path.substring(path.lastIndexOf('.') + 1), type;
            switch (ext) {
                case "html": type = "text/html"; break;
                case "css": type = "text/css"; break;
                case "png": type = "image/png"; break;
                case "woff2": type = "font/woff2"; break;
                default: return empty();
            }
            try {
                boolean text = type.startsWith("text");
                WebResourceResponse a = new WebResourceResponse(type, text ? "utf-8" : null, getAssets().open("www" + path));
                Map<String, String> h = new HashMap<>();
                h.put("Access-Control-Allow-Origin", "*");
                a.setResponseHeaders(h);
                return a;
            } catch (IOException e) {
                return empty();
            }
        }

        private WebResourceResponse empty() {
            return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
        }
    }

    @SuppressWarnings("deprecation")
    private void fullscreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) fullscreen();
    }

    /** «Назад»: сначала возвращаемся в меню программы, из меню — сворачиваем (матч при этом не теряется). */
    @Override
    public void onBackPressed() {
        web.evaluateJavascript("!!(window.bitBack&&bitBack())", v -> {
            if (!"true".equals(v)) moveTaskToBack(true);
        });
    }

    @Override
    protected void onDestroy() {
        net.shutdown();
        web.destroy();
        super.onDestroy();
    }
}
