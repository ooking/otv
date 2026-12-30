# OTV 的 YouTube 交互

## 电视操作

看直播时按 **OK → 下** 打开快捷预览。左右浏览，按 OK 播放，长按 OK 打开视频选项。按上切换分类，在视频卡片上再按下进入首页。也可以直接从电视的「设置与选项」进入 YouTube。

快捷预览保留原来的直播。进入全屏首页或播放视频时，OTV 停止原来的电视播放器。返回快捷预览或电视时重新调谐原频道。

| 当前位置 | 遥控器操作 |
|---|---|
| 视频卡片 | 左右选片，长按 OK 可收藏、稍后观看、加入队列或订阅作者。可用项目取决于视频资料 |
| 首页 | 在首张卡片按左进入侧栏，按右回到内容区 |
| 播放中 | OK 暂停或继续，左右跳转 10 秒，按住加速。直播不支持跳转 |
| 播放中按上 | 打开控制栏。上一条和下一条来自选片时所在的视频行 |
| 播放中按下 | 浏览相关推荐、同一作者或队列。视频缩到面板上方 |
| 播放中按菜单或长按 OK | 选择画质、音轨、字幕、视频线路或点播倍速。菜单只提供当前视频和设备可用的轨道 |
| 返回 | 先收起当前控件，再回到选片位置。长按返回直接回电视 |
| 已加入电视列表的 YouTube 直播 | 使用电视的上下换台、OK 选台。可收藏、排序、分组和隐藏 |

在标有直播的视频上长按 OK，选择「加入电视频道」。再次选择可以移除。绑定的是该场直播的视频 ID，创作者换用新链接开播时需要重新添加。

## 账号登录和同步

从电视上的 **YouTube → 账号与同步** 进入。每台电视当前保留一个登录账号。手机浏览器只用于 Google 授权，和局域网手机遥控配对是两套独立流程。

### 首次配置

