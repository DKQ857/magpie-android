# magpie for Android

把 [magpie](https://github.com/yetone/magpie) 搬到安卓上：**同一个 Go 核心，跑在 App 进程里**——`127.0.0.1:3425` 上的网关，`127.0.0.1:3430` 上的网页界面，用 WebView 打开。

> 这是 magpie 的安卓移植版，基于官方源码 v0.1.5507（MIT）。上游仓库：[yetone/magpie](https://github.com/yetone/magpie)。国内镜像：[gitee.com/authdkq/magpie-android](https://gitee.com/authdkq/magpie-android)。

<p align="center">
  <img src="docs/screenshots/providers.png" width="250">
  <img src="docs/screenshots/router.png" width="250">
  <img src="docs/screenshots/menu.png" width="250">
</p>

上面三张是在 **vivo V2203A（Android 14 / arm64-v8a）** 上装好后直接截的：供应商页、实时路由页（网关就写着 `127.0.0.1:3425`）、抽屉菜单。同一台机器上 `GET /v1/models` 拿到 `HTTP/1.0 200`。

## 下载

- GitHub：[Releases](https://github.com/DKQ857/magpie-android/releases)
- Gitee（国内）：[Releases](https://gitee.com/authdkq/magpie-android/releases)

两边都是同一个 `magpie-android-0.1.5511-arm64-v8a-debug.apk`（只含 arm64-v8a，debug 签名，约 79 MB）。侧装时 vivo / 小米这类系统会弹"外部来源应用，需身份验证"，得本人在手机上点一次继续安装再验指纹/密码，adb 注入的点击过不去。

这一版把 **Bun 1.4.2 一起打进了 APK**（`libbun.so`，86 MB，装完占 ~190 MB 存储）——不这样的话插件一装就报 `bun: permission denied`，因为安卓 10 起 App 私有目录里的文件不许执行。打进 native 库目录是唯一能执行的位置。

## 数据在哪，更新会不会冲掉

magpie 的全部数据在 App 私有目录里，`HOME` 就是 `/data/data/ai.usemagpie.android/files`：

- 供应商：`files/.config/magpie/providers.json`，装插件带进来的供应商在 `plugin-providers.json`
- 路由、网关设置：`files/.config/magpie/settings.json`
- 用量、会话记录：`files/.local/state/`
- 网页的 key：App 的 SharedPreferences（`web-key`）

**覆盖安装本身不动这些**：两个包用同一个签名证书（SHA-256 `507ea2f5…`）、`versionCode` 递增，系统走的是升级而不是卸载重装。真正会丢的情况只有两种——厂商安装器硬要求先卸载，或者上游那个把 `settings.json` 写成全零字节的崩溃 bug（`#1505`，0.1.5507 起会从 `.bak` 自愈）。

这一版加了三道保险：

- **每日快照**：启动时如果距上次超过 24 小时，把 `files/` 打包成 `magpie-backup-<时间>.zip`，留在 App 外部目录（更新不碰，卸载才删），保留最近 3 份。
- **更新前快照**：应用内点"下载并安装"时，先把当前数据同步打一份再交给安装器。
- **多一份能在卸载后活下来的**：Android 10 及以上，同一份 zip 还会写进 `Download/magpie/`，那是个用户可见目录，卸载也留着。

如果启动时发现数据整个不见了（`providers.json` 和 `settings.json` 都没有，或者都只剩几个字节），会先把最新快照解回去再启动 core。想手动翻备份，去文件管理器的 `Download/magpie/` 看；找回某个供应商配置就是解开 zip 取里面的 `.config/magpie/providers.json`。

## 切到后台还在服务

网关跑在 App 进程里，而 App 一进后台就会被安卓冻结——冻结的进程不处理任何请求，别的 App 打 `127.0.0.1:3425` 只能干等。这个版本为此做了三件事：

- **前台服务常驻**（`GatewayService`，`foregroundServiceType="specialUse"`）：有前台服务，进程才不会被当成"缓存进程"冻住。通知栏那条"网关在 127.0.0.1:3425 上运行"就是它，别划掉。
- **窗口没了网关还在**：划掉最近任务、按返回退出，只销毁 WebView，不停服务。要停就去点通知上的「停止」——这是唯一的开关。
- **申请电池优化白名单**：首次进页面会问一次"让网关在后台活着"，跳到系统页把 magpie 设为不受限制。

vivo / iQOO / 小米 / OPPO 还有各自更狠的一层，安装后要手动开：设置 › 电池 › 后台高耗电 里允许 magpie，设置 › 应用管理 › 权限管理 › 自启动 里打开 magpie。不开关掉，息屏十几分钟后照样会被厂商冻结。

**有一件事绕不过去**：在最近任务里把 magpie 的卡片划掉，国内 ROM（vivo 实测）会直接 kill 进程，连前台服务和 `START_STICKY` 都救不回来——这是 ROM 的"一键清理"，不是 App 的开关。想让网关一直在，就别划掉它；真要停，点通知上的「停止」。按返回键退出窗口、按 Home 回到桌面都不影响，网关照常在 3425 上应答。

## 应用内检测更新

App 自己会看新版本，**先查 Gitee、查不到才去 GitHub**——国内直连 `api.github.com` 经常几分钟不动。

- 启动时查一次，之后六小时内不重复查（避免每次切前台都发请求）。
- 发现更高版本就弹窗，显示版本号、更新内容和包大小，点了才下载；下载完交给系统 `PackageInstaller`，最后一步"安装"由你在系统弹窗里点。
- 点"稍后"只压一天——App 里没有手动"检查更新"按钮，永久跳过等于把这条路堵死。
- 侧载的 App 没有 `INSTALL_PACKAGES` 权限，**不可能静默安装**，这是安卓的硬限制，不是没做。首次还要给一次"允许安装未知来源"。
- 只认名字带 `arm64` 且以 `.apk` 结尾的资产，防止把源码包当安装包下下来。
- 网页里那个 `↑ 更新` 胶囊是上游给桌面版用的（下载对应平台包、替换自身），安卓上没法用，所以移植版启动时把它关掉了。

## 为什么不是"再打一个二进制"

安卓 10 起，App 私有目录里的文件不能执行（W^X），`magpie` 可执行文件放进 APK 也跑不起来。所以这里是另一条路：

```
┌────────────────────────── App 进程 ──────────────────────────┐
│  MainActivity (WebView)  ── HTTP ──►  127.0.0.1:3430 网页    │
│                                        │                     │
│                                        ▼                     │
│  magpiecore.aar (gomobile)  ──►  Go: 网关 127.0.0.1:3425     │
│                                   providers / 路由 / 用量     │
└──────────────────────────────────────────────────────────────┘
```

- `mobile/magpiecore`：Go 侧的桥。设好 `HOME`/XDG 到 App 私有目录，然后调用上游 `gui.StartWeb()`——就是 `magpie web` 启动的那一套（网关 + 网页 + 登录 key），返回带 `?k=` 的链接。
- `android-app`：Java 写的壳。WebView 打开那条链接，前台服务把进程留住，通知栏显示"网关在 127.0.0.1:3425 上运行"。

## 能用的

- Providers：添加、编辑、登录订阅、key、模型列表
- 网关本身：OpenAI Chat / Responses、Anthropic Messages、Gemini 四种协议互转，流式与工具调用都在
- 路由组、限额、用量统计、会话记录、方案（Profiles）、设置项
- 隐私脱敏、备份、WebDAV 同步这类纯 Go 的功能
- **插件（npm / bun 那类）**：APK 里带 Bun 1.4.2，跑在 App 进程里，`bun add` 能真的把包装下来。实测 `@magpie-community/opencode-workbuddy-auth` 9 秒装好，供应商直接出现在列表里
- **网页登录（Claude、ChatGPT、Kimi 这类订阅）**：登录页交给手机上的浏览器打开，登录完跳回 `127.0.0.1` 的回调，App 里跟着变成已登录

## 关于"登录供应商"

magpie 里有两类东西容易混：

- **要 Key 的**（Anthropic、OpenAI、Gemini、DeepSeek、火山方舟/豆包、硅基流动……）：没有网页登录这一步，去厂商控制台建一个 API Key，粘进「+ 添加供应商」里就行。火山方舟（豆包）还要给 Key 选 Coding Plan / Agent Plan / 按量付费，选错了会按量计费。
- **要网页登录的**（Claude Pro/Max、ChatGPT 订阅、Kimi、千问这类）：点「登录」会把授权页交出去。0.1.5511 及更早的版本这里什么都没发生——WebView 默认把 `window.open` 吞了，页面只能提示"浏览器拦截了登录页"。0.1.5512 起改成交给系统浏览器打开，回调再回到 App。

## 不能用的（安卓没有的东西）

| 上游功能 | 安卓上的情况 |
| --- | --- |
| Agents 页（改 Claude Code / Codex 等 90 多个 CLI 的配置） | 手机上没装这些 CLI，页面里是空的 |
| 插件里的原生依赖（编译 C++ 扩展、下载预编译 .node） | 能下载能解包，但 `node-gyp` 这类要整个 NDK 工具链，没戏 |
| 菜单栏 / 托盘 / 窗口控制、打开文件夹、系统钥匙串 | 没有；网页版本来就以 `webHost` 的空实现跑 |
| 自动更新、开机自启 | 没有；用应用内检测更新 + 系统安装包 |

一句话：**它是一个能被手机里别的 App 调用的本机 AI 网关 + 管理界面**，不是一个能在手机上跑 Claude Code 的东西。

## 构建

需要：Go 1.27+、Android NDK r28、JDK 17+、Android SDK Platform 34、Gradle 8.9（用仓库里的 wrapper 也行）。

```powershell
# 1. 把上游源码取下来，套上桥接包，绑定成 AAR
./scripts/build-core.ps1            # 或 ./scripts/build-core.sh

# 2. 打出 APK
./scripts/build-app.ps1             # 或 ./scripts/build-app.sh

# 产物
# android-app/app/build/outputs/apk/debug/app-debug.apk
```

`build-core` 会做这几件事（脚本里都有）：

```sh
git clone --depth 1 --branch v0.1.5507 https://github.com/yetone/magpie upstream
cp -r mobile/magpiecore upstream/mobile/
cd upstream && go get -tool golang.org/x/mobile/cmd/gobind
gomobile bind -target=android/arm64 -androidapi 24 -javapkg=aiusemagpie \
  -tags nogui -ldflags "-s -w" \
  -o ../android-app/app/libs/magpiecore.aar \
  github.com/yetone/magpie/mobile/magpiecore
```

两个关键点：

- `-tags nogui`：上游在 `GOOS=android` 时本来就加这个 tag，跳过 Wails/GTK，只留网页界面与 CLI。不加会把 Wails 编进来。
- `-javapkg=aiusemagpie`：gomobile 遇到带点的包名会拆错参数，这里用不带点的，Java 侧就是 `aiusemagpie.magpiecore.Magpiecore`。

还有一步是可选的：**把 Bun 放进 `android-app/app/src/main/jniLibs/arm64-v8a/libbun.so`**（就是上游 `internal/plugin/bun.go` 里那份 `bun-linux-aarch64-android` 的二进制，SHA-256 `a1c7e298…`，改名即可）。放了，`Core.bun()` 会把它的绝对路径交给 Go 侧设成 `MAGPIE_BUN`，插件就能装；不放，其余功能照旧，插件页会提示没有 Bun。`libbun.so` 体积 86 MB，仓库里不带，按上面的地址自己取。

## 目录

```
mobile/magpiecore/      Go 桥：Init(home, cache) / Start(addr, key) / Stop()
android-app/
  app/src/main/java/ai/usemagpie/android/
    MainActivity.java    WebView + 启动轮询 + 故障页
    Core.java            Go 核心的单例、网页 key、启动线程
    GatewayService.java  前台服务、通知
  app/src/main/res/xml/network_security_config.xml  只给 127.0.0.1 放行明文
scripts/                构建脚本
docs/how-it-works.md    细节与坑
```

## 使用

装好后打开 App，第一次启动会在 App 私有目录下建 `~/.config/magpie` 并起网关。在 **Providers** 里加模型，然后让手机里支持自定义 base URL 的 App 指向它。

网关的四个入口（都在 `127.0.0.1:3425`）：

| 协议 | base URL | 实际路径 |
| --- | --- | --- |
| OpenAI Chat | `http://127.0.0.1:3425/v1` | `/v1/chat/completions` |
| OpenAI Responses | `http://127.0.0.1:3425/v1` | `/v1/responses` |
| Anthropic Messages | `http://127.0.0.1:3425` | `/v1/messages` |
| Gemini | `http://127.0.0.1:3425` | `/v1beta/models/{model}:generateContent` |

key 随便填——网关不校验，真正用的是你在 Providers 里配的那份凭据。模型名填 `GET /v1/models` 列出来的那些。

### 接别的 App 时最容易踩的坑：明文 HTTP

`targetSdk >= 28` 的安卓 App 默认禁止 http，报 `CLEARTEXT communication to 127.0.0.1 not permitted`。回环地址也不例外。如果你的 App 要连它，manifest / 网络安全配置里得放行：

```xml
<!-- res/xml/network_security_config.xml，manifest 的 application 上引用它 -->
<network-security-config>
  <domain-config cleartextTrafficPermitted="true">
    <domain includeSubdomains="false">127.0.0.1</domain>
    <domain includeSubdomains="false">localhost</domain>
  </domain-config>
</network-security-config>
```

要是 App 里用的是 OkHttp / Ktor，这就是全部；用官方 OpenAI/Anthropic SDK 的话，把 base URL 覆盖成上面那张表里的值即可。

### 想让别的设备用同一个池子

`127.0.0.1` 是每台设备各自的，另一台手机填这个地址连的是它自己。真要多设备共用一台机器的池子，得让网关离开回环——上游用 `MAGPIE_ADDR=0.0.0.0:3425`，安卓壳目前写死回环，没开这个口子。而且网关**不校验 key**，开到局域网上等于同网段谁都能白用你的订阅，校园网/公共 Wi-Fi 尤其别这么做。

推荐的做法是每台手机各装一个（同一个 APK），各自登各自的。

网页的登录 key 存在 App 的 SharedPreferences 里（`MAGPIE_WEB_KEY`），重启后同一个 WebView 不用重新登录。

## 许可

MIT，见 [LICENSE](LICENSE)。上游版权归 [yetone](https://github.com/yetone)。改动清单见 [NOTICE.md](NOTICE.md)。
