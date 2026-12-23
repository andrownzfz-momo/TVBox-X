# TVBox-X v1.0.0 (java64) 发布说明

构建: 2026-12-22 · Gradle 7.5 · JDK 17 · package com.github.tvbox.osc.jun (versionCode 1, versionName 1.0.0)
产物: TVBox-X-v1.0.0-java64-release.apk (20.8 MB, arm64)
签名: tvbox-x-release.jks (alias tvboxx) · v1+v2+v3 签名方案已验证
证书 SHA-256: efd74df934709bb6de91161b46f116b3578255b5da35a2a52981ebee98b28dfa

## 本次包含的功能

1. NANOJS: nanoTV apiVersion 3 JS 直播源宿主
   - 直播地址可直接填 JS 脚本地址 (如 ysp-20261201.js), 自动识别
   - host 能力: http / crypto(digest,seal,open,rsa,gzip) / storage / scheduler / bytes / media(v1 桩)
2. 去区间片头: 片头按钮标记 (st), 播放自动跳过片头区间; 片尾 (et) 自动下一集
3. 直播源: m3u / txt / TVBox JSON / JS 脚本 均可
4. 网页直播 (WebLiveActivity, 当前无入口, 休眠): WebView 加载网页, 自动寻找 video 并全屏

## 安装

release 签名与设备上的 debug 签名不同, 覆盖安装前需卸载旧版:

    adb uninstall com.github.tvbox.osc.jun
    adb install TVBox-X-v1.0.0-java64-release.apk

(如需保留数据/直接覆盖, 可改用 debug keystore 重新签名。)

## 已知限制

- 仅 arm64 (java64 flavor); 32 位设备需 java32 构建
- 全量 assembleDebug 的 :pyramid 任务需要不存在的 Python 3.8 路径, 只用 python* flavor 时才会失败; 本 release 为 java64, 不受影响
- media.openHLS 为 v1 桩 (不起本地 HLS 代理), 短时效流由脚本重新 resolve
