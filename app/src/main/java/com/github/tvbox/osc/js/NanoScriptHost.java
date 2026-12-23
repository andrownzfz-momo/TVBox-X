package com.github.tvbox.osc.js;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import com.github.tvbox.osc.util.LOG;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.whl.quickjs.android.QuickJSLoader;
import com.whl.quickjs.wrapper.JSArray;
import com.whl.quickjs.wrapper.JSCallFunction;
import com.whl.quickjs.wrapper.JSObject;
import com.whl.quickjs.wrapper.QuickJSContext;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Dispatcher;
import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * nanoService 鍗忚锛坅piVersion 3锛夊涓汇€?
 *
 * <p>鍦ㄧ嫭绔?JS 绾跨▼涓婄敤 QuickJS 杩愯 nanoTV 鑴氭湰锛堝 ysp-live锛夛紝鎻愪緵鑴氭湰绾﹀畾鐨?host 鎺ュ彛锛?
 * http / crypto / storage / scheduler / bytes / media.openHLS / log / now / randomHex銆?
 *
 * <p>绾跨▼妯″瀷锛氭墍鏈?QuickJS 璁块棶閮藉彂鐢熷湪 jsExecutor 鍗曠嚎绋嬩笂锛涚綉缁溿€佸畾鏃跺櫒绛夊紓姝ユ搷浣?
 * 鐢?OkHttp / 璋冨害绾跨▼瀹屾垚鍚庡洖鎶?JS 绾跨▼瑙﹀彂鍥炶皟锛坵rapper 鍦?evaluate 鍚庤嚜鍔ㄦ车寰换鍔★紝
 * async/await 閾惧彲浠ヨ嚜鐒剁画璺戯級銆傛挱鏀惧櫒绾跨▼閫氳繃 resolve()/channels() 鎻愪氦璇锋眰骞堕樆濉炵瓑寰呯粨鏋溿€?
 *
 * <p>绉绘鑷?mytv-android 鐨?NanoScriptHost.kt锛堝弬鑰冨疄鐜帮級锛屽樊寮傦細
 * <ul>
 *   <li>media.* 涓?v1 妗╋細openHLS 鍙垎閰?sessionID锛屼笉璧锋湰鍦?HLS 浠ｇ悊锛?/li>
 *   <li>storage 鐢?SharedPreferences 鎸佷箙鍖栵紙鏇夸唬 JsRuntimeManager 鐨勬枃浠讹級锛?/li>
 *   <li>鍗忕▼ 鈫?ScheduledExecutorService銆?/li>
 * </ul>
 */
public class NanoScriptHost {

    private static final String TAG = "NanoJS:";
    public static final String GLUE_ASSET = "nano_host_glue.js";

    static {
        // App.onCreate 宸插垵濮嬪寲锛涙澶勫厹搴曪紙骞傜瓑锛夈€?
        try {
            QuickJSLoader.init();
        } catch (Throwable ignored) {
        }
    }

    private final String serviceId;
    private final Context appContext;
    private final ExecutorService jsExecutor;
    private final ScheduledExecutorService scheduler;

    private volatile QuickJSContext context;
    private volatile boolean stopped;

    private final Map<String, ScheduledFuture<?>> timerJobs = new ConcurrentHashMap<>();
    private final Map<String, AwaitSlot> awaitResults = new ConcurrentHashMap<>();
    private final AtomicLong callSeq = new AtomicLong();
    private final Map<String, JsonElement> storage = new ConcurrentHashMap<>();
    private final SharedPreferences prefs;

    private final Map<String, String> mediaSessions = new ConcurrentHashMap<>();
    private final AtomicLong mediaSeq = new AtomicLong();

    private volatile String externalEpgURL;

    private final OkHttpClient httpClient;

    private static final class AwaitSlot {
        final CountDownLatch latch = new CountDownLatch(1);
        volatile String value;
    }

