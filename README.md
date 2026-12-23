# TVBox-X

TVBox（基于 q215613905/TVBoxOS）定制版，聚焦直播与播放体验：

- **NANOJS**：nanoTV apiVersion 3 JS 直播源宿主（如 ysp-20261201.js），直播地址可直接填 JS 脚本地址
- **去区间片头**：标记片头结束点后自动跳过；片尾自动下一集
- **网页直播**：WebView 加载网页，自动寻找 video 并全屏（WebLiveActivity，当前无入口，休眠）
- 支持 m3u / txt / TVBox JSON / JS 脚本 直播源

## 源码

完整源码在 [`source` 分支](https://github.com/andrownzfz-momo/TVBox-X/tree/source)（上游 89ec1b7 + 本版改动）。

## 下载

见 [Releases](https://github.com/andrownzfz-momo/TVBox-X/releases)。
