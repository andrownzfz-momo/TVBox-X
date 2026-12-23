package com.github.tvbox.osc.ui.activity;

import android.annotation.SuppressLint;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.ui.dialog.XWalkInitDialog;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.XWalkUtils;
import com.lzy.okgo.OkGo;
import com.orhanobut.hawk.Hawk;

import org.xwalk.core.XWalkNavigationHistory;
import org.xwalk.core.XWalkResourceClient;
import org.xwalk.core.XWalkSettings;
import org.xwalk.core.XWalkUIClient;
import org.xwalk.core.XWalkView;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * WebView live channel: loads a live-TV webpage, injects wvt_template.js,
 * finds the <video> tag and forces fullscreen playback.
 *
 * Entry: long-press the Home "live" button (see UserFragment).
 * Engine: CrossWalk XWalkView when the runtime is present, otherwise the
 * system WebView (same fallback chain used by PlayFragment).
 */
public class WebLiveActivity extends BaseActivity {

    public static final String EXTRA_URL = "url";
    private static final String DEFAULT_URL = "https://freetv.us.ci/";
    private static final String DEFAULT_SELECTOR = "video";
    private static final String JS_BRIDGE_NAME = "main";

    private FrameLayout webContainer;
    private FrameLayout customViewContainer;
    private ProgressBar webProgress;
    private LinearLayout urlBar;
    private EditText etUrl;
    private TextView tvTip;

    private XWalkView xwalkView;
    private WebView sysWebView;

    // fullscreen (onShowCustomView) state; callback type differs per engine
    private View customView;
    private Runnable onCustomViewHidden;

