# 红三方（有个果改版）

> 本仓库是 [OOIUa/hongguo-android](https://github.com/OOIUa/hongguo-android)（有个果）的个人改版 Fork，基于上游 commit `47f4438`（v0.9.4-beta.3），按 **GPL-3.0-only** 分发，保留上游 LICENSE、THIRD_PARTY_NOTICES 与来源注释。非官方客户端，与红果短剧及其运营方无隶属关系。以下为原项目 README。

**下载红三方 APK**：[本仓库 Releases](https://github.com/zgyi9023/hongguo-android/releases/latest)（每版附 `update.json` 更新清单与 SHA-256，应用内可检查更新）。分隔线以下为上游原 README，其中的下载链接指向原版「有个果」，与红三方包名/签名不同，不能互相覆盖安装。

改版内容（`hongsanfang` 分支）：

- 应用改名「红三方」，包名改为 `com.hongguo.hongsanfang`，可与原版共存安装、数据独立；应用内更新检查指向本仓库发布页（[zgyi9023/hongguo-android](https://github.com/zgyi9023/hongguo-android)），每版 Release 附 `update.json` 清单，清单校验包名只接受红三方自己的更新包。
- 选集已看标记：播放页与详情页选集网格中，已看集变暗并带对勾；存量按观看进度推算（看到第几集、之前算已看），之后实际播过的逐集记录，删/清历史时标记同步清除。
- 选季按钮：播放界面选集按钮旁新增「选季」（竖屏底栏、横屏顶栏），多季剧才显示，待上线季预约保留。
- 滚动优化：release + R8 优化构建，列表封面关闭淡入动画。
- 新图标：借官方播放环轮廓，底色改为红→橙→粉渐变（去绿），环下加三点代表「三」，与官方图标区分。
- 电视端（hongsanfang.6）：手机/电视通用单包，Android TV/电视盒子（Android 9+ 实测校准雷鸟凤6）从桌面 Leanback 入口进电视界面——左侧导航、海报横排、遥控焦点；详情与播放器选集补齐已看标记，点季只浏览该季集数、点集才播放；播放器遥控：确认暂停/播放、左右快退快进、上键或菜单键开选集面板、频道/媒体键切集；TV banner 换红三方（红橙粉渐变+播放环+三点）。扫码登录、弹幕设置、清晰度/倍速、收藏/追更/历史与手机端同数据同更新。
- 发现页分类分页修复：默认排序改为热度（原「最新上架」上游池子仅约 35 部），空批次且游标前进时继续续扫，不再两页就「已经到底了」。
- 车机横屏版（hongsanfang.8）：同一 APK 新增车机模式，自动识别横屏触控大屏（校准 2021 款领克 01 / 亿咖通 ECARX 820A / Android 9 / 1920×1080），也可在「我的 → 软件设置 → 界面模式」手动选自动/手机/电视/车机，误判选「手机」锁定。复用电视横屏布局并做触控适配：常显侧栏导航、海报墙、详情双栏（左信息右选季选集）、点季只浏览点集播放、已看标记与预约保留；播放页竖屏视频居中、侧边选集面板、56dp 大按钮、进度条触控拖动、方向盘/媒体键切集与暂停、弹幕可关可调。首页关闭自动试看、海报降采样、关闭大面积模糊背景以适配 820A。首次进入弹停车观看提醒（可不再提示），不读取车速。手机竖屏与电视 Leanback 入口不变。
- 电视/车机轮播首页（hongsanfang.9）：电视与车机打开默认进入轮播选片 feed——竖屏视频居中全高自动播放（电视默认静音可开声、车机默认有声可静音），左侧信息区（剧名/简介/热度、立即播放、选集），右侧大按钮上一部/下一部/收藏/评论/静音/换一批；车机上下滑动或点按钮切片、点视频暂停、双击全屏播放；电视遥控上下键（或频道/媒体键）切片、确认键进完整播放页、右键进操作栏、菜单键开选集、媒体播放暂停键暂停。播完第 1 集自动轮到下一部，单路解码、邻片只载封面。设置中「电视首页/车机首页」可切回海报首页。手机竖屏不变。
- 媒体会话（hongsanfang.10）：播放页与电视/车机轮播 feed 前台播放时即发布系统 MediaSession（此前仅开启「后台播放」时才有会话，车机仪表显示「无媒体」、方向盘键无处路由）。元数据为「剧名 第X集 / 共N集」+ 海报封面 + 时长进度，车机仪表/锁屏/通知栏可显示正在播放；方向盘左右键（媒体上一曲/下一曲）播放页切上下集、轮播 feed 切上下部，播放/暂停键控制暂停，同一按键经 Activity 与会话双路到达时去重只切一次。音频焦点沿用 ExoPlayer 处理（导航播报压低、来电暂停）。后台播放行为不变，会话仅反映状态。
- 领克仪表媒体区推送（hongsanfang.11）：实车确认 ECARX 仪表不读标准 MediaSession（方向盘键已通、仪表仍「无媒体」），新增亿咖通 DimInteraction 反射桥——探测 `com.ecarx.xui.adaptapi.diminteraction.DimInteraction.getMediaInteraction()`，以反射 Proxy 实现厂商 IPlaybackInfo 接口推送剧名+集数/封面 http URL/进度/播放状态（标题按 70 字节 UTF-8 截断、进度节流、异步绑定 1 秒重试、退出清仪表）。签名与老平台资料可能不同，故按方法名+参数类型兼容匹配，找不到接口静默降级不影响播放与方向盘键；设置中新增「仪表推送（领克/ECARX）」诊断行（已连接/未检测到接口/推送失败）方便实车回报。标准 MediaSession 保留并行。
- 电视焦点抖动修复（hongsanfang.12）：电视轮播首页按左右键在侧栏与内容间移动焦点时节目单上下抖一下——侧栏品牌区改为固定高度、文字只变透明度不增删（原展开/收起改变头部高度顶动整个导航列表），焦点缩放与侧栏宽度弹簧改临界阻尼（原欠阻尼过冲回弹）。左右键切换焦点时列表位置不动，仅高亮变化；键位语义不变。同版电视弹幕性能优化（缓冲主修复）：用户实测关弹幕即流畅，主因是雷鸟 MT9662 上 1920px 宽弹幕层每 VSync 全层重绘合成——电视/车机弹幕改低功耗渲染：30fps 上限、同屏最多 28 条/10 轨道、位图栅格化每帧限 1 条、硬件图层，字号/透明度/覆盖仍可调。另播放缓冲水位优化：主播放器缓冲水位由最大 20 秒/续播门槛 1 秒提升到最大 60 秒/续播门槛 3 秒（服务端最高档约 0.6Mbps，60 秒缓冲仅几 MB），电视轮播预览缓冲由 15 秒/1 秒提升到 30 秒/2 秒，起播门槛不变；不自动降画质，靠深缓冲吸收 Wi-Fi 抖动。下一集预载仍限 3 秒不抢带宽，卡死看门狗弱网不误触发逻辑不变。
- 频繁拖动卡住深修（hongsanfang.13）：.7 的 120ms 预览 seek 在真机上仍高频 flush 硬件 HEVC 解码器，频繁拖动（尤其 1.5 倍速+弹幕开启）仍易冻结转圈。改为拖动全程只预览目标时间、不真 seek 也不启用 scrubbing 抑制，松手单次 seek 落点；seek 容差改为落在目标前 2.5 秒内同步帧快速出帧（不再从远关键帧精确解码追帧）；拖动期间暂停弹幕渲染给解码器让路；卡死看门狗提前到画面停滞 2.5 秒即刷新、再 2.5 秒重建（弱网缓冲贴近播放点仍不误触发）。
- 观看历史同步修复+手动同步（hongsanfang.14）：电视端历史有时同步不了——进片单页的自动刷新此前被「账号忙碌」门控吞掉且 60 秒节流内不重试，多个入口（片单/账号页/退出播放）的刷新还会互相取消在途拉取，断网拉取失败后联网恢复也不重试。改为刷新请求合并排队不取消、进历史页自动拉取合并（节流防抖）、退出播放上报后顺带拉取对账、联网恢复自动重试失败同步；历史页（电视/车机片单与手机观看历史）新增「手动同步」按钮，显示同步中/上次同步时间/失败重试，未登录提示登录后同步。播放记录自动同步默认开启（上报+拉取合并，手机/电视/车机一致），设置中「自动同步播放记录」可手动关闭，关闭后不上报不拉取、本地记录照常，历史页手动同步仍可单次触发。
- 背景音强档长时静音修复（hongsanfang.21）：AI增强/强档播放一会后整个声音消失——强档语音频段有效压低系数大于 1，持续对白+配乐无间隙时背景谱估计追上节目本身，Wiener 掩膜恒为 0、各频段增益塌到地板（语音约 -8dB、低频约 -22dB）。改为分频段 Wiener 地板（语音频段不低于 0.35）、强档增益地板抬升、背景估计相对当前功率封顶并缓慢衰减、NaN 防护，另加输出电平看门狗：输入可闻而输出持续塌陷时自动重置估计器、反复塌陷则旁路直通，宁可不压也不静音。弱/自动档同步验证，新增 60 秒无间隙居中对白+配乐长时回归测试。
- 车机媒体会话让位修复（hongsanfang.20）：实车发现红三方与汽水音乐同时在桌面时，方向盘下一首会让红三方跳下一集、汽水跳下一首，仪表媒体中心同时显示歌词与剧集——根源是红三方暂停后 MediaSession 仍保持活跃、切集回调无条件响应、仪表桥暂停仍推剧集，与正在播放的应用抢方控与仪表。改为会话仅播放中活跃，暂停/停止/退后台即失活并清仪表推送，恢复播放重新发布；上一集/下一集回调仅播放中响应，播放/暂停按状态门控防 toggle 反转；车机前台暂停时不消费方向盘媒体键，让给当前播放的应用（电视遥控行为不变）。与 CarDesk 媒体仲裁配合：谁在播放方控控制谁、另一个自动暂停、仪表单显。
- 应用内更新签名误报修复（hongsanfang.19）：车机/电视（Android 9）应用内更新此前误报「更新包签名与当前应用不一致」无法覆盖——更新包经加速线路与 GitHub 直连逐字节一致、历版签名证书相同，误报源于签名读取只取 signingCertificateHistory，而 Android 9 对未安装的更新包常返回空。改为优先读 apkContentsSigners 并合并轮换历史，两侧都可读时以证书交集判定；平台读不到签名时凭自有仓库清单 SHA-256 校验放行到系统安装器复核，不再误拦。
- 手机选季浏览不播（hongsanfang.18）：手机播放页选集/选季面板（竖屏弹窗与横屏侧边面板）与电视/车机统一——点季只浏览该季集数、不打断当前播放，点集才播放；播放季橙底、浏览季描边区分，已看标记按浏览季显示，打开面板默认回到播放季。
- 背景音调节无反应修复（hongsanfang.17）：.16 选档后听感几乎无变化——背景谱跟踪在语音频段（300–3400Hz）有冻结逻辑，估计值从近静音起步后被冻结、永远学不到持续配乐，弱/强两档在对白间隙都只压约 4.5dB 且彼此无差。改为冻结频段仍以 30% 速率缓慢学习（对白短促不被吸收、持续配乐一两秒内学会并压低），强档参数同步拉开：合成居中配乐+对白实测弱档间隙背景约 -6dB、强档约 -10.5dB，对白电平约 0dB 不糊。背景音对话框中「自动」标注为自动（弱）、「AI增强」标注为 AI增强（强档），与弱/强切换不再像没反应。
- 背景音压低修复（hongsanfang.16）：.15 在手机上出现无声且切关仍无声——自动档在高性能手机上选了强档、关档处理器仍挂在音频链上。本版自动档全设备改弱档，DSP 增益整体抬升（对白底噪下限与侧声道增益提高，响度接近未处理）；关档彻底不挂 AudioProcessor（与 .14 音频路径一致），跨关档切换自动重建播放器同位置续播；处理器异常自动旁路直通不再拖死音频。播放画面底部新增一级「背景音」按钮（竖屏横屏都有），点按弹出与倍速同款对话框选关/自动/弱/强/AI增强，当前档高亮，选完即时生效；电视/车机播放菜单保留背景音入口。
- 背景音压低（hongsanfang.15）：压低配乐与环境声、突出对白。设置「我的 → 软件设置 → 播放设置 → 背景音压低」可选关/自动/弱/强/AI增强，播放页「更多 → 背景音」与电视/车机播放页「背景音」可快速切换，切换立即生效并持久化，手机/电视/车机单包一致。弱/强为 DSP 档（ExoPlayer AudioProcessor：Mid/Side 频谱中心掩膜+持续背景谱跟踪+低频高通权重+对白轻提，合成原型弱档压低背景约 6.4dB、强档约 7.8–8.4dB，类语音对白增益约 +0.1/+0.35dB）；自动按设备性能选择（电视/车机/低性能弱档，高性能手机强档）。AI增强（DeepFilterNet3）已做可行性验证：模型 MIT/Apache-2.0 双许可、约 8.5MB 可按需下载，但 Android 推理运行时（ONNX Runtime 全量 arm64 库 16MB+、mobile 版单 ABI 约 3.2MB 且需多 ABI）会击穿 4MB 以内单包体积，且裸 ONNX 图还需自研 STFT/ERB 前端与单声道 48kHz 重采样，故本版未并入模型，AI增强与高性能自动档诚实降级为强档 DSP 并在界面提示，不假装模型已运行。关闭档为直通零开销；开启档 STFT 延迟 16ms 已通过播放位置偏移补偿音画同步。
- 播放卡死修复（hongsanfang.7）：频繁拖动进度条/快速切集后画面冻结转圈、缓冲进度却一直涨——进度条拖动 seek 节流合并（松手仍精确落点），切集强制解除 Media3 scrubbing 播放抑制，另加卡死看门狗：画面停滞且缓冲远超播放点时自动 seek 刷新解码器，仍不恢复则同集同进度重建片源（弱网正常缓冲不误触发）。

构建（JDK 17/21 + Android SDK 36）：

```bash
./gradlew :app:assembleRelease -PhongsanfangRelease=true
```

该属性使 release 使用本机 debug 密钥签名并开启 R8 优化压缩；自行构建的签名与发布包不同，无法覆盖安装发布包，需先卸载（数据会清除）或始终用同一把密钥构建。

---

<div align="center">

<img src="docs/images/logo.png" width="112" alt="有个果 logo">

# 有个果

**在小小的果园里面摘呀摘呀摘**

基于 Kotlin、Jetpack Compose 与 Media3 构建的原生 Android 客户端。<br>问题及需求反馈请提交issue，在此感谢各位提交的issue及PR。

[![Release](https://img.shields.io/github/v/release/OOIUa/hongguo-android?label=Release&color=F15A2B)](https://github.com/OOIUa/hongguo-android/releases/latest) [![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#下载与安装) [![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4)](#功能一览) [![License](https://img.shields.io/badge/License-GPL--3.0--only-blue)](LICENSE)

[**下载 APK**](https://github.com/OOIUa/hongguo-android/releases/latest) · [iPhone 版](https://github.com/OOIUa/hongguo-ios) · [界面预览](#界面预览) · [使用说明](#快速上手) · [源码构建](#源码构建) · [反馈问题](https://github.com/OOIUa/hongguo-android/issues)

</div>

## 下载与安装

当前正式版为 **v0.9.3**（versionCode 64），支持 Android **8.0 / API 26** 及以上（手机、平板与 Android TV / 电视盒子通用单包）。

体验新版可下载 [v0.9.4-beta.3](https://github.com/OOIUa/hongguo-android/releases/tag/v0.9.4-beta.3)（versionCode 67）。手机版也可在「我的 → 关于软件」开启「参与 Beta 版本更新」。下表提供正式版下载。

| 下载方式 | 链接 |
| --- | --- |
| GitHub 直连 | [下载 v0.9.3 APK](https://github.com/OOIUa/hongguo-android/releases/download/v0.9.3/hongguo-android-0.9.3.apk) |
| 加速线路 1 | [通过 gh-proxy.com 下载](https://gh-proxy.com/https://github.com/OOIUa/hongguo-android/releases/download/v0.9.3/hongguo-android-0.9.3.apk) |
| 加速线路 2 | [通过 ghfast.top 下载](https://ghfast.top/https://github.com/OOIUa/hongguo-android/releases/download/v0.9.3/hongguo-android-0.9.3.apk) |
| 加速线路 3 | [通过 gh.monlor.com 下载](https://gh.monlor.com/https://github.com/OOIUa/hongguo-android/releases/download/v0.9.3/hongguo-android-0.9.3.apk) |
| 发布说明与源码 | [全部版本](https://github.com/OOIUa/hongguo-android/releases) · [v0.9.3 完整源码](https://github.com/OOIUa/hongguo-android/releases/download/v0.9.3/hongguo-android-0.9.3-source.zip) · [SHA-256 校验文件](https://github.com/OOIUa/hongguo-android/releases/download/v0.9.3/SHA256SUMS-0.9.3.txt) |

下载后打开 APK，按 Android 系统提示完成安装。GitHub 连接不畅时可尝试加速线路，公共代理的可用性取决于网络与服务状态。

> **已有旧版？请直接覆盖安装，保留收藏、历史与续播位置。** 同签名版本可覆盖升级；卸载或清除应用数据会删除本机记录。0.1 / 0.2 版本需先手动覆盖安装一次新版，0.3.0 起支持应用内更新，0.4.0 起支持加速线路。

### iPhone 版

iOS 客户端独立托管在 [OOIUa/hongguo-ios](https://github.com/OOIUa/hongguo-ios)，基于 SwiftUI 与 AVFoundation 原生实现，支持 iOS 16.0 及以上。发布的是**无签名 IPA**，需用自己的签名工具签名后安装。

| 获取方式 | 链接 |
| --- | --- |
| 下载 IPA | [iOS 最新版本](https://github.com/OOIUa/hongguo-ios/releases/latest) |
| 全能签软件源（官方） | `https://raw.githubusercontent.com/OOIUa/hongguo-ios/main/distribution/source.json` |
| 全能签软件源（加速） | `https://gh-proxy.com/https://raw.githubusercontent.com/OOIUa/hongguo-ios/main/distribution/source.json` |

更多线路与安装说明见 [iOS 版 README](https://github.com/OOIUa/hongguo-ios#下载与安装)，iOS 问题请到 [hongguo-ios Issues](https://github.com/OOIUa/hongguo-ios/issues) 反馈。

## 界面预览

<table>
  <tr>
    <th align="center">暖白精修 · 首页</th>
    <th align="center">沉浸暗场 · 首页刷剧</th>
    <th align="center">内容卡片 · 首页</th>
  </tr>
  <tr>
    <td><img src="docs/images/home.png" width="240" alt="暖白精修主题首页：今日推荐、继续观看与双列海报"></td>
    <td><img src="docs/images/home-immersive.png" width="240" alt="沉浸暗场主题首页：全屏上下滑动试看，右侧追剧、选集与详情"></td>
    <td><img src="docs/images/home-cards.png" width="240" alt="内容卡片主题首页：继续看、为你推荐榜单与猜你想看瀑布流"></td>
  </tr>
  <tr>
    <th align="center">发现与筛选</th>
    <th align="center">主题样式</th>
    <th align="center">我的</th>
  </tr>
  <tr>
    <td><img src="docs/images/categories.png" width="240" alt="发现页面：短剧、漫剧、AI 剧、筛选条件与双列海报"></td>
    <td><img src="docs/images/themes.png" width="240" alt="主题样式页面：三套主题与跟随系统、浅色、深色外观模式"></td>
    <td><img src="docs/images/my.png" width="240" alt="我的页面：账号登录、本机收藏与看过、设置和检查更新"></td>
  </tr>
</table>

截图来自 v0.7.23 的 Android 模拟器实拍，内容列表随上游更新。

## 功能一览

| 功能 | 说明 |
| --- | --- |
| 首页与续看 | 本机最新观看记录一键续播。首页默认打开推荐，可左右滑动切换真人剧、漫剧和推荐。沉浸暗场上下滑动自动试看第 1 集。竖屏试看时，画面居中等比铺满，若需裁掉超过 12% 的画面则完整显示 |
| 发现与搜索 | 浏览短剧、漫剧、AI 剧，按上游提供的条件筛选；从首页或发现进入独立搜索页 |
| 电视搜索 | 在搜索框按遥控器确认键可重新唤起系统输入法。没有可用输入法时，按右键选择「遥控器键盘」，可输入字母、数字或逐字拼音选字，用 V 代替 ü |
| 电视投屏（Beta） | 手机或平板播放时可选择同一局域网的 DLNA 电视，控制暂停、进度、选集和连播，结束投屏后回到手机 |
| 本机预约（Beta） | 未登录时可预约待上线作品，在「我的预约」中查看排期、取消预约或开启上线提醒 |
| 上新日历 | 查看真人短剧今日上新、漫剧和 AI 剧近 7 天上新，以及三个剧种近 14 天的新作；「即将上线」提供官网预约榜和我的预约 |
| 演员榜 | 在「榜单 → 演员榜」切换剧星榜和星光榜，分别查看演员人气和星光值。点演员可搜索其作品 |
| 竖屏播放 | 上划下一集、下划上一集，也可点左下角的「选集」跳转。使用「原始比例」播放竖屏视频时，保留完整画面，上下留白默认显示纯黑。可在播放设置中开启「竖屏视频模糊背景」或「竖屏默认隐藏状态栏」 |
| 横屏全屏 | 轻点画面，顶栏显示剧名、集数、时间和电量。点击剧名从左侧展开简介，点「查看详情」进入详情页，返回后继续观看。收藏、小窗、选集在顶栏右侧，选集从右侧半屏滑出。底部为时间、进度条与播放按钮，进度条上方不放其他内容，避免误触 |
| 播放控制 | 轻点显示或隐藏控件，双击任意位置暂停 / 继续；竖屏长按后左右滑动预览目标时间，松手跳转，横屏可在手势设置中开启或关闭直接横滑调进度；拖动底部进度条时画面实时更新，松手后保持原来的播放或暂停状态，支持缓冲进度显示和播放失败重试 |
| 选集与切集 | 超过 30 集的剧在横竖屏选集面板中每 30 集分段，可点击区间快速定位。手动切集时保留上一帧，等待新画面时只显示加载图标 |
| 多季选集（Beta） | 手机和电视选集时会高亮当前季，可横向选择其他季继续播放。待上线的季支持预约，有排期时显示预计上线时间。无法确认季号时隐藏切季栏 |
| 横屏手势 | 默认在画面任一侧上滑切下一集、下滑切上一集。在「我的 → 软件设置 → 播放设置 → 横屏手势设置」中，可分别自定义两侧手势或关闭横滑调进度 |
| 亮度与音量 | 横屏播放时，点击左侧亮度或右侧音量按钮，拖动滑条调节 |
| 弹幕 | 支持官方表情与文字混排。底栏的弹幕开关在开启时显示橙色，关闭时显示白色。竖屏可从「更多 → 弹幕设置」调整显示样式和屏蔽词，横屏可点开关旁边的齿轮 |
| 播放快捷面板 | 竖屏点右下角开关弹幕或调整倍速，点右上角「更多」进入弹幕设置或切换清晰度。横屏可在底栏直接切换弹幕设置、清晰度和倍速 |
| 画面比例 | 手机和平板在「更多 → 画面比例」中选择。默认「原始比例」保留完整画面。「等比铺满」可能裁掉画面边缘。若字幕被裁，可选「拉伸填充」让整幅画面铺满屏幕，人物比例可能变化。切集和重新打开应用后保留选择 |
| 长按临时加速 | 播放中长按画面临时切换到 2×，当前倍速更高时保持原速，同时隐藏界面文字和按钮；竖屏长按后横滑会结束临时加速并预览进度。长按后下滑可锁定倍速，再次长按下滑解除。暂停和同剧切集保留锁定，退出播放后恢复原速度 |
| 清屏播放 | 播放中双指外拉只显示视频画面；轻点屏幕、双指内捏或返回键恢复 |
| 无级倍速 | 在 0.5× 到 3× 之间拖动调速，实时试听，松手保存。加减按钮每次微调 0.01×，也可一键选择 0.75×、1×、1.25×、1.5×、2× |
| 倍速弹窗 | 在「我的 → 软件设置 → 外观设置」选择悬浮玻璃卡（默认）、滚动刻度尺或单手竖滑。横竖屏共用所选样式，切换样式保留当前倍速 |
| 连播与预加载 | 可分别开关自动连播、下一集预加载，末集不循环 |
| 片单与续播 | 片单合并展示本机与当前账号的收藏，同一部剧只显示一次。云端取消收藏失败时，可选择「仅从本机移除」。观看历史记录集数和集内位置 |
| 观看统计 | 在「我的」查看今日、本周、近 730 天的观看时长及连续观看天数。可在近 16 周热力图上按天查看。首页试看、全屏播放和电视模式均按实际观看时间计入，数据保存在本机，可在存储设置中单独清空 |
| 个人红果账号 | 官网网页登录、扫码与手机号验证码入口；官网和手机云账号验证分开，失败可复制脱敏诊断 |
| 账户片单 | 手机云账号通过验证后可读取收藏、最近 50 部历史及预约，待上线的预约显示预计上线日期 |
| 可选进度上报 | 云账号验证通过后可开启，默认关闭，按账号保存选择。电视端可在「我的 → 播放设置」或 Beta 版账号页切换 |
| 边播边缓存 | 对支持的片源按需下载与处理，不兼容时回退完整缓存播放 |
| 应用内更新 | 手动 / 启动检查，支持直连、三条加速线路及自动切换 |
| 界面主题 | 暖白精修、沉浸暗场、内容卡片三套主题，各有独立的首页、发现、片单、详情与我的页面布局，点选即时生效；可在系统深色模式时自动使用沉浸暗场；底栏可选经典或液态玻璃 |



## 在线更新

打开「**我的 → 检查更新**」即可手动检查。开启启动检查后，每次重新启动应用会在后台检查一次，有兼容的新版本才弹窗；没有新版或检查失败时保持安静。普通前后台切换和旋转屏幕不会重复检查，手动检查不受启动开关限制。

发现新版后，点击「下载更新」才开始下载。下载完成会校验文件大小、SHA-256、包名、版本、最低系统要求与签名，再交给 Android 系统确认安装。首次更新可能需要允许本应用安装来自此来源的应用。

更新窗口可手动指定线路，选择保存在本机。自动模式依次尝试 GitHub 直连、`gh-proxy.com`、`ghfast.top` 和 `gh.monlor.com`。下载中断或取消后会保留已下载的部分，重试同一版本时，支持续传的线路会接着下载。安装包下载完成后仍会校验完整性和签名。

应用默认通过 `update.json` 检查正式版。手机版可在「我的 → 关于软件」开启「参与 Beta 版本更新」，同时检查预发行版。应用会提示 `versionCode` 更高且兼容当前系统的版本。关闭 Beta 更新后，已安装的 Beta 可在正式版的 `versionCode` 更高时覆盖升级。 [GitHub Releases](https://github.com/OOIUa/hongguo-android/releases) · [正式版更新清单](https://github.com/OOIUa/hongguo-android/releases/latest/download/update.json)

## 本机预约（Beta）

1. 未登录时，在「发现 → 上新日历 → 即将上线 → 官方预约榜」或详情页的「相关作品」点「本机预约」，确认后保存在当前设备。清除应用数据或卸载会删除这些记录。
2. 打开「我的 → 我的预约」或日历中的「我的预约」，可以查看排期、手动刷新或取消预约。登录后，列表合并显示本机和当前账号的预约，同一作品只显示一次。两边都有记录时可分别取消。本机预约不会自动上传，退出账号后依然保留。
3. 「上线提醒」默认关闭。开启并允许通知后，应用在打开时检查本机预约，确认有可播放分集后发送一次通知。点击通知进入「我的预约」。应用关闭时不会定时检查。预计日期可能有变，查不到对应正片时仍保留预约，之后可点「刷新排期」再试。

## 电视投屏（Beta）

1. 把手机和支持 DLNA 接收的电视接入同一局域网，在电视上开启 DLNA 投屏。电视端无需安装本应用。
2. 在手机或平板上打开剧集。竖屏点右上角「更多 → 电视投屏」，横屏点右上角投屏图标，再按名称和 IP 地址选择电视。从下载管理打开的剧集也可投屏。
3. 在遥控界面暂停、拖动进度或选择剧集。连播沿用播放设置，离线播放会跳过未下载的剧集。点「结束投屏」回到手机，按电视最后报告的进度和播放状态继续。

投屏期间手机负责提供视频，请保持应用在运行、手机与电视在同一网络。应用只在打开设备列表或重新搜索时发现设备，只向选中设备的 IP 提供当前集的临时地址，切集或结束后关闭。局域网传输使用 HTTP，请在信任的网络中选择自己的电视。

搜不到设备时，检查电视是否启用 DLNA、两端是否在同一 IPv4 网段，以及路由器是否开启访客隔离。只支持屏幕镜像或 Google Cast 的设备不适用。电视对视频格式、拖动定位和进度回报的支持不同，无法获取进度时可能无法准确续播或自动切集。


## 源码构建

### 环境准备

- JDK **17 或 21**。
- Android SDK **Platform 36**，通过 `ANDROID_HOME` 或本机 `local.properties` 中的 `sdk.dir` 指定 SDK 位置。
- 仓库已包含 **Gradle Wrapper**；首次构建需要联网下载 Gradle 与依赖。也可使用 Android Studio 打开项目。

```bash
git clone https://github.com/OOIUa/hongguo-android.git
cd hongguo-android
```

Windows / PowerShell：

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

Linux / macOS：

```bash
chmod +x gradlew
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

以上命令生成开发测试包 `app/build/outputs/apk/debug/app-debug.apk`。正式发布使用[发布指南](RELEASING.md)中的 Release 构建。

有 Android 设备或模拟器时，可运行设备测试：

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest
```

Linux / macOS 使用 `./gradlew` 执行同一任务。联网用例会访问真实上游内容并下载视频，可用性与耗时取决于网络和内容源。

> 当前发布包沿用既有测试签名。自行构建时自动生成的其他测试密钥无法覆盖现有安装。发布须保留同一密钥并核对 [公开证书指纹](release-signing.sha256)；构建发布资产、对应源码和更新清单的步骤见 [发布指南](RELEASING.md)。

### 项目结构

```text
app/src/
├── main/
│   ├── java/com/hongguo/android/  # Compose 界面、播放、收藏历史与在线更新
│   ├── java/com/hongguo/api/      # Java 请求、签名与媒体处理核心
│   └── assets/                   # 上游参数与许可证通知
├── test/                         # JVM 回归测试
└── androidTest/                  # Android 设备与播放验证
scripts/prepare-release.ps1       # 发布资产生成脚本
```

### 验证范围

[验证记录](VALIDATION.md) 包含构建、静态检查、模拟器回归及覆盖更新的数据保留记录。实体手机、Android 8–15 设备及全部编码 / MP4 布局尚未全面验证，账号功能的实际登录与同步结果需由本人核对。

## 常见问题

**怎么切换界面主题？**

打开「我的」，点右上角齿轮或「设置」，进入「主题样式」即可切换，选择即时生效并会记住。三套主题的页面布局不同：暖白精修为经典布局，沉浸暗场首页可上下滑动刷剧，内容卡片以热度榜和瀑布流为主。主题选择只在首次打开 0.7.4 时出现一次，选“暂不选择”会保留当前主题。播放页始终为深色，三套主题共用。

**更新下载失败怎么办？**

在更新窗口切换线路重试，或从本文的 APK 下载链接手动覆盖安装。保留旧版应用数据，避免先卸载。

**如何反馈问题？**

请在 [Issues](https://github.com/OOIUa/hongguo-android/issues) 提供应用版本、Android 版本、手机型号、复现步骤与错误截图。播放问题可补充剧名和集数，方便定位。

## 来源与许可证

本 Android 应用按 **GPL-3.0-only** 分发。协议与媒体核心参考 [sunnysky123/hongguo-web](https://github.com/sunnysky123/hongguo-web)，其中部分实现注明来自 [jackotom/hongguo-drama](https://github.com/jackotom/hongguo-drama)；保留原有来源注释及 MIT / GPL 通知。

完整条款、来源版本与改动说明见 [LICENSE](LICENSE) 和 [第三方通知](THIRD_PARTY_NOTICES.md)。发布 APK 时应同时提供该版本对应的完整源码与构建文件。

## Star History

<a href="https://www.star-history.com/#OOIUa/hongguo-android&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=OOIUa/hongguo-android&type=Date&theme=dark" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=OOIUa/hongguo-android&type=Date" />
    <img alt="Star History Chart" src="https://api.star-history.com/svg?repos=OOIUa/hongguo-android&type=Date" />
  </picture>
</a>