    public NanoScriptHost(String serviceId, Context context) {
        this.serviceId = serviceId;
        this.appContext = context.getApplicationContext();
        this.prefs = appContext.getSharedPreferences("nano_js_storage", Context.MODE_PRIVATE);
        this.jsExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "js-service-" + serviceId);
            t.setDaemon(true);
            return t;
        });
        this.scheduler = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "js-sched-" + serviceId);
            t.setDaemon(true);
            return t;
        });
        Dispatcher dispatcher = new Dispatcher();
        dispatcher.setMaxRequests(128);
        dispatcher.setMaxRequestsPerHost(32);
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .dispatcher(dispatcher)
                .build();
    }

    private void log(String line) {
        LOG.i(TAG + serviceId + " " + line);
    }

    public String getExternalEpgURL() {
        return externalEpgURL;
    }

    // ==================== 鐢熷懡鍛ㄦ湡 ====================

    /** 鍔犺浇鑴氭湰骞惰皟鐢?nanoService.start(host)锛涘け璐ユ姏寮傚父锛堟秷鎭彲鐩存帴灞曠ず缁欑敤鎴凤級銆?*/
    public void loadAndStart(String script) {
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] failure = new String[1];
        jsExecutor.execute(() -> {
            try {
                QuickJSContext ctx = QuickJSContext.create();
                context = ctx;
                try {
                    ctx.setConsole(new QuickJSContext.Console() {
                        @Override
                        public void log(String s) {
                            log("console: " + s);
                        }

                        @Override
                        public void info(String s) {
                            log("console: " + s);
                        }

                        @Override
                        public void warn(String s) {
                            log("console.warn: " + s);
                        }

                        @Override
                        public void error(String s) {
                            log("console.error: " + s);
                        }
                    });
                } catch (Throwable ignored) {
                }
                registerBridges(ctx);
                ctx.evaluate(readAsset(GLUE_ASSET), "nano-host-glue.js");
                loadStorage();
                // 鐢ㄦ埛鑴氭湰鏀惧湪 glue 涔嬪悗璇勪及锛岄敊璇鍙峰搴旂敤鎴蜂唬鐮?
                ctx.evaluate(script, "service.js");
                loadExternalEpgURL(ctx);
                // start 鏄悓姝ヨ皟鐢紙濂戠害锛夛紝__done 鍦?evaluate 鍐呭悓姝ュ畬鎴愶紱
                // 涓嶈兘璧?callJsAwait锛歫sExecutor 鍗曠嚎绋嬮噷鍐嶆帓闃熶細姝婚攣
                AwaitSlot slot = new AwaitSlot();
                awaitResults.put("start", slot);
                ctx.evaluate("__nanoStart('start')");
                if (!slot.latch.await(15, TimeUnit.SECONDS)) {
                    failure[0] = "nanoService.start 瓒呮椂";
                } else {
                    String err = parseError(slot.value);
                    if (err != null) failure[0] = err;
                }
            } catch (Exception e) {
                failure[0] = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
                log("鍚姩澶辫触: " + failure[0]);
            } finally {
                awaitResults.remove("start");
                latch.countDown();
            }
        });
        try {
            if (!latch.await(45, TimeUnit.SECONDS)) {
                failure[0] = "鑴氭湰鍔犺浇瓒呮椂";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure[0] = "\u811a\u672c\u52a0\u8f7d\u88ab\u4e2d\u65ad";
        }
        if (failure[0] != null) throw new IllegalStateException(failure[0]);
    }

    private void loadExternalEpgURL(QuickJSContext ctx) {
        try {
            Object v = ctx.evaluate("JSON.stringify((typeof nanoService !== 'undefined' && nanoService && nanoService.manifest) ? nanoService.manifest : {})");
            if (!(v instanceof String)) return;
            JsonObject manifest = JsonParser.parseString((String) v).getAsJsonObject();
            JsonElement epg = manifest.get("externalXMLTV");
            if (epg != null && epg.isJsonArray() && epg.getAsJsonArray().size() > 0) {
                JsonElement first = epg.getAsJsonArray().get(0);
                if (first.isJsonPrimitive()) externalEpgURL = first.getAsString();
            }
        } catch (Exception e) {
            log("璇诲彇 manifest 澶辫触: " + e.getMessage());
        }
    }

    /** 鍋滄锛氶€氱煡鑴氭湰淇濆瓨鐘舵€侊紝鍙栨秷瀹氭椂鍣ㄥ苟閿€姣佷笂涓嬫枃銆?*/
    public void stop() {
        if (stopped) return;
        try {
            callJsAwait(callId -> "__nanoStop('" + callId + "')", 5_000);
        } catch (Throwable ignored) {
        }
        stopped = true;
        scheduler.shutdownNow();
        jsExecutor.execute(() -> {
            try {
                QuickJSContext ctx = context;
                if (ctx != null) ctx.destroy();
            } catch (Throwable e) {
                log("閿€姣?JS 涓婁笅鏂囧紓甯? " + e.getMessage());
            }
            context = null;
        });
        jsExecutor.shutdown();
    }

    // ==================== 鎾斁鍣ㄧ嚎绋嬭皟鐢?====================

    /** 棰戦亾鍒楄〃锛圝SON 鏁扮粍鏂囨湰锛夛紱澶辫触杩斿洖 null銆?*/
    public String channels() {
        return channels(15_000);
    }

    public String channels(long timeoutMs) {
        String result = callJsAwait(callId -> "__nanoChannels('" + callId + "')", timeoutMs);
        if (result == null) return null;
        String err = parseError(result);
        if (err != null) {
            log("channels 澶辫触: " + err);
            return null;
        }
        return result;
    }

    /** 瑙ｆ瀽鎾斁锛圝SON 鏂囨湰锛夛紝requestJSON 褰㈠ {"channelID":"cctv1","query":{...}}銆?*/
    public String resolve(String requestJSON) {
        return resolve(requestJSON, 30_000);
    }

    public String resolve(String requestJSON, long timeoutMs) {
        if (stopped) return null;
        String callId = "c" + callSeq.incrementAndGet();
        AwaitSlot slot = new AwaitSlot();
        awaitResults.put(callId, slot);
        jsExecutor.execute(() -> {
            QuickJSContext ctx = context;
            if (ctx == null) {
                completeAwait(callId, "{\"__error\":\"JS context destroyed\"}");
                return;
            }
            try {
                // 璇锋眰 JSON 缁忓叏灞€鍙橀噺浼犲叆锛岄伩鍏嶆嫾杩涜〃杈惧紡浜х敓杞箟闂
                ctx.setProperty(ctx.getGlobalObject(), "__req", requestJSON);
                ctx.evaluate("__nanoResolve('" + callId + "', __req)");
            } catch (Exception e) {
                completeAwait(callId, "{\"__error\":" + jsonString(msg(e, "JS 鎵ц寮傚父")) + "}");
            }
        });
        boolean ok;
        try {
            ok = slot.latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ok = false;
        }
        awaitResults.remove(callId);
        return ok ? slot.value : "{\"__error\":\"JS 璋冪敤瓒呮椂(" + timeoutMs + "ms)\"}";
    }

    /** 濯掍綋浼氳瘽 refresh 鍥炶皟锛堝獟浣撶嚎绋嬭皟鐢紝闃诲绛夊緟鑴氭湰杩斿洖锛夈€?*/
    public String invokeCallback(String cbId, long timeoutMs) {
        return callJsAwait(callId -> "__nanoInvoke('" + callId + "', '" + cbId + "')", timeoutMs);
    }

    public void emitMediaActivity(String eventJSON) {
        if (stopped) return;
        jsExecutor.execute(() -> {
            QuickJSContext ctx = context;
            if (ctx == null) return;
            try {
                ctx.setProperty(ctx.getGlobalObject(), "__evt", eventJSON);
                ctx.evaluate("__nanoMediaActivity(__evt)");
            } catch (Exception e) {
                log("mediaActivity 寮傚父: " + e.getMessage());
            }
        });
    }

    private void fireCallbackAsync(String cbId) {
        if (stopped) return;
        jsExecutor.execute(() -> {
            QuickJSContext ctx = context;
            if (ctx == null) return;
            try {
                ctx.setProperty(ctx.getGlobalObject(), "__cbId", cbId);
                ctx.evaluate("__nanoFireOnce(__cbId)");
            } catch (Exception e) {
                log("鍥炶皟瑙﹀彂寮傚父: " + e.getMessage());
            }
        });
    }

    private void fireCallbackAsync(String cbId, String argJSON) {
        if (stopped) return;
        jsExecutor.execute(() -> {
            QuickJSContext ctx = context;
            if (ctx == null) return;
            try {
                ctx.setProperty(ctx.getGlobalObject(), "__cbId", cbId);
                ctx.setProperty(ctx.getGlobalObject(), "__cbArg", argJSON);
                ctx.evaluate("__nanoFireOnce(__cbId, __cbArg)");
            } catch (Exception e) {
                log("鍥炶皟瑙﹀彂寮傚父: " + e.getMessage());
            }
        });
    }

    private void fireRecurringCallbackAsync(String cbId) {
        if (stopped) return;
        jsExecutor.execute(() -> {
            QuickJSContext ctx = context;
            if (ctx == null) return;
            try {
                ctx.setProperty(ctx.getGlobalObject(), "__cbId", cbId);
                ctx.evaluate("__nanoFireEvery(__cbId)");
            } catch (Exception e) {
                log("瀹氭椂鍣ㄨЕ鍙戝紓甯? " + e.getMessage());
            }
        });
    }

    // ==================== JS 璋冪敤鍩虹璁炬柦 ====================

    private interface ExprBuilder {
        String build(String callId);
    }

    private String callJsAwait(ExprBuilder builder, long timeoutMs) {
        if (stopped) return null;
        String callId = "c" + callSeq.incrementAndGet();
        AwaitSlot slot = new AwaitSlot();
        awaitResults.put(callId, slot);
        jsExecutor.execute(() -> {
            QuickJSContext ctx = context;
            if (ctx == null) {
                completeAwait(callId, "{\"__error\":\"JS \u4e0a\u4e0b\u6587\u5df2\u9500\u6bc1\"}");
                return;
            }
            try {
                ctx.evaluate(builder.build(callId));
            } catch (Exception e) {
                completeAwait(callId, "{\"__error\":" + jsonString(msg(e, "JS 鎵ц寮傚父")) + "}");
            }
        });
        boolean ok;
        try {
            ok = slot.latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ok = false;
        }
        awaitResults.remove(callId);
        return ok ? slot.value : "{\"__error\":\"JS 璋冪敤瓒呮椂(" + timeoutMs + "ms)\"}";
    }

    private static String msg(Exception e, String fallback) {
        return e.getMessage() != null ? e.getMessage() : fallback;
    }

    private static String jsonString(String value) {
        return new JsonPrimitive(value == null ? "" : value).toString();
    }

    private void completeAwait(String callId, String value) {
        AwaitSlot slot = awaitResults.get(callId);
        if (slot != null) {
            slot.value = value;
            slot.latch.countDown();
        }
    }

    /** {"__error":"...","__status":502} 鈫?閿欒鏂囨湰锛涙垚鍔熻繑鍥?null銆?*/
    private static String parseError(String result) {
        if (result == null) return "JS 璋冪敤澶辫触";
        try {
            JsonObject obj = JsonParser.parseString(result).getAsJsonObject();
            JsonElement err = obj.get("__error");
            if (err != null && err.isJsonPrimitive()) return err.getAsString();
        } catch (Exception ignored) {
        }
        return null;
    }

    // ==================== 妗ュ嚱鏁版敞鍐?====================

    private String readAsset(String name) throws IOException {
        try (InputStream in = appContext.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private void registerBridges(QuickJSContext ctx) {
        JSObject global = ctx.getGlobalObject();
        // 涓€娆℃€ц皟鐢ㄥ畬鎴愬洖璋冿細__done(awaitId, resultJSON)
        ctx.setProperty(global, "__done", (JSCallFunction) args -> {
            completeAwait(asString(arg(args, 0), ""), asString(arg(args, 1), "{}"));
            return null;
        });
        ctx.setProperty(global, "__nativeNow", (JSCallFunction) args -> System.currentTimeMillis());
        ctx.setProperty(global, "__nativeLog", (JSCallFunction) args -> {
            log("JS: " + asString(arg(args, 0), ""));
            return null;
        });
        ctx.setProperty(global, "__nativeRandomHex", (JSCallFunction) args -> {
            int count = coerceInt(arg(args, 0), 0, 1024);
            byte[] bytes = new byte[count];
            new SecureRandom().nextBytes(bytes);
            return toHex(bytes);
        });
        ctx.setProperty(global, "__nativeHttp", (JSCallFunction) args -> {
            String requestJSON = asString(arg(args, 0), "{}");
            Object cb = arg(args, 1);
            if (cb != null) dispatchHttp(requestJSON, asString(cb, ""));
            return null;
        });
        ctx.setProperty(global, "__nativeEvery", (JSCallFunction) args -> {
            scheduleRecurring(asString(arg(args, 0), ""), asLong(arg(args, 1), 0L));
            return null;
        });
        ctx.setProperty(global, "__nativeCancelEvery", (JSCallFunction) args -> {
            ScheduledFuture<?> f = timerJobs.remove(asString(arg(args, 0), ""));
            if (f != null) f.cancel(false);
            return null;
        });
        ctx.setProperty(global, "__nativeSetTimeout", (JSCallFunction) args -> {
            String cbId = asString(arg(args, 0), "");
            long ms = Math.max(0L, asLong(arg(args, 1), 0L));
            scheduler.schedule(() -> fireCallbackAsync(cbId), ms, TimeUnit.MILLISECONDS);
            return null;
        });
        ctx.setProperty(global, "__nativeStorageGet", (JSCallFunction) args -> {
            String key = asString(arg(args, 0), null);
            if (key == null) return null;
            JsonElement v = storage.get(key);
            return v == null || v.isJsonNull() ? (v == null ? null : "null") : v.toString();
        });
        ctx.setProperty(global, "__nativeStorageSet", (JSCallFunction) args -> {
            String key = asString(arg(args, 0), null);
            if (key == null) return null;
            String valueJSON = asString(arg(args, 1), "null");
            try {
                storage.put(key, JsonParser.parseString(valueJSON));
                persistStorage();
            } catch (Exception e) {
                log("storage.set 寮傚父: " + e.getMessage());
            }
            return null;
        });
        ctx.setProperty(global, "__nativeDigest", (JSCallFunction) args ->
                digest(asString(arg(args, 0), "sha256"), arg(args, 1)));
        ctx.setProperty(global, "__nativeSeal", (JSCallFunction) args ->
                cryptoSeal(asString(arg(args, 0), "")));
        ctx.setProperty(global, "__nativeOpen", (JSCallFunction) args ->
                cryptoOpen(asString(arg(args, 0), "")));
        ctx.setProperty(global, "__nativeRsaEncrypt", (JSCallFunction) args ->
                cryptoRsaEncrypt(asString(arg(args, 0), "")));
        ctx.setProperty(global, "__nativeGzip", (JSCallFunction) args -> {
            String data = asString(arg(args, 0), null);
            if (data == null) return "";
            return Base64.encodeToString(gzip(Base64.decode(data, Base64.DEFAULT)), Base64.NO_WRAP);
        });
        ctx.setProperty(global, "__nativeGunzip", (JSCallFunction) args -> {
            String data = asString(arg(args, 0), null);
            if (data == null) return "";
            return Base64.encodeToString(gunzip(Base64.decode(data, Base64.DEFAULT)), Base64.NO_WRAP);
        });
        ctx.setProperty(global, "__nativeBytesConvert", (JSCallFunction) args ->
                bytesConvert(arg(args, 0), asString(arg(args, 1), ""), asString(arg(args, 2), "")));
        ctx.setProperty(global, "__nativeMediaOpen", (JSCallFunction) args -> {
            String optionsJSON = asString(arg(args, 0), "{}");
            String refreshId = asString(arg(args, 1), "");
            return mediaOpen(optionsJSON, refreshId);
        });
        ctx.setProperty(global, "__nativeMediaIsOpen", (JSCallFunction) args ->
                mediaSessions.containsKey(asString(arg(args, 0), "")));
        ctx.setProperty(global, "__nativeMediaClose", (JSCallFunction) args -> {
            mediaSessions.remove(asString(arg(args, 0), ""));
            return null;
        });
    }

    // ---- JS 鍙傛暟宸ュ叿 ----

    private static Object arg(Object[] args, int index) {
        return args != null && index < args.length ? args[index] : null;
    }

    private static String asString(Object v, String fallback) {
        if (v == null) return fallback;
        if (v instanceof String) return (String) v;
        return String.valueOf(v);
    }

    private static int coerceInt(Object v, int min, int max) {
        int n = v instanceof Number ? ((Number) v).intValue() : 0;
        return Math.max(min, Math.min(max, n));
    }

    private static long asLong(Object v, long fallback) {
        return v instanceof Number ? ((Number) v).longValue() : fallback;
    }

    // ==================== 缃戠粶 ====================

    private void dispatchHttp(String requestJSON, String cbId) {
        try {
            JsonObject req = JsonParser.parseString(requestJSON).getAsJsonObject();
            String url = str(req, "url");
            if (url == null) throw new IOException("缂哄皯 url");
            String method = (str(req, "method") != null ? str(req, "method") : "GET").toUpperCase();

            Headers.Builder headersBuilder = new Headers.Builder();
            JsonElement headersEl = req.get("headers");
            if (headersEl != null && headersEl.isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : headersEl.getAsJsonObject().entrySet()) {
                    JsonElement v = e.getValue();
                    if (v != null && v.isJsonPrimitive()) headersBuilder.add(e.getKey(), v.getAsString());
                }
            }

            String bodyEncoding = str(req, "bodyEncoding");
            String rawBody = str(req, "body");
            byte[] bodyBytes = null;
            if (rawBody != null) {
                bodyBytes = "base64".equalsIgnoreCase(bodyEncoding)
                        ? Base64.decode(rawBody, Base64.DEFAULT)
                        : rawBody.getBytes(StandardCharsets.UTF_8);
            }

            Request.Builder rb = new Request.Builder().url(url).headers(headersBuilder.build());
            switch (method) {
                case "GET":
                    rb.get();
                    break;
                case "HEAD":
                    rb.head();
                    break;
                default: {
                    MediaType mediaType = null;
                    String ct = headersBuilder.get("Content-Type");
                    if (ct != null) mediaType = MediaType.parse(ct);
                    RequestBody body = RequestBody.create(mediaType, bodyBytes != null ? bodyBytes : new byte[0]);
                    switch (method) {
                        case "POST":
                            rb.post(body);
                            break;
                        case "PUT":
                            rb.put(body);
                            break;
                        case "PATCH":
                            rb.patch(body);
                            break;
                        case "DELETE":
                            rb.delete(body);
                            break;
                        default:
                            rb.method(method, body);
                    }
                }
            }
            Request request = rb.build();
            JsonElement timeoutEl = req.get("timeoutSeconds");
            Double timeoutSeconds = timeoutEl != null && timeoutEl.isJsonPrimitive() ? timeoutEl.getAsDouble() : null;
            OkHttpClient client = httpClient;
            if (timeoutSeconds != null && timeoutSeconds > 0) {
                client = httpClient.newBuilder()
                        .callTimeout(timeoutSeconds.longValue(), TimeUnit.SECONDS)
                        .build();
            }
            final String responseEncoding = str(req, "responseEncoding");
            client.newCall(request).enqueue(new Callback() {
                @Override
                public void onFailure(Call call, IOException e) {
                    JsonObject out = new JsonObject();
                    out.addProperty("ok", false);
                    out.addProperty("status", 0);
                    out.addProperty("error", e.getMessage() != null ? e.getMessage() : "缃戠粶璇锋眰澶辫触");
                    fireCallbackAsync(cbId, out.toString());
                }

                @Override
                public void onResponse(Call call, Response response) {
                    try (Response r = response) {
                        String bodyText;
                        if ("base64".equalsIgnoreCase(responseEncoding)) {
                            byte[] b = r.body() != null ? r.body().bytes() : new byte[0];
                            bodyText = Base64.encodeToString(b, Base64.NO_WRAP);
                        } else {
                            bodyText = r.body() != null ? r.body().string() : "";
                        }
                        JsonObject out = new JsonObject();
                        out.addProperty("ok", true);
                        out.addProperty("status", r.code());
                        JsonObject hs = new JsonObject();
                        Set<String> names = r.headers().names();
                        for (String name : names) hs.addProperty(name, r.headers().get(name));
                        out.add("headers", hs);
                        out.addProperty("body", bodyText);
                        fireCallbackAsync(cbId, out.toString());
                    } catch (Exception e) {
                        JsonObject out = new JsonObject();
                        out.addProperty("ok", false);
                        out.addProperty("status", 0);
                        out.addProperty("error", e.getMessage() != null ? e.getMessage() : "璇诲彇鍝嶅簲澶辫触");
                        fireCallbackAsync(cbId, out.toString());
                    }
                }
            });
        } catch (Exception e) {
            JsonObject out = new JsonObject();
            out.addProperty("ok", false);
            out.addProperty("status", 0);
            out.addProperty("error", e.getMessage() != null ? e.getMessage() : "\u8bf7\u6c42\u6784\u9020\u5931\u8d25");
            fireCallbackAsync(cbId, out.toString());
        }
    }

    private static String str(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : null;
    }

    // ==================== 瀹氭椂鍣?====================

    private void scheduleRecurring(String name, long intervalMs) {
        ScheduledFuture<?> old = timerJobs.remove(name);
        if (old != null) old.cancel(false);
        if (intervalMs <= 0) return;
        timerJobs.put(name, scheduler.scheduleAtFixedRate(() -> {
            if (!stopped) fireRecurringCallbackAsync("timer:" + name);
        }, intervalMs, intervalMs, TimeUnit.MILLISECONDS));
    }

    // ==================== 瀛樺偍 ====================

    private String storagePrefsKey() {
        return "store_" + serviceId;
    }

    private void loadStorage() {
        try {
            String text = prefs.getString(storagePrefsKey(), null);
            if (text == null || text.isEmpty()) return;
            JsonObject obj = JsonParser.parseString(text).getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
                storage.put(e.getKey(), e.getValue());
            }
        } catch (Exception e) {
            log("杞藉叆 storage 澶辫触: " + e.getMessage());
        }
    }

    private void persistStorage() {
        try {
            JsonObject obj = new JsonObject();
            for (Map.Entry<String, JsonElement> e : storage.entrySet()) obj.add(e.getKey(), e.getValue());
            prefs.edit().putString(storagePrefsKey(), obj.toString()).apply();
        } catch (Exception e) {
            log("鍐?storage 澶辫触: " + e.getMessage());
        }
    }

    // ==================== crypto / bytes ====================

    private String digest(String alg, Object data) {
        String algorithm;
        switch (alg.toLowerCase().replace("-", "")) {
            case "md5":
                algorithm = "MD5";
                break;
            case "sha1":
                algorithm = "SHA-1";
                break;
            case "sha256":
                algorithm = "SHA-256";
                break;
            case "sha384":
                algorithm = "SHA-384";
                break;
            case "sha512":
                algorithm = "SHA-512";
                break;
            default:
                throw new IllegalArgumentException("涓嶆敮鎸佺殑鎽樿绠楁硶: " + alg);
        }
        byte[] bytes;
        if (data == null) bytes = new byte[0];
        else if (data instanceof String) bytes = ((String) data).getBytes(StandardCharsets.UTF_8);
        else if (data instanceof JSArray) bytes = jsArrayToBytes((JSArray) data);
        else bytes = String.valueOf(data).getBytes(StandardCharsets.UTF_8);
        try {
            return toHex(MessageDigest.getInstance(algorithm).digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("鎽樿澶辫触: " + e.getMessage(), e);
        }
    }

    /** AES-256-GCM锛氬瘑鏂囨牸寮?= 12 瀛楄妭闅忔満 IV + 瀵嗘枃 + 16 瀛楄妭 tag锛屾暣浣?base64銆?*/
    private String cryptoSeal(String optionsJSON) {
        try {
            JsonObject options = JsonParser.parseString(optionsJSON).getAsJsonObject();
            byte[] key = Base64.decode(str(options, "key"), Base64.DEFAULT);
            byte[] data = Base64.decode(str(options, "data"), Base64.DEFAULT);
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(data);
            byte[] all = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(encrypted, 0, all, iv.length, encrypted.length);
            return Base64.encodeToString(all, Base64.NO_WRAP);
        } catch (Exception e) {
            throw new IllegalStateException("seal 澶辫触: " + e.getMessage(), e);
        }
    }

    private String cryptoOpen(String optionsJSON) {
        try {
            JsonObject options = JsonParser.parseString(optionsJSON).getAsJsonObject();
            byte[] key = Base64.decode(str(options, "key"), Base64.DEFAULT);
            byte[] data = Base64.decode(str(options, "data"), Base64.DEFAULT);
            if (data.length < 12 + 16) throw new IllegalArgumentException("AES-GCM \u6570\u636e\u957f\u5ea6\u4e0d\u6b63\u786e");
            byte[] iv = new byte[12];
            System.arraycopy(data, 0, iv, 0, 12);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] plain = cipher.doFinal(data, 12, data.length - 12);
            return Base64.encodeToString(plain, Base64.NO_WRAP);
        } catch (Exception e) {
            throw new IllegalStateException("open 澶辫触: " + e.getMessage(), e);
        }
    }

    private String cryptoRsaEncrypt(String optionsJSON) {
        try {
            JsonObject options = JsonParser.parseString(optionsJSON).getAsJsonObject();
            String publicKeyPEM = str(options, "publicKey");
            if (publicKeyPEM == null) throw new IllegalArgumentException("rsaEncrypt 缂哄皯 publicKey");
            publicKeyPEM = publicKeyPEM
                    .replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s", "");
            byte[] data = Base64.decode(str(options, "data"), Base64.DEFAULT);
            java.security.PublicKey publicKey = KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.decode(publicKeyPEM, Base64.DEFAULT)));
            Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            cipher.init(Cipher.ENCRYPT_MODE, publicKey);
            return Base64.encodeToString(cipher.doFinal(data), Base64.NO_WRAP);
        } catch (Exception e) {
            throw new IllegalStateException("rsaEncrypt 澶辫触: " + e.getMessage(), e);
        }
    }

    private static byte[] gzip(byte[] bytes) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
                gz.write(bytes);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] gunzip(byte[] bytes) {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 瀛楃涓?瀛楄妭鏁扮粍鍦?utf8 / hex / base64 缂栫爜闂磋浆鎹€?*/
    private String bytesConvert(Object data, String from, String to) {
        byte[] raw;
        if (data == null) {
            raw = new byte[0];
        } else if (data instanceof String) {
            String s = (String) data;
            switch (from.toLowerCase()) {
                case "utf8":
                    raw = s.getBytes(StandardCharsets.UTF_8);
                    break;
                case "hex":
                    raw = hexToBytes(s);
                    break;
                case "base64":
                    raw = Base64.decode(s, Base64.DEFAULT | Base64.URL_SAFE);
                    break;
                default:
                    throw new IllegalArgumentException("涓嶆敮鎸佺殑缂栫爜: " + from);
            }
        } else if (data instanceof JSArray) {
            raw = jsArrayToBytes((JSArray) data);
        } else {
            raw = String.valueOf(data).getBytes(StandardCharsets.UTF_8);
        }
        switch (to.toLowerCase()) {
            case "utf8":
                return new String(raw, StandardCharsets.UTF_8);
            case "hex":
                return toHex(raw);
            case "base64":
                return Base64.encodeToString(raw, Base64.NO_WRAP);
            default:
                throw new IllegalArgumentException("涓嶆敮鎸佺殑缂栫爜: " + to);
        }
    }

    private static byte[] jsArrayToBytes(JSArray array) {
        byte[] bytes = new byte[array.length()];
        for (int i = 0; i < array.length(); i++) {
            Object v = array.get(i);
            int n = v instanceof Number ? ((Number) v).intValue() : 0;
            bytes[i] = (byte) (n & 0xFF);
        }
        return bytes;
    }

    private static byte[] hexToBytes(String hex) {
        String text = hex.trim();
        if ((text.length() & 1) != 0) throw new IllegalArgumentException("hex \u957f\u5ea6\u4e0d\u6b63\u786e");
        byte[] out = new byte[text.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(text.charAt(i * 2), 16);
            int lo = Character.digit(text.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) throw new IllegalArgumentException("hex \u5185\u5bb9\u4e0d\u6b63\u786e");
            out[i] = (byte) ((hi << 4) + lo);
        }
        return out;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    // ==================== media锛坴1 妗╋級 ====================

    /**
     * v1 妗╋細鍙垎閰嶄細璇?ID锛屼笉璧锋湰鍦?HLS 浠ｇ悊銆傝剼鏈嬁鍒扮殑 sessionID 鍦?isOpen 妫€鏌ヤ腑淇濇寔鏈夋晥锛?
     * 鍒版湡鐢辫剼鏈嚜宸辩殑 expiresAt 閫昏緫瑙﹀彂閲嶆柊 resolve銆?
     */
    private String mediaOpen(String optionsJSON, String refreshId) {
        String sessionID = "m" + mediaSeq.incrementAndGet();
        mediaSessions.put(sessionID, optionsJSON != null ? optionsJSON : "{}");
        JsonObject out = new JsonObject();
        out.addProperty("sessionID", sessionID);
        return out.toString();
    }
}
