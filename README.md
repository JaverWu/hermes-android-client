# Hermes for Android · 2.2.3

一款连接个人 Hermes 小主机的原生 Android 客户端。Kotlin、Jetpack Compose、Material 3、Room 和 OkHttp。支持 Android 10 及以上。兼容目标是 [Hermes Agent API Server](https://github.com/NousResearch/hermes-agent/blob/main/gateway/platforms/api_server.py)。

## 2.2.3 工具详情和公网连接

- 构建 26 修复长回复中展开工具后正文错位的问题。点击「调用了 … 次工具」打开独立的底部面板，工具列表可以单独滚动，长预览可逐条展开。有思考过程时可在面板中切换查看。下滑、点关闭或使用系统返回键后继续阅读原文。已装 2.2.3 构建 25 的手机可直接覆盖升级。

- 在聊天页顶部点「公网」可以单独验证 Cloudflare Tunnel。自动模式先尝试局域网，双入口下给内网快速检查约 1.5 秒。内网不可用时再检查公网。
- 公网检查共用 30 秒。优先使用系统解析的首选地址，响应慢时交错尝试 IPv4 和 IPv6，最多 4 条连接。仅并行读取服务能力和模型信息。使用原域名验证 HTTPS，保留系统代理、Cloudflare Access 和 Hermes API 鉴权。
- 在同一网络、同一配置下，连续对话可在 30 秒内复用检查结果与成功线路。切换网络或修改凭据后重新检查。设置中的「测试连接」始终发起真实检查，局域网与公网分别显示结果。
- 发送前的网络故障可以自动换线。已提交的消息、停止和审批操作不会自动重发。已有任务编号时按原任务继续接收。若提交后丢失回执，请先检查小主机上的任务状态，尤其是可能执行操作的指令。
- 连接超时、可识别的 Access 拒绝、Hermes 密钥错误分别提示。来源无法确定时会提示同时检查两层鉴权，不显示服务端原始错误。2.2.2 用户可直接覆盖安装，保留连接设置、对话和通知偏好。

## 2.2.2 锁屏接收

- 点击发送时就请求后台接收服务。只在实际工作时临时保持处理器运行，每段最长 10 分钟。接收结束、等待授权或持续断网会释放。未申请常驻、自启动白名单或系统省电豁免。
- 已取得任务编号的回复，锁屏期间若连接断开，会根据原编号读取进度并续接。解锁、重新打开界面或网络变化会唤醒读取。服务被系统重建时也从本机记录接续。不会重新提交提示词或代替用户批准操作。
- 若小主机持续不可达约 5 分钟，先保留进度，退出持续重试。回到应用或小窗时，尝试恢复同一主机、最近 24 小时内各对话末尾仍在等待的任务。也可以点「获取结果」。主动停止的任务不自动恢复。
- 连接设置建议保留自动模式。普通兼容流、图片消息和尚未拿到任务编号的请求遇到断线时无法可靠续传，已有文字仍会保存。是否还能获取结果取决于小主机对任务的保留情况。
- 「设置 → 锁屏接收」说明 Android 后台限制与 vivo 耗电管理。2.2.1 可直接升级。保留现有 Room 版本和本机数据。

## 2.2.1 更新

去掉了通知输入栏内重复的头像。收起和展开时均保留系统提供的应用图标，点输入栏任意位置都能唤起小窗和键盘。2.x 可直接覆盖升级。

## 2.2 新增

通知收起或展开时都提供输入入口。点输入栏会在快捷小窗聚焦输入并请求键盘，点「小窗」只阅读消息，展开通知后仍可用系统直接回复。控制中心图块在空闲时同样会请求键盘。桌面、启动页及通知采用 [Hermes Agent 仓库的 Nous Girl 图形](docs/branding/README.md)。已有 2.1 的固定对话和权限可以保留，安装更新后重开一次应用即可。

## 2.1 新增

[固定通知栏对话和快捷小窗](docs/通知栏对话.md)。使用 Android 原生直接回复，不展示会话标题或聊天正文。支持按会话固定、追问、停止、新对话、进入小窗继续聊，以及可选的「问 Hermes」控制中心图块。锁屏时隐藏，授权操作仍需打开应用核对。与 2.0 使用相同的包名、签名和 Room 格式，直接更新即可。

## 安装和配置

- 全新使用时安装正式 APK，打开「连接我的 Hermes」。已有可迁移的 1.x 调试安装时，先阅读 [同机迁移](tools/migration/README.md)。旧包 `com.hermes.chat` 和新包 `com.javerwu.hermes` 相互独立。调试构建另用 `.lab` 后缀。
- 局域网填写小主机的 IP 和 API Server 端口，裸 IP 使用 8642。公网填写 Cloudflare Tunnel 映射到 **同一个 API Server** 的 HTTPS 地址，允许路径前缀。常用的 `/v1` 和接口后缀会规范化。填写 Hermes API 密钥，点击「测试连接」后保存。
- 只有域名另设 Cloudflare Access 时才需要配 [Access 服务令牌](https://developers.cloudflare.com/cloudflare-one/access-controls/service-credentials/service-tokens/)。Client ID 与 Secret 仅发往公网入口。此版本不做交互式网页登录。Tunnel Token 不能代替 API 密钥。
- 自动模式先检查局域网，再尝试公网。点聊天页顶部可以固定线路或检查连接。当内网走 HTTP 时，密钥和消息经过网络明文传输。只在可信网络中用它，外出建议切到公网。内网健康检查只能避免误连普通设备，无法认证服务器身份。优先使用具有有效证书的 HTTPS。

## 对话

- 首次发送时建会话，文字、附件引用、工具进度和接收状态写入本机 Room 数据库。最近完整对话按轮次和字符预算发送给同一台小主机。旧附件原文件不会被自动重复上传。换主机时请选择「切换到其他主机」隔离旧会话。
- 自动优先走 [Runs](https://github.com/NousResearch/hermes-agent/blob/main/gateway/platforms/api_server_runs.py)。保存 run_id 和事件序号，断流时读状态、从序号继续接收或等待最后结果。后台进程被回收后，下次启动可恢复仍在服务端保留的任务。客户端不自动重发创建请求。普通兼容流或拿到 run_id 前断线时保留已有文字并提示手动操作。
- 兼容模式和图片消息走 `/v1/chat/completions`。图片重编码为最长边 2200 像素以内的静态 JPEG。单张原图最多 32 MB。文本附件按 UTF-8 读取，单个最多 6 万字符，正文和文本附件合计最多 64000 个字符。每次最多 6 个附件，处理后合计 6 MB。模型需支持图片。PDF 和 Office 文档请先转成图或文本。
- 左上角打开历史，可搜索标题和正文，点命中消息定位。长按对话可置顶、改名、导出和删除。删除仅影响新版手机端。长回复上滑暂停跟随。消息下方支持复制、引用、编辑或确认重新生成。快捷指令只会填入输入框，是否支持由小主机决定。
- 只有服务端的结构化确认事件能够显示审批按钮。旧版历史中的请求只读。不会从回复 Markdown 提取可执行命令。涉及重复执行的重发或授权需要主动确认。

## 数据和隐私

本机连接配置通过 [Android Keystore](https://developer.android.com/privacy-and-security/keystore) 的 AES-GCM 密钥保护。应用不启用云备份，无第三方分析和崩溃上报。正式版默认限制截屏、录屏和最近任务预览，连接页始终启用保护。固定通知需用户主动开启，其他提醒默认关闭。任务进行时系统可能展示无正文的前台服务通知。历史、草稿和附件位于应用私有目录，数据库本身不是独立加密库。服务端及模型提供方有各自的数据策略。

单个对话可导出明文 Markdown。设置支持口令加密的对话正文备份和恢复。备份带标题、正文、时间、置顶状态及附件名，不含原附件、连接设置、草稿或可操作的审批，序列化数据上限 16 MB。同 ID 的已有对话会跳过。请保存密码，卸载或清数据前先备份。没有跨设备自动同步。

## 构建

JDK 17、Android SDK 36、Build Tools 35.0.0、Gradle 8.11.1。通过 `ANDROID_HOME` 或本机 `local.properties` 指定 SDK。

```sh
./gradlew testDebugUnitTest assembleDebug assembleDebugAndroidTest lintDebug assembleRelease
```

发布产物在 `app/build/outputs/apk/release/`。工程不带私钥。更新安装必须继续使用原签名。开发测试只应操作隔离的 `com.javerwu.hermes.lab`。打包脚本和迁移流程见 [说明](tools/migration/README.md)。

### 测试

JVM 测试覆盖路径、明文范围、鉴权头、真实本机 TLS、双栈切换、慢响应、连接复用与失效、取消、丢失回执、重定向、HTTP 重试、SSE、审批、历史、代码块和 UTF-8 文本。设备测试使用自带的模拟小主机。请在专用模拟器上运行，勿将真实账号配置到测试包。设备测试仅向独立的 .lab 测试包授予模拟器上的通知权限。

```sh
# 第一个终端
python3 tools/lab.py
# 第二个终端，替换为测试模拟器的编号
export ANDROID_SERIAL=emulator-5554
adb reverse tcp:18642 tcp:18642
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w com.javerwu.hermes.lab.test/androidx.test.runner.AndroidJUnitRunner
```

测试服务只监听回环地址，使用虚构的测试令牌。普通测试消息可用 `hello`、`code`、`big`、`slow`、`drop`、`sleep-gap`、`approve`、`tool`、`failure`、`context`。用 `tools20`、`tools20long`、`note-only` 检查短回复、多屏正文、工具预览和只有思考过程的场景。不要向它输入个人内容。
