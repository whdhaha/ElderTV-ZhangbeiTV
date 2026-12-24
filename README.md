# 长辈电视 · ElderTV

> 给老人用的超简化安卓电视桌面：**只有电视直播**，一屏 10 台，超大图标和大字，遥控器数字键一键选台，开机自启、可随时切回原系统。不刷机、不替换原系统、不含点播与视频通话。

![长辈电视图标](https://github.com/whdhaha/ElderTV-ZhangbeiTV/releases/download/v5.45/icon.png)

![长辈电视首页](https://github.com/whdhaha/ElderTV-ZhangbeiTV/releases/download/v5.45/home-v5.33.png)

![选中发光细节](https://github.com/whdhaha/ElderTV-ZhangbeiTV/releases/download/v5.45/focus-glow-detail.png)

## 直接下载安装包

**[下载 长辈电视 v5.45 安装包（ElderTV-v5.45.apk）](https://github.com/whdhaha/ElderTV-ZhangbeiTV/releases/download/v5.45/ElderTV-v5.45.apk)**（约 5.6 MB）

| 项目 | 内容 |
|------|------|
| 当前版本 | **v5.45**（versionCode 52） |
| 包名 | `com.eldertv.launcher` |
| 适用系统 | Android 5.0+（minSdk 21 / targetSdk 34），安卓电视 / 机顶盒 / 安卓平板 |
| 安装包文件 | `ElderTV-v5.45.apk`（即长辈电视-老年电视系统-v5.45.apk） |
| 安装包 MD5 | `dec0e232a8435e49417357982d945bb9` |
| 签名 SHA256 | `C5:84:B6:76:E8:82:C3:C8:EC:AE:67:95:ED:1E:2C:8E:FB:C2:37:EB:62:BC:D7:89:F8:66:E7:78:01:9C:77:BD` |

完整版本历史见 [发布包/CHANGELOG.md](发布包/CHANGELOG.md)，本次更新说明见 [发布包/RELEASE_NOTES_v5.45.md](发布包/RELEASE_NOTES_v5.45.md)。

## 给长辈用：三步装好

1. **下载 APK**：点上方直链下载，拷进 U 盘；或由家人远程协助下载后发送。
2. **装到电视/盒子**：U 盘插到电视，用文件管理器打开 APK。首次如提示「禁止安装未知来源」，到 系统设置 → 安全 → 打开「未知来源安装」。
3. **按数字键看电视**：装好后自动进入首页，按 `1`～`9` 直接选台，`1` 再按 `0` 是第 10 台；按遥控器 Home 键可随时回到原系统。

> **覆盖升级不用重装**：从任意旧版直接覆盖安装即可（同签名），频道、备用线路和设置全部保留。
> **开机自启**：默认开启；部分国产电视/盒子需在系统「自启动管理」中允许本应用自启。

## 默认频道（一屏 10 台，没有第 11 台）

| 数字键 | 频道 |
|--------|------|
| 1 ~ 8 | 中央一套 ~ 中央八套 |
| 9 | 辽宁卫视 |
| 10 | 湖南卫视（先按 `1` 再按 `0`） |

3 列圆角磨砂白卡，大数字居中紧贴两行频道文字，字号用 `dp`，不受电视系统大字体缩放影响。新春红色动态背景，底部与两侧牡丹摇曳、烟花上冲绽放；选中卡片亮金边框 + 柔光外发光 + 浮起阴影。日期下方显示城市与实时天气（默认沈阳，可在设置页改）。

## 遥控器操作

| 按键 | 功能 |
|------|------|
| 数字键 1-9 | 直接打开第 N 个频道 |
| 数字键 1 再按 0 | 打开第 10 台湖南卫视 |
| 方向键 ↑ ↓ ← → | 移动焦点（播放时 ← → 切上下台） |
| 确定键（OK） / 点击频道 | 打开选中的频道 |
| 返回键 | 播放中回到频道列表 |
| 菜单键 / 右上角设置按钮 | 打开设置 |

进入首页约 8 秒后有语音提示「你好呀，请按遥控器上的数字1到9选台」，此后停留首页每 20 分钟提醒一次；进入频道立即停止，静音时自动跳过。

## 核心能力

- **全自动检测与换源（默认开启，长辈无需操作）**：打不开、无反应、卡顿时后台自动探测、严格同台匹配（央视按编号锁定，排除广告/购物/地方台/5+/8K）、切换并重播；「M3U 索引 + 视频分片」双重验证，拦截点播录像与假活线路；低并发按服务器分组探测，失败时并发重扫公开源库。
- **弱网省流量**：主线路低码率 CDN，ExoPlayer 限制最高 1.5 Mbps、缓冲目标 12 秒 / 4 MB，约 500 KB/s 即可稳定观看；央视 2/3/7/8 备有低码率备用池。
- **音量增强**：播放链路安全增益 +8 dB 与软限幅，央视等音量偏小频道更清楚，不破音。
- **远程自动更新**：设置页首次授权后，异地自动检查、下载、校验 MD5、安装；首页不加任何按钮。
- **打开软件三选一**：设置页底部可切换「首页选台 / 中央一套 / 上次频道」，按遥控器 Home 键可回原系统。
- **加台与管理**：设置页支持多源库并发搜索与真播检测、一键添加、M3U 导入、手动编辑（默认收起，防止长辈误改）、城市天气设置；异常时在设置页底部显示崩溃诊断信息。

## 设置页（家人维护用，长辈平时无需进入）

**① 搜索并一键添加频道**：输入频道名自动搜索多个公开源库、逐条真播检测，一键写入可用线路。

![设置页-添加频道](https://github.com/whdhaha/ElderTV-ZhangbeiTV/releases/download/v5.45/settings-add-channel.png)

**② 开机自启与固定底栏**：开机自动打开、打开软件后直接进入（首页选台 / 中央一套 / 上次频道）、保存 / 恢复默认 / 回到原系统始终固定在底部。

![设置页-开机启动](https://github.com/whdhaha/ElderTV-ZhangbeiTV/releases/download/v5.45/settings-boot.png)


## 源码构建

标准 Android Gradle 工程（Java + Gradle 8.2 + JDK 17 + Android SDK 34），根目录即工程目录。

签名口令不写在代码中，构建前二选一配置：

- **环境变量**：`ELDERTV_STORE_PASSWORD`、`ELDERTV_KEY_PASSWORD`
- **本机 `local.properties`**（已 gitignore）：

```properties
eldertv.storePassword=你的密钥库口令
eldertv.keyPassword=你的别名口令
```

将签名私钥 `eldertv.jks` 放在工程目录（不要提交到公开仓库），然后执行：

```bash
gradle assembleRelease --offline
```

产物位于 `app/build/outputs/apk/release/app-release.apk`。

> **安全提示**：`eldertv.jks` 与 `local.properties` 已在 `.gitignore` 中排除，从未上传本仓库。后续更新必须使用同一签名才能覆盖安装不丢设置。
