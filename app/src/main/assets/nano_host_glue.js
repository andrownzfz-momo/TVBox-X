(function (g) {
    "use strict";

    // ---- 回调注册表：JS 函数 → id，Java 经 __nanoFire* 触发 ----
    var cbSeq = 0;
    var cbMap = new Map();
    g.__cbAdd = function (fn) { cbMap.set(++cbSeq, fn); return String(cbSeq); };
    g.__cbGet = function (id) { return cbMap.get(Number(id)); };

    function errJson(e) {
        var message = e && e.message ? String(e.message) : String(e);
        var status = e && typeof e.status === "number" ? e.status : 502;
        return JSON.stringify({ __error: message, __status: status });
    }

    // ---- host 对象（传给脚本的 start/resolve 等）----
    var host = {
        now: function () { return __nativeNow(); },
        log: function () {
            var parts = [];
            for (var i = 0; i < arguments.length; i++) parts.push(String(arguments[i]));
            __nativeLog(parts.join(" "));
        },
        randomHex: function (n) { return __nativeRandomHex(n | 0); },
        http: {
            request: function (request) {
                return new Promise(function (resolve, reject) {
                    var cbId = __cbAdd(function (responseJSON) {
                        var response;
                        try { response = JSON.parse(responseJSON); } catch (_) { response = null; }
                        if (!response || typeof response !== "object") {
                            reject(new Error("宿主返回了无效网络响应"));
                            return;
                        }
                        if (response.__httpError) {
                            reject(new Error(String(response.__httpError)));
                            return;
                        }
                        resolve(response);
                    });
                    try {
                        __nativeHttp(JSON.stringify(request), cbId);
                    } catch (e) {
                        reject(e instanceof Error ? e : new Error(String(e)));
                    }
                });
            },
        },
        scheduler: {
            every: function (name, ms, fn) {
                cbMap.set("timer:" + name, fn);
                __nativeEvery(String(name), Number(ms) | 0);
            },
            cancel: function (name) {
                cbMap.delete("timer:" + name);
                __nativeCancelEvery(String(name));
            },
            sleep: function (ms) {
                return new Promise(function (resolve) {
                    var cbId = __cbAdd(resolve);
                    __nativeSetTimeout(cbId, Math.max(0, Number(ms) | 0));
                });
            },
        },
        storage: {
            get: function (key) { return __nativeStorageGet(String(key)); },
            set: function (key, value) {
                __nativeStorageSet(String(key), JSON.stringify(value === undefined ? null : value));
            },
        },
        crypto: {
            digest: function (alg, data) { return __nativeDigest(String(alg), data); },
            seal: function (options) { return __nativeSeal(JSON.stringify(options || {})); },
            open: function (options) { return __nativeOpen(JSON.stringify(options || {})); },
            rsaEncrypt: function (options) { return __nativeRsaEncrypt(JSON.stringify(options || {})); },
            gzip: function (data) { return __nativeGzip(data); },
            gunzip: function (data) { return __nativeGunzip(data); },
        },
        bytes: {
            convert: function (data, from, to) {
                return __nativeBytesConvert(data, String(from), String(to));
            },
        },
        media: {
            openHLS: function (options) {
                var refresh = options && typeof options.refresh === "function" ? options.refresh : null;
                var rest = {};
                if (options && typeof options === "object") {
                    for (var k in options) {
                        if (Object.prototype.hasOwnProperty.call(options, k) && k !== "refresh") {
                            rest[k] = options[k];
                        }
                    }
                }
                var refreshId = refresh ? __cbAdd(refresh) : "";
                var opened = JSON.parse(__nativeMediaOpen(JSON.stringify(rest), refreshId));
                if (opened && opened.__error) throw new Error(String(opened.__error));
                return opened;
            },
            isOpen: function (sessionID) { return __nativeMediaIsOpen(String(sessionID)); },
            close: function (sessionID) { __nativeMediaClose(String(sessionID)); },
        },
    };
    g.__nanoHost = host;

    // v1 兼容：脚本直接调用 native.http(JSON, cb) / native.randomHex / native.log
    g.__nanoNative = {
        http: function (requestJSON, callback) {
            var cbId = __cbAdd(callback);
            __nativeHttp(String(requestJSON), cbId);
        },
        randomHex: function (n) { return __nativeRandomHex(n | 0); },
        log: function (message) { __nativeLog(String(message)); },
    };
    // BK 等模块以裸标识符访问 native
    try { g.native = g.__nanoNative; } catch (_) { }

    // ---- Java → JS 一次性调用 ----
    function requireService() {
        if (typeof g.nanoService === "undefined" || !g.nanoService) throw new Error("脚本未注册 nanoService");
        return g.nanoService;
    }
    g.__nanoStart = function (awaitId) {
        try {
            var service = requireService();
            if (typeof service.start === "function") service.start(host);
            __done(awaitId, "{}");
        } catch (e) { __done(awaitId, errJson(e)); }
    };
    g.__nanoStop = function (awaitId) {
        try {
            if (typeof g.nanoService !== "undefined" && g.nanoService && typeof g.nanoService.stop === "function") {
                g.nanoService.stop(host);
            }
            __done(awaitId, "{}");
        } catch (e) { __done(awaitId, errJson(e)); }
    };
    g.__nanoChannels = function (awaitId) {
        Promise.resolve().then(function () { return requireService().channels(); }).then(
            function (list) { __done(awaitId, JSON.stringify(list == null ? [] : list)); },
            function (e) { __done(awaitId, errJson(e)); }
        );
    };
    g.__nanoResolve = function (awaitId, requestJSON) {
        Promise.resolve().then(function () {
            return requireService().resolve(JSON.parse(requestJSON), host);
        }).then(
            function (result) { __done(awaitId, JSON.stringify(result == null ? {} : result)); },
            function (e) { __done(awaitId, errJson(e)); }
        );
    };
    // 触发一次性回调并等待 JSON 结果（媒体会话 refresh）
    g.__nanoInvoke = function (awaitId, cbId) {
        var fn = __cbGet(cbId);
        if (!fn) { __done(awaitId, JSON.stringify({ __error: "callback missing" })); return; }
        Promise.resolve().then(fn).then(
            function (result) { __done(awaitId, JSON.stringify(result == null ? {} : result)); },
            function (e) { __done(awaitId, errJson(e)); }
        );
    };
    // 触发一次性回调（网络完成/超时定时器），参数为 JSON 文本
    g.__nanoFireOnce = function (cbId, arg) {
        var fn = cbMap.get(Number(cbId));
        cbMap.delete(Number(cbId));
        if (!fn) return;
        Promise.resolve().then(function () { return fn(arg); }).catch(function (e) {
            __nativeLog("callback error: " + (e && e.message ? e.message : e));
        });
    };
    // 触发周期回调（scheduler.every）
    g.__nanoFireEvery = function (cbId) {
        var fn = cbMap.get(String(cbId));
        if (!fn) return;
        Promise.resolve().then(function () { return fn(); }).catch(function (e) {
            __nativeLog("scheduler error: " + (e && e.message ? e.message : e));
        });
    };
    g.__nanoMediaActivity = function (eventJSON) {
        try {
            var service = typeof g.nanoService !== "undefined" ? g.nanoService : null;
            if (service && typeof service.mediaActivity === "function") {
                service.mediaActivity(JSON.parse(eventJSON));
            }
        } catch (e) {
            __nativeLog("mediaActivity error: " + (e && e.message ? e.message : e));
        }
    };
})(globalThis);
