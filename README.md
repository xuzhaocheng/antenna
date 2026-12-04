# 天线 · Antenna

客厅电视上的 IPTV 直播客户端。为夏普 LCD-60MY7008A（海思 Hi3751 V600 / Android 4.4）定制，
只依赖系统 MediaPlayer，零第三方库，APK 约 80KB。

图标是一台带天线的老电视——名字也取自这里。

## 功能

- **直播**：读取 m3u 播放列表，遥控器频道键 / 方向键换台，数字键直跳
- **节目单**：XMLTV 解析，两栏面板（日期 / 节目），支持回看
- **信息卡**：当前节目 + 接下来，无节目单时也不塌陷
- **换台承接**：新频道在后台 preparse，旧频道继续播，就绪后再销毁旧实例接管
- **本地预缓冲代理**：起播前先攒 600KB~1.2MB，绕开 HiPlayer 的 12 秒 underrun
- **标清拉伸**：海思私有键 6009，让 4:3 频道放大铺满
- **局域网配置**：手机浏览器访问 http://<电视IP>:8899 改源、调顺序、开关拉伸

## 构建

```bash
export JAVA_HOME=<jdk17>
export PATH=$JAVA_HOME/bin:$PATH
echo "sdk.dir=<android-sdk>" > local.properties
gradle assembleRelease
```

- Gradle 7.6.2 / AGP 7.4.2 / compileSdk 33 / minSdk 19
- 签名用 debug key（自用侧载，不上架）

## 已知限制

- 海思的视频通道进程内唯一：任何 MediaPlayer 实例被销毁都会把正在出画的那一路一起关掉。
  所以换台只能"销毁旧的 → 接管新的"，中间有约 0.85 秒黑屏；预热 / 双实例并行都被这条限制否掉了。
- 没有 HEVC 声明，4K 频道是否可播未验证（prepare 能过，实际播放未测）。