    private String targetUrl;
    private String selector = DEFAULT_SELECTOR;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_web_live;
    }

    @Override
    protected void init() {
        webContainer = findViewById(R.id.webContainer);
        customViewContainer = findViewById(R.id.customViewContainer);
        webProgress = findViewById(R.id.webProgress);
        urlBar = findViewById(R.id.urlBar);
        etUrl = findViewById(R.id.etUrl);
        tvTip = findViewById(R.id.tvTip);
        Button btnGo = findViewById(R.id.btnGo);

        targetUrl = resolveUrl();
        etUrl.setText(targetUrl);
        tvTip.setVisibility(View.VISIBLE);

        btnGo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String url = etUrl.getText().toString().trim();
                if (TextUtils.isEmpty(url)) {
                    Toast.makeText(mContext, "璇疯緭鍏ョ洿鎾綉椤靛湴鍧€", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    url = "https://" + url;
                }
                Hawk.put(HawkConfig.WEB_LIVE_URL, url);
                targetUrl = url;
                urlBar.setVisibility(View.GONE);
                tvTip.setVisibility(View.VISIBLE);
                loadUrl(url);
            }
        });

        initEngine();
    }

    private String resolveUrl() {
        String url = getIntent().getStringExtra(EXTRA_URL);
        if (TextUtils.isEmpty(url)) {
            url = Hawk.get(HawkConfig.WEB_LIVE_URL, DEFAULT_URL);
        }
        if (TextUtils.isEmpty(url)) {
            url = DEFAULT_URL;
        }
        return url;
    }

    /**
     * Prefer CrossWalk (project ships xwalk_shared_library aar); fall back to the
     * system WebView when the CrossWalk runtime is missing or incompatible.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private void initEngine() {
        XWalkUtils.tryUseXWalk(mContext, new XWalkUtils.XWalkState() {
            @Override
            public void success() {
                createXWalkView();
                loadUrl(targetUrl);
            }

            @Override
            public void fail() {
                Toast.makeText(mContext, "XWalkView涓嶅吋瀹癸紝宸叉浛鎹负绯荤粺鑷甫WebView", Toast.LENGTH_SHORT).show();
                createSysWebView();
                loadUrl(targetUrl);
            }

            @Override
            public void ignore() {
                // runtime not downloaded yet: offer the shared download dialog once
                if (XWalkUtils.apkHadDown(mContext)) {
                    createSysWebView();
                    loadUrl(targetUrl);
                    return;
                }
                showXWalkInitDialog();
            }
        });
    }

    private void showXWalkInitDialog() {
        try {
            new XWalkInitDialog(mContext)
                    .setOnListener(new XWalkInitDialog.OnListener() {
                        @Override
                        public void onchange() {
                            XWalkUtils.tryUseXWalk(mContext, new XWalkUtils.XWalkState() {
                                @Override
                                public void success() {
                                    createXWalkView();
                                    loadUrl(targetUrl);
                                }

                                @Override
                                public void fail() {
                                    createSysWebView();
                                    loadUrl(targetUrl);
                                }

                                @Override
                                public void ignore() {
                                    createSysWebView();
                                    loadUrl(targetUrl);
                                }
                            });
                        }
                    })
                    .show();
        } catch (Throwable th) {
            th.printStackTrace();
            createSysWebView();
            loadUrl(targetUrl);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void createXWalkView() {
        if (xwalkView != null || sysWebView != null) return;
        xwalkView = new XWalkView(mContext);
        XWalkSettings settings = xwalkView.getSettings();
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccess(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setDatabaseEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        xwalkView.setBackgroundColor(Color.BLACK);
        xwalkView.addJavascriptInterface(new JsBridge(), JS_BRIDGE_NAME);

        xwalkView.setResourceClient(new XWalkResourceClient(xwalkView) {
            @Override
            public void onLoadFinished(XWalkView view, String url) {
                super.onLoadFinished(view, url);
                onPageReady();
            }

            @Override
            public void onProgressChanged(XWalkView view, int progress) {
                updateProgress(progress);
            }
        });
        xwalkView.setUIClient(new XWalkUIClient(xwalkView) {
            @Override
            public void onShowCustomView(View view, org.xwalk.core.CustomViewCallback callback) {
                showCustomView(view, new Runnable() {
                    @Override
                    public void run() {
                        callback.onCustomViewHidden();
                    }
                });
            }

            @Override
            public void onHideCustomView() {
                hideCustomView();
            }
        });
        webContainer.addView(xwalkView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void createSysWebView() {
        if (xwalkView != null || sysWebView != null) return;
        sysWebView = new WebView(mContext);
        WebSettings settings = sysWebView.getSettings();
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccess(true);
        settings.setDatabaseEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setBlockNetworkImage(false);
        sysWebView.setBackgroundColor(Color.BLACK);
        sysWebView.addJavascriptInterface(new JsBridge(), JS_BRIDGE_NAME);

        sysWebView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                onPageReady();
            }
        });
        sysWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                showCustomView(view, new Runnable() {
                    @Override
                    public void run() {
                        callback.onCustomViewHidden();
                    }
                });
            }

            @Override
            public void onHideCustomView() {
                hideCustomView();
            }

            @Override
            public void onProgressChanged(WebView view, int progress) {
                updateProgress(progress);
            }
        });
        webContainer.addView(sysWebView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    private void loadUrl(final String url) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (xwalkView != null) {
                    xwalkView.loadUrl(url);
                } else if (sysWebView != null) {
                    sysWebView.loadUrl(url);
                } else {
                    tvTip.setText("WebView \u521d\u59cb\u5316\u5931\u8d25");
                }
            }
        });
    }

    private void updateProgress(final int progress) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (progress >= 100) {
                    webProgress.setVisibility(View.GONE);
                } else {
                    webProgress.setVisibility(View.VISIBLE);
                    webProgress.setProgress(progress);
                }
            }
        });
    }

    /** Page loaded: inject the video-finder template (re-injection is guarded inside). */
    private void onPageReady() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                tvTip.setVisibility(View.GONE);
                String tpl = readAssetText("wvt_template.js");
                if (TextUtils.isEmpty(tpl)) {
                    LOG.e("wvt_template.js missing");
                    return;
                }
                String js = tpl
                        .replace("%SELECTOR%", selector)
                        .replace("%FS_BUTTON%", "")
                        .replace("%PLAY_CHECK%", "true");
                evaluate(js);
            }
        });
    }

    private void evaluate(String js) {
        try {
            if (xwalkView != null) {
                xwalkView.evaluateJavascript(js, null);
            } else if (sysWebView != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                    sysWebView.evaluateJavascript(js, null);
                } else {
                    sysWebView.loadUrl("javascript:" + js);
                }
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
    }

    /** Asset reader that preserves newlines (BaseActivity.getAssetText strips them). */
    private String readAssetText(String name) {
        StringBuilder sb = new StringBuilder();
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(getAssets().open(name), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Throwable th) {
            th.printStackTrace();
        } finally {
            try {
                if (br != null) br.close();
            } catch (Throwable ignored) {
            }
        }
        return sb.toString();
    }

    private void showCustomView(View view, Runnable onHidden) {
        if (customView != null) {
            // already fullscreen: report back so the page can retry cleanly
            if (onHidden != null) onHidden.run();
            return;
        }
        customView = view;
        onCustomViewHidden = onHidden;
        webContainer.setVisibility(View.GONE);
        customViewContainer.setVisibility(View.VISIBLE);
        customViewContainer.addView(view, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        hideSysBar();
    }

    private void hideCustomView() {
        if (customView == null) return;
        customViewContainer.removeAllViews();
        customViewContainer.setVisibility(View.GONE);
        webContainer.setVisibility(View.VISIBLE);
        customView = null;
        Runnable cb = onCustomViewHidden;
        onCustomViewHidden = null;
        if (cb != null) {
            try {
                cb.run();
            } catch (Throwable th) {
                th.printStackTrace();
            }
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (customView != null) {
                hideCustomView();
                return true;
            }
            if (urlBar.getVisibility() == View.VISIBLE) {
                urlBar.setVisibility(View.GONE);
                return true;
            }
            if (sysWebView != null && sysWebView.canGoBack()) {
                sysWebView.goBack();
                return true;
            }
            if (xwalkView != null && xwalkView.getNavigationHistory().canGoBack()) {
                xwalkView.getNavigationHistory().navigate(XWalkNavigationHistory.Direction.BACKWARD, 1);
                return true;
            }
            // first back press reveals the URL bar instead of exiting
            if (tvTip.getVisibility() != View.VISIBLE) {
                urlBar.setVisibility(View.VISIBLE);
                etUrl.requestFocus();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (xwalkView != null) {
            xwalkView.onShow();
            xwalkView.resumeTimers();
        }
        if (sysWebView != null) sysWebView.onResume();
    }

    @Override
    protected void onPause() {
        if (xwalkView != null) {
            xwalkView.onHide();
            xwalkView.pauseTimers();
        }
        if (sysWebView != null) sysWebView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        hideCustomView();
        try {
            if (xwalkView != null) {
                xwalkView.removeJavascriptInterface(JS_BRIDGE_NAME);
                xwalkView.onDestroy();
                xwalkView = null;
            }
            if (sysWebView != null) {
                sysWebView.removeJavascriptInterface(JS_BRIDGE_NAME);
                sysWebView.stopLoading();
                sysWebView.loadUrl("about:blank");
                sysWebView.destroy();
                sysWebView = null;
            }
            webContainer.removeAllViews();
            customViewContainer.removeAllViews();
        } catch (Throwable th) {
            th.printStackTrace();
        }
        OkGo.getInstance().cancelTag("down_xwalk");
        super.onDestroy();
    }

    /** JS -> native bridge, registered as window.main (same contract as WebViewTvLive). */
    public class JsBridge {
        @android.webkit.JavascriptInterface
        public void schemeEnterFullscreen() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (customView == null) {
                        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                        hideSysBar();
                        urlBar.setVisibility(View.GONE);
                    }
                }
            });
        }

        @android.webkit.JavascriptInterface
        public void notifyVideoPlaying() {
            // hook point for future overlays; kept cheap because JS calls it 1/s
        }

        @android.webkit.JavascriptInterface
        public void setVideoSize(final int width, final int height) {
            LOG.i("video size " + width + "x" + height);
        }
    }
}