1. 在 [Google Cloud](https://console.cloud.google.com/apis/library/youtube.googleapis.com) 为自己的项目启用 YouTube Data API v3。配置 OAuth 同意屏幕，项目在测试阶段时把要登录的账号加入测试用户。
2. 在 [Google Auth Platform 客户端](https://console.cloud.google.com/auth/clients) 创建 **TVs and Limited Input devices** 类型的 OAuth 客户端。详见 [Google 电视设备授权说明](https://developers.google.com/identity/protocols/oauth2/limited-input-device)。
3. 选择「配置电视 OAuth 客户端」，在电视上输入 Client ID 和 Client secret。电视用 Android Keystore 加密保存配置。这里不需要 Google 密码。
4. 选择「登录 · 仅读取」或「登录 · 允许点赞和管理订阅」。用手机扫描电视二维码，或在浏览器打开电视显示的 Google 网址，输入设备码并确认授权。按返回可取消，设备码过期后请重新登录。

开发者也可以用环境变量或未纳入 Git 的 `local.properties` 配置 `YOUTUBE_TV_CLIENT_ID` 和 `YOUTUBE_TV_CLIENT_SECRET`。构建时提供的值会写入 APK，可以从安装包中提取。不要用这种方式分发私人凭据。电视上输入的配置优先。

### 同步规则

- 登录后刷新 [订阅频道](https://developers.google.com/youtube/v3/docs/subscriptions/list)、[喜欢的视频](https://developers.google.com/youtube/v3/docs/videos/list) 和 [自建播放列表](https://developers.google.com/youtube/v3/docs/playlists/list)。打开 YouTube 或账号面板时若上次同步已超过 15 分钟会重新读取，也可点「立即同步」。播放列表内容在打开时加载。为控制流量，每次最多读取 1,000 个订阅、200 个喜欢的视频、200 个播放列表，每个列表最多加载 500 条。
- 只读登录请求 `youtube.readonly`。可编辑登录请求 `youtube`，长按视频卡片可以在 YouTube 上点赞、取消点赞、订阅或取消订阅。操作前会显示账号和目标，确认后提交并重新读取账号数据。失败后可手动刷新核对结果。本机列表不会自动上传。
- [YouTube 官方列表接口](https://developers.google.com/youtube/v3/docs/playlistItems/list) 不提供观看历史和稍后观看。观看进度、历史、本机订阅、收藏、稍后观看、队列和电视频道保存在当前电视上，其他使用这台电视的人和配对手机也可以看到这些本机记录。退出账号时会清除本机授权令牌和内存中的账号列表，保留本机记录和客户端配置。可在 [Google 账号连接管理](https://myaccount.google.com/connections) 撤销授权。
- 登录只授权账号数据操作。播放仍使用公开视频解析流程。登录不会解锁私人、付费或其他需要身份验证的内容。
- TubeApi 将账号请求限制在 Google OAuth 和 YouTube Data API 的 HTTPS 主机，禁止跳转。访问令牌仅在内存中使用，刷新令牌由独立的 Android Keystore 密钥加密。账号令牌不会交给媒体解析器、视频服务器、手机管理页或备份文件。

## 手机

使用 OTV 现有的手机配对。在手机管理首页进入 YouTube，输入关键词或粘贴 HTTPS 视频链接，点「搜索或打开链接」。选中后可发送到电视播放或添加到本机列表。手机还可以管理本机观看记录、播放队列、收藏、稍后观看和订阅。请只在可信局域网中配对。

视频链接支持 youtube.com/watch、youtu.be 短链接以及 shorts、live 和 embed 视频链接。手机提交的链接只用于提取视频 ID，电视会根据 ID 重新获取播放信息。

## 直连和 Mihomo

在配对手机的「YouTube → 网络连接」进入 Clash 代理设置。电视首页侧栏和播放器菜单也有「视频线路」入口。YouTube 跟随代理总开关，节点偏好单独保存，IPTV 的默认播放线路不影响它。

| 代理总开关 | YouTube 的网络行为 |
|---|---|
| 关闭 | 直接访问，跳过系统 HTTP 代理和内置 Mihomo，保留上次的节点偏好 |
| 开启，自动选节点 | 使用当前订阅，参考最近播放结果，依次尝试最多三个节点 |
| 开启，指定节点 | 仅使用指定节点。节点失效时请更换节点或改用自动选择 |
| 开启，缺少可用节点 | 停止请求，提示检查代理配置。不会回退到直连 |

电视端登录、同步、搜索、作者页、直播列表、封面、播放地址、音视频、播放清单和字幕共用上述规则。手机打开 Google 授权页时使用手机自身网络。解析和播放绑定同一条线路。切换线路会取消旧连接并重新解析视频，点播尝试从原进度继续，直播重新连接。关闭代理后能否访问取决于电视所在网络。

## 原生播放和数据

- OTV 自己管理界面、焦点和播放。TubeBrowser 和 TubeController 协调选片、电视和播放状态。TubePhone 复用手机配对会话。
- TubeCatalog 和 TubeStreams 使用 [NewPipe Extractor v0.27.2](https://github.com/TeamNewPipe/NewPipeExtractor/releases/tag/v0.27.2) 获取公开资料与媒体地址。TubeNetwork 通过 IptvNetwork 分配的 OkHttp 客户端访问允许的 HTTPS 域名，重定向也要检查线路和域名。
- TubePlayer 使用 Media3 播放器。TubeStreams 根据点播音视频索引生成内存 DASH 清单，也支持可用的 HLS 和音画合并流。直播需要可用的 HLS 地址。TubeControls 和 TubeTracks 提供遥控操作。不依赖 WebView、外部播放器或独立 SmartTube 应用。
- 首页发现使用预设关键词。热门页优先读取公开热门列表，不可用时尝试关键词搜索。相关推荐优先使用视频自带列表，缺失时按标题搜索。订阅更新合并账号与本机订阅，优先加载前三位作者的更新，其他频道可从账号面板或本机订阅页打开。
- TubeLibrary 在电视本地保存观看进度、历史、订阅、稍后观看、收藏、直播频道和队列。历史最多 100 条，其他各列表最多 50 条。播放结束时优先消费队列。
- 网站接口、地区限制、登录要求和设备解码能力都可能影响可用性。媒体地址仅用于当前线路的播放会话。发布 APK 前需检查 [NewPipe Extractor 的 GPL 许可](https://github.com/TeamNewPipe/NewPipeExtractor#license) 及分发要求。
