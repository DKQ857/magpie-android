# 它到底怎么跑的，以及踩过的坑

## 一条路：进程内跑 `magpie web`

上游有四种形态：桌面窗口（Wails）、菜单栏、TUI、网页（`magpie web`）、CLI。安卓上能用的只有网页那一种，因为：

1. 安卓 10 起禁止执行 App 私有目录里的文件（W^X），`magpie` 二进制放进 APK 也 `exec` 不了；
2. Wails 的窗口要 GTK/WebView2/WebKitGTK，安卓上一个都没有；
3. 上游自己就让 `GOOS=android` 走 `-tags nogui`（Termux 那条路），网页界面和网关都在，只是没有窗口。

所以桥接包就三件事：把 `HOME` 和 XDG 指向 App 私有目录 → `gui.StartWeb(addr, version)` → 拿到 `http://127.0.0.1:3430/?k=<key>` 交给 WebView。

`StartWeb` 内部做了 `magpie web` 会做的全部：监听端口、起网关（`startBackend` → `serveGateway`）、生成/校验网页 key、装 `webHost` 的空实现（打开文件夹、剪贴板、面板这些在网页上本来就是空操作）。

## `Init`：安卓没有 `$HOME`

Go 在安卓上 `os.UserHomeDir()` 会退回 `/sdcard`（上游 `internal/appdir/env.go` 里专门写了这个坑），而 `/sdcard` 是 `MANAGE_EXTERNAL_STORAGE` 那套，普通 App 写不了，还会把 magpie 的配置散在存储卡上。所以：

```
HOME           = <filesDir>
XDG_CONFIG_HOME= <filesDir>/.config
XDG_CACHE_HOME = <cacheDir>
XDG_DATA_HOME  = <filesDir>/.local/share
XDG_STATE_HOME = <filesDir>/.local/state
TMPDIR         = <cacheDir>/tmp     # 否则 Go 的 os.TempDir 是 /tmp，安卓没有
PATH           = <filesDir>/bin     # 桌面登录 shell 借来的 PATH 在这里没有意义
```

之后 `appdir.CheckEnv()` 过一遍，保证 `HOME` 是绝对路径、指向存在的目录。

## key 与登录

`MAGPIE_WEB_KEY` 至少 16 个字符，是网页那把唯一的锁（拿到 key 就能改 magpie、看所有 provider 的 key）。App 第一次启动生成 16 字节随机 hex，存在 SharedPreferences，之后每次 `Start` 都传同一个：WebView 里的 cookie 就还有效，不用每次重新登录。

## 网络

- 网关与网页都只监听 `127.0.0.1`，安卓允许 App 监听回环。
- `network_security_config.xml` 只给 `127.0.0.1` / `localhost` 放行明文，其它域名仍旧只走 HTTPS（targetSdk 28+ 的默认）。
- WebView 里 `shouldOverrideUrlLoading`：`127.0.0.1` 留在 WebView 里，别的 http(s) 交给系统浏览器，`magpie://` 交回 App。
- 如果哪天把页面开到局域网（`--lan`），那条链接等于把管理权限扔到网上，别做。

## 后台

网关要在 App 退到后台时继续应答，所以有一个前台服务：

- `android:foregroundServiceType="specialUse"`，Android 14 强制要求 FGS 声明类型，`dataSync` 有 6 小时上限、还会被系统当成同步任务。
- 通知是常驻的低优先级，`START_STICKY`，系统杀了会重来一次。
- 用户划掉 App 时 `onDestroy` 停服务、`gui.Web.Close()` 会把网关的闲置会话落盘（上游 `stopServing`），下次启动不用重放整段对话。

## 真机跑起来之后（vivo V2203A / Android 14 / arm64-v8a）

装好打开，日志里第一行就是那条链接：

```
I magpie : page http://127.0.0.1:3430/?k=ca58… · gateway http://127.0.0.1:3425
```

实测过的几件事：

- 网关与页面都在 `127.0.0.1` 上监听（`/proc/net/tcp` 里 `0100007F:0D61`、`0100007F:0D66`，都属于 App 的 uid）。
- 从 App 外面（`adb shell`）向 `127.0.0.1:3425` 发 `GET /v1/models`，回 `HTTP/1.0 200` —— 说明网关不是只在 WebView 里自娱自乐，别的 App 也能调。
- `GatewayService` 是 `isForeground=true`、通知 channel `gateway` 已经挂上，切到别的页面进程还在（pid 不变）。
- 网页里的"供应商 / 路由 / 抽屉菜单"都能点，`127.0.0.1:3425` 那条网关地址是网页自己从后端读到的。

一个坑：vivo 侧装会弹"外部来源应用，需身份验证"，`adb shell input tap` 点得中按钮（按下态出来了）但过不了身份验证，必须本人在手机上点"继续安装"再验指纹/密码。装完就正常了，`adb install` 后续更新同一签名也能直接覆盖。

## gomobile 的两个坑

**1. `-javapkg` 不能带点。** 传 `-javapkg=ai.usemagpie` 时 gomobile 会把参数拆成 `ai` 和 `.usemagpie` 两段传给 gobind，报 `no exported names in the package ".usemagpie"`。用不带点的 `aiusemagpie`，Java 侧就是 `aiusemagpie.magpiecore.Magpiecore`。

**2. Go 1.27 起 gomobile 要求 gobind 在模块里。** 否则报 `gomobile bind requires golang.org/x/mobile in the current module`，解法是在上游克隆里执行一次：

```sh
go get -tool golang.org/x/mobile/cmd/gobind
```

这会给 `go.mod` 加一条 `tool` 指令。这也是本移植唯一改动上游自身文件的地方（构建脚本自动做）。

## 体积

- `libgojni.so` 不 strip 时 183 MB，`-ldflags "-s -w"` 之后 AAR 43 MB（AAR 里这个 .so 是 deflate 过的），而这 105 MB 的 .so 装进 APK 时默认**原样存放**——`useLegacyPackaging false` 意味着 native 库不压缩，直接 mmap。
- 所以 APK 一开始 105 MB。把 `packaging { jniLibs { useLegacyPackaging true } }`（manifest 里配 `extractNativeLibs="true"`）打开，.so 在包里 deflate，APK 掉到 **42.7 MB**；代价是装完要解出 105 MB 到 `lib/`，占用的存储反而更多。
- 顺手解决了 Gitee 发行版 100 MB 的附件上限（GitHub 那边是 2 GB，本来不受影响）。
- 只打 `arm64-v8a`。要给 x86_64 模拟器用：`-target=android/arm64,android/amd64`。
- AGP 的 `stripDebugSymbols` 对 `libgojni.so` 无能为力（它没有可剥的符号表），打包时原样保留。

## 中文路径

工程放在 `magpie移植` 这种非 ASCII 目录下，AGP 会直接拒绝（`Your project path contains non-ASCII characters`）。两个选择：挪到英文路径，或者在 `gradle.properties` 里写 `android.overridePathCheck=true`（本仓库默认写了，javac/aapt2 在 Windows 11 上读得了中文路径）。

## 上游还能改得更好的地方

- `webHost` 在安卓上其实可以更像一个 App：`ChooseFolder` 换成 SAF 选择器、`Copy` 接剪贴板。
- 文件选择（导入备份、导入 key 文件）现在走不了 `<input type=file>`，要加 `WebChromeClient.onShowFileChooser`。
- 想把页面当"书签"长期用，可以再做一个小圆图标 + 通知快捷方式。
