// TVBox-X WebView live: locate <video> and force fullscreen playback.
// Ported from hxh19950701/WebViewTvLive default_js_template.js, adapted for CrossWalk/system WebView.
// Placeholders replaced at injection time: %SELECTOR% %FS_BUTTON% %PLAY_CHECK%
var selector = '%SELECTOR%';
var enterFullscreenButton = '%FS_BUTTON%';
var playingCheckEnabled = %PLAY_CHECK%;

function wvt_log(msg) {
    try { console.log('[WVT] ' + msg); } catch (e) { }
}

function wvt_bridge(name) {
    try {
        if (window.main && typeof window.main[name] === 'function') {
            window.main[name].apply(window.main, Array.prototype.slice.call(arguments, 1));
            return true;
        }
    } catch (e) { }
    return false;
}

function wvt_reportVideoSize(video) {
    wvt_bridge('setVideoSize', video.videoWidth || 0, video.videoHeight || 0);
}

function wvt_onTimeUpdate(video) {
    var now = Date.now();
    if (now - (window.wvt_lastNotify || 0) >= 1000) {
        // live streams are often served muted/low volume by the page; force audible
        try {
            video.muted = false;
            video.defaultMuted = false;
            video.volume = 1;
        } catch (e) { }
        if (playingCheckEnabled) {
            wvt_bridge('notifyVideoPlaying');
            window.wvt_lastNotify = now;
        }
    }
}

function wvt_setupVideo(video) {
    if (video.wvt_setup) return;
    video.wvt_setup = true;
    try {
        video.autoplay = true;
        video.playsInline = true;
        video.style['object-fit'] = 'fill';
        video.style.width = '100%';
        video.style.height = '100%';
    } catch (e) { }

    wvt_bridge('schemeEnterFullscreen');
    if (!video.paused) {
        wvt_reportVideoSize(video);
    }

    video.addEventListener('play', function () {
        wvt_log('state PLAY');
        wvt_bridge('schemeEnterFullscreen');
        if (playingCheckEnabled) {
            wvt_bridge('notifyVideoPlaying');
            window.wvt_lastNotify = Date.now();
        }
    });
    video.addEventListener('pause', function () { wvt_log('state PAUSE'); });
    video.addEventListener('timeupdate', function () { wvt_onTimeUpdate(video); });
    video.addEventListener('error', function () { wvt_log('state ERROR'); });
    video.addEventListener('canplay', function () { wvt_reportVideoSize(video); });

    // page may have started playback before injection
    var p = null;
    try { p = video.play(); } catch (e) { }
    if (p && typeof p.catch === 'function') p.catch(function () { });
}

function wvt_setupNonVideo() {
    wvt_bridge('schemeEnterFullscreen');
}

function wvt_fullscreenVideo() {
    if (document.fullscreenElement) return;
    var el = window.wvt_video;
    if (!el || !document.documentElement.contains(el)) {
        wvt_log('fullscreen skipped: no video');
        return;
    }
    var btn = null;
    if (enterFullscreenButton && enterFullscreenButton !== '%FS_BUTTON%') {
        try { btn = document.querySelector(enterFullscreenButton); } catch (e) { }
    }
    if (btn) {
        wvt_log('clicking site fullscreen button');
        btn.click();
        return;
    }
    try {
        if (el.requestFullscreen) { el.requestFullscreen(); return; }
        if (el.webkitRequestFullscreen) { el.webkitRequestFullscreen(); return; }
        if (el.webkitEnterFullscreen) { el.webkitEnterFullscreen(); return; }
    } catch (e) { }
    wvt_log('fullscreen API unavailable');
}

function wvt_loop(counter) {
    if (window.wvt_video) {
        if (!document.documentElement.contains(window.wvt_video)) {
            wvt_log('video detached, reset');
            window.wvt_video = null;
            if (document.fullscreenElement) {
                try { document.exitFullscreen(); } catch (e) { }
            }
        }
    } else {
        var el = null;
        try { el = document.querySelector(selector); } catch (e) { }
        if (el) {
            window.wvt_video = el;
            wvt_log('found [' + selector + '] tag=' + el.tagName);
            if (el.tagName === 'VIDEO') wvt_setupVideo(el);
            else wvt_setupNonVideo(el);
        }
    }
    setTimeout(function () { wvt_loop(counter + 1); },
        document.fullscreenElement ? 5000 : 1000);
}

function wvt_main() {
    if (!selector || selector === '%SELECTOR%') {
        wvt_log('selector not configured, abort');
        return;
    }
    document.addEventListener('keydown', function (e) {
        if (e.key === 'f' || e.key === 'F') wvt_fullscreenVideo();
    });
    setTimeout(function () { wvt_loop(0); }, 500);
}

if (!window.wvt_injected) {
    window.wvt_injected = true;
    wvt_log('injected selector=' + selector + ' fsButton=' + enterFullscreenButton + ' playCheck=' + playingCheckEnabled);
    wvt_main();
} else {
    wvt_log('already injected');
}
