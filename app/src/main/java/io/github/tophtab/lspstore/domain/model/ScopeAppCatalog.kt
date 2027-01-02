package io.github.tophtab.lspstore.domain.model

import java.util.Locale

/**
 * Static fallback metadata for a target host package in LSPosed module `scope`.
 *
 * Each entry provides a locale-appropriate display name ([zhName] for Chinese
 * locales, [enName] otherwise) plus searchable Chinese/English aliases and
 * common abbreviations so uninstalled host apps remain searchable and readable.
 */
data class ScopeAppEntry(
    val zhName: String,
    val enName: String,
    val aliases: List<String> = emptyList(),
) {
    fun displayName(isChineseLocale: Boolean): String = if (isChineseLocale) zhName else enName

    fun matchesTerm(term: String): Boolean =
        zhName.contains(term, ignoreCase = true) ||
            enName.contains(term, ignoreCase = true) ||
            aliases.any { it.contains(term, ignoreCase = true) }
}

/**
 * Two-tier host package display name resolution:
 * 1. Installed app label from PackageManager (highest priority, respects user's system language).
 * 2. Static Chinese/English fallback dictionary ([ScopeAppCatalog]).
 * 3. Raw [packageName] when unmapped.
 */
fun resolveScopeName(
    packageName: String,
    installedLabel: String?,
    isChineseLocale: Boolean,
): String {
    val installed =
        installedLabel
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals(packageName, ignoreCase = true) }
    if (installed != null) return installed
    return ScopeAppCatalog.displayName(packageName, isChineseLocale) ?: packageName
}

fun isChineseLocale(locale: Locale = Locale.getDefault()): Boolean = locale.language.equals("zh", ignoreCase = true)

/**
 * Lightweight static dictionary of popular Chinese & global Android apps,
 * Android system targets, OEM ROM core components, and geek/derivative clients.
 */
object ScopeAppCatalog {
    private val entries: Map<String, ScopeAppEntry> =
        buildMap(256) {
            fun add(
                pkg: String,
                zh: String,
                en: String,
                vararg aliases: String,
            ) {
                put(pkg, ScopeAppEntry(zhName = zh, enName = en, aliases = aliases.asList()))
            }

            // --- Android System & Google Core Targets ---
            add("android", "系统框架", "Android System", "系统", "Framework", "系统核心", "安卓系统")
            add("system", "系统框架", "Android System", "系统", "Framework", "系统核心", "安卓系统")
            add("com.android.systemui", "系统界面", "System UI", "SystemUI", "状态栏", "通知栏", "控制中心", "锁屏")
            add("com.android.settings", "设置", "Settings", "系统设置")
            add("com.android.phone", "电话服务", "Phone Services", "电话", "通话", "拨号", "电信服务")
            add("com.android.server.telecom", "通话管理", "Telecom", "电话", "通话")
            add("com.android.dialer", "电话", "Phone", "拨号", "Dialer")
            add("com.google.android.dialer", "Google 电话", "Google Phone", "电话", "拨号", "Dialer")
            add("com.android.packageinstaller", "软件包安装程序", "Package Installer", "安装器", "应用安装器", "APK安装")
            add("com.google.android.packageinstaller", "软件包安装程序", "Package Installer", "安装器", "应用安装器", "APK安装")
            add("com.android.permissioncontroller", "权限控制器", "Permission Controller", "权限管理")
            add("com.google.android.permissioncontroller", "权限控制器", "Permission Controller", "权限管理")
            add("com.android.launcher3", "桌面", "Launcher", "启动器", "系统桌面")
            add("com.google.android.apps.nexuslauncher", "Pixel 启动器", "Pixel Launcher", "Pixel桌面", "桌面")
            add("com.android.nfc", "NFC 服务", "NFC Service", "NFC")
            add("com.android.bluetooth", "蓝牙", "Bluetooth")
            add("com.android.providers.downloads", "下载管理器", "Download Manager", "下载")
            add("com.android.providers.downloads.ui", "下载", "Downloads", "下载管理")
            add("com.android.providers.media", "媒体存储", "Media Storage")
            add("com.android.providers.media.module", "媒体存储", "Media Storage")
            add("com.android.providers.settings", "设置存储", "Settings Storage")
            add("com.android.mms", "短信", "Messages", "信息", "SMS")
            add("com.google.android.apps.messaging", "Google 信息", "Google Messages", "短信", "信息", "RCS")
            add("com.android.contacts", "通讯录", "Contacts", "联系人")
            add("com.google.android.contacts", "Google 通讯录", "Google Contacts", "联系人")
            add("com.android.camera", "相机", "Camera")
            add("com.android.camera2", "相机", "Camera")
            add("com.google.android.GoogleCamera", "谷歌相机", "Pixel Camera", "GCam", "Google Camera")
            add("com.android.deskclock", "时钟", "Clock", "闹钟")
            add("com.google.android.deskclock", "Google 时钟", "Google Clock", "时钟", "闹钟")
            add("com.android.documentsui", "文件", "Files", "文件管理")
            add("com.google.android.documentsui", "文件", "Files", "文件管理")
            add("com.android.vending", "Google Play 商店", "Google Play Store", "Play商店", "谷歌商店", "Play")
            add("com.google.android.gms", "Google Play 服务", "Google Play Services", "GMS", "谷歌服务", "Google Services")
            add("com.google.android.gsf", "Google 服务框架", "Google Services Framework", "GSF", "谷歌框架")
            add("com.google.android.webview", "Android System WebView", "Android System WebView", "WebView")
            add("com.android.webview", "Android System WebView", "Android System WebView", "WebView")
            add("com.google.android.inputmethod.latin", "Gboard", "Gboard", "谷歌输入法", "Google键盘")
            add("com.google.android.apps.photos", "Google 相册", "Google Photos", "谷歌相册")
            add("com.google.android.apps.maps", "Google 地图", "Google Maps", "谷歌地图")
            add("com.google.android.gm", "Gmail", "Gmail", "谷歌邮箱")
            add("com.google.android.googlequicksearchbox", "Google", "Google", "谷歌搜索", "Google App")
            add("com.google.android.apps.walletnfcrel", "Google 钱包", "Google Wallet", "Google Pay", "GPay")
            add("com.google.android.apps.translate", "Google 翻译", "Google Translate", "谷歌翻译")
            add("com.google.android.apps.docs", "Google 云端硬盘", "Google Drive", "谷歌网盘")

            // --- Xiaomi / MIUI / HyperOS Core Components ---
            add("com.miui.home", "小米桌面", "MIUI Launcher", "MIUI桌面", "澎湃桌面", "HyperOS桌面", "小米启动器")
            add("com.miui.securitycenter", "手机管家", "Security Center", "安全中心", "MIUI安全中心", "小米管家", "澎湃安全中心")
            add("com.miui.packageinstaller", "小米应用包管理组件", "MIUI Package Installer", "小米安装器", "应用包管理")
            add("com.miui.powerkeeper", "电量与性能", "Battery & Performance", "电量和性能", "省电优化", "MIUI省电")
            add("com.xiaomi.market", "小米应用商店", "GetApps", "应用商店", "小米商店")
            add("com.miui.gallery", "小米相册", "Xiaomi Gallery", "MIUI相册")
            add("com.miui.mediaeditor", "小米相册编辑", "Xiaomi Gallery Editor", "相册编辑")
            add("com.miui.screenrecorder", "屏幕录制", "Screen Recorder", "小米录屏", "录屏")
            add("com.miui.screenshot", "截屏", "Screenshot", "小米截屏")
            add("com.miui.aod", "息屏与锁屏", "Always-On Display", "息屏显示", "AOD", "万象息屏")
            add("com.miui.notification", "通知管理", "MIUI Notifications", "小米通知")
            add("com.xiaomi.joyose", "Joyose", "Joyose", "小米温控", "云控", "游戏温控")
            add("com.miui.systemAdSolution", "小米广告服务", "MIUI System Ads", "MSA", "系统广告")
            add("com.miui.analytics", "小米分析服务", "MIUI Analytics", "系统广告")
            add("com.miui.personalassistant", "智能助理", "App Vault", "负一屏", "小米负一屏")
            add("com.miui.weather2", "小米天气", "Xiaomi Weather", "天气")
            add("com.android.thememanager", "主题壁纸", "MIUI Themes", "小米主题", "主题商店")
            add("com.xiaomi.xmsf", "小米服务框架", "Xiaomi Service Framework", "MiPush", "小米推送")
            add("com.miui.guardprovider", "安全组件", "MIUI Guard Provider", "病毒扫描")
            add("com.miui.voiceassist", "小爱同学", "XiaoAi", "超级小爱")
            add("com.miui.tsmclient", "小米钱包", "Mi Wallet", "NFC钱包")
            add("com.xiaomi.account", "小米账号", "Xiaomi Account")
            add("com.miui.core", "MIUI 核心组件", "MIUI Core", "澎湃核心")
            add("com.miui.barrage", "弹幕通知", "MIUI Barrage")
            add("com.miui.freeform", "自由窗口", "MIUI Freeform", "小窗")
            add("com.xiaomi.mirror", "小米妙享", "Xiaomi Interconnectivity", "澎湃互联")
            add("com.miui.contentextension", "传送门", "MIUI Portal")
            add("com.miui.notes", "小米笔记", "Xiaomi Notes", "便签")
            add("com.android.browser", "小米浏览器", "Mi Browser", "系统浏览器")

            // --- OPPO / OnePlus / Realme (ColorOS / OxygenOS) ---
            add("com.oplus.battery", "ColorOS 电池", "ColorOS Battery", "OPPO电池", "一加电池", "电池")
            add("com.oplus.safecenter", "OPPO 手机管家", "ColorOS Phone Manager", "安全中心", "ColorOS管家")
            add("com.coloros.safecenter", "OPPO 手机管家", "ColorOS Phone Manager", "安全中心", "ColorOS管家")
            add("com.oplus.packageinstaller", "OPPO 应用安装器", "ColorOS Package Installer", "ColorOS安装器")
            add("com.coloros.packageinstaller", "OPPO 应用安装器", "ColorOS Package Installer", "ColorOS安装器")
            add("com.android.launcher", "ColorOS 桌面", "ColorOS Launcher", "OPPO桌面", "一加桌面", "系统桌面")
            add("com.oplus.games", "游戏助手", "ColorOS Games", "OPPO游戏助手", "一加游戏助手")
            add("com.coloros.gamespace", "游戏空间", "Game Space", "OPPO游戏空间")
            add("com.oplus.screenshot", "ColorOS 截屏", "ColorOS Screenshot", "OPPO截屏")
            add("com.oplus.aod", "ColorOS 息屏显示", "ColorOS AOD", "息屏显示")
            add("com.oplus.notificationmanager", "ColorOS 通知管理", "ColorOS Notifications", "通知管理")
            add("com.heytap.market", "软件商店", "App Market", "OPPO商店", "欢太商店", "一加商店")
            add("com.oplus.athena", "Athena 后台管理", "ColorOS Athena", "墓碑", "后台管理")
            add("com.oplus.wallpapers", "ColorOS 壁纸", "ColorOS Wallpapers", "OPPO壁纸")
            add("com.coloros.gallery3d", "OPPO 相册", "ColorOS Photos", "一加相册")
            add("com.heytap.browser", "OPPO 浏览器", "HeyTap Browser", "欢太浏览器")
            add("com.oplus.themestore", "OPPO 主题商店", "ColorOS Theme Store", "主题商店")
            add("com.oplus.camera", "OPPO 相机", "ColorOS Camera", "一加相机")

            // --- vivo / iQOO (OriginOS / FuntouchOS) ---
            add("com.bbk.launcher2", "vivo 桌面", "OriginOS Launcher", "OriginOS桌面", "iQOO桌面")
            add("com.iqoo.secure", "i管家", "iManager", "vivo管家", "手机管家")
            add("com.vivo.packageinstaller", "vivo 应用安装器", "vivo Package Installer", "vivo安装器")
            add("com.vivo.gallery", "vivo 相册", "vivo Gallery")
            add("com.vivo.daemonService", "vivo 系统服务", "vivo Daemon Service")
            add("com.bbk.appstore", "vivo 应用商店", "V-Appstore", "应用商店")
            add("com.vivo.abe", "vivo 后台管理", "vivo ABE", "省电")
            add("com.vivo.pem", "vivo 省电管理", "vivo PEM", "电量管理")

            // --- Samsung (One UI) ---
            add("com.sec.android.app.launcher", "One UI 主屏幕", "One UI Home", "三星桌面", "Samsung Launcher")
            add("com.samsung.android.lool", "三星智能管理器", "Device Care", "三星管家")
            add("com.samsung.android.incallui", "三星通话", "Samsung Call", "通话界面")
            add("com.sec.android.gallery3d", "三星相册", "Samsung Gallery")
            add("com.samsung.android.app.aodservice", "三星息屏提醒", "Samsung AOD", "息屏显示")
            add("com.samsung.android.messaging", "三星信息", "Samsung Messages", "短信")
            add("com.sec.android.app.sbrowser", "三星浏览器", "Samsung Internet")
            add("com.samsung.android.game.gos", "三星游戏优化服务", "Samsung GOS", "GOS")
            add("com.samsung.android.goodlock", "Good Lock", "Good Lock", "三星GoodLock")
            add("com.samsung.android.app.spage", "Samsung Free", "Samsung Free")

            // --- Huawei / Honor / Flyme / ZUI ---
            add("com.huawei.android.launcher", "华为桌面", "Huawei Home", "EMUI桌面", "鸿蒙桌面")
            add("com.hihonor.android.launcher", "荣耀桌面", "Honor Home", "MagicOS桌面")
            add("com.huawei.systemmanager", "华为手机管家", "Huawei System Manager")
            add("com.hihonor.systemmanager", "荣耀手机管家", "Honor System Manager")
            add("com.meizu.flyme.launcher", "Flyme 桌面", "Flyme Launcher", "魅族桌面")
            add("com.meizu.safe", "Flyme 手机管家", "Flyme Security", "魅族管家")
            add("com.zui.launcher", "ZUI 桌面", "ZUI Launcher", "联想桌面")

            // --- Popular Chinese Social & Community Apps ---
            add("com.tencent.mm", "微信", "WeChat", "wx", "weixin", "wechat")
            add("com.tencent.mobileqq", "QQ", "QQ", "qq", "腾讯QQ", "手Q", "手机QQ")
            add("com.tencent.tim", "TIM", "TIM", "tim", "QQ办公版")
            add("com.tencent.qqlite", "QQ 轻聊版", "QQ Lite", "qqlite")
            add("com.tencent.wework", "企业微信", "WeCom", "企微", "wework")
            add("com.alibaba.android.rimet", "钉钉", "DingTalk", "dingding", "dingtalk", "dd")
            add("com.ss.android.lark", "飞书", "Lark", "feishu", "lark")
            add("com.sina.weibo", "微博", "Weibo", "wb", "新浪微博")
            add("com.weico.international", "微博国际版", "Weibo International", "微博轻享版", "weico", "轻享版")
            add("com.xingin.xhs", "小红书", "Xiaohongshu", "xhs", "RED", "RedNote", "红薯")
            add("com.zhihu.android", "知乎", "Zhihu", "zh")
            add("com.baidu.tieba", "百度贴吧", "Baidu Tieba", "贴吧", "tieba", "tb")
            add("com.douban.frodo", "豆瓣", "Douban", "db")
            add("com.coolapk.market", "酷安", "CoolApk", "coolapk", "酷市场", "绿帽")
            add("com.hupu.games", "虎扑", "Hupu", "hp")
            add("gov.pianzong.androidnga", "NGA 玩家社区", "NGA", "nga", "艾泽拉斯国家地理")
            add("com.mihoyo.hyperion", "米游社", "Miyoushe", "mys", "HoYoLAB")
            add("com.max.xiaoheihe", "小黑盒", "Heybox", "xhh")
            add("com.taptap", "TapTap", "TapTap", "taptap")
            add("com.soulapp.cn", "Soul", "Soul")
            add("com.immomo.momo", "陌陌", "Momo")
            add("com.p1.mobile.putong", "探探", "Tantan")

            // --- Popular Chinese Video & Live Apps ---
            add("tv.danmaku.bili", "哔哩哔哩", "Bilibili", "B站", "b站", "bili", "bilibili", "小破站")
            add("com.bilibili.app.in", "哔哩哔哩国际版", "Bilibili Play", "B站国际版", "B站谷歌版", "b站", "bili")
            add("tv.danmaku.bilibilihd", "哔哩哔哩 HD", "Bilibili HD", "B站HD", "B站平板", "b站")
            add("com.bilibili.app.blue", "哔哩哔哩概念版", "Bilibili Concept", "B站概念版", "b站")
            add("com.ss.android.ugc.aweme", "抖音", "Douyin", "dy", "douyin")
            add("com.ss.android.ugc.aweme.lite", "抖音极速版", "Douyin Lite", "dyjs", "抖音")
            add("com.ss.android.ugc.live", "抖音火山版", "Douyin Huoshan", "火山小视频")
            add("com.smile.gifmaker", "快手", "Kuaishou", "ks", "kuaishou")
            add("com.kuaishou.nebula", "快手极速版", "Kuaishou Lite", "快手")
            add("com.tencent.qqlive", "腾讯视频", "Tencent Video", "腾视")
            add("com.qiyi.video", "爱奇艺", "iQIYI", "iqiyi", "aqy")
            add("com.youku.phone", "优酷视频", "Youku", "优酷")
            add("com.hunantv.imgo.activity", "芒果TV", "Mango TV", "芒果")
            add("air.tv.douyu.android", "斗鱼", "Douyu")
            add("com.duowan.kiwi", "虎牙直播", "Huya", "虎牙")
            add("com.ss.android.article.video", "西瓜视频", "Xigua Video", "西瓜")
            add("com.ixigua.video", "西瓜视频", "Xigua Video", "西瓜")

            // --- Popular Chinese Music & Reading Apps ---
            add("com.netease.cloudmusic", "网易云音乐", "NetEase Cloud Music", "网易云", "云村", "wyy", "ncm")
            add("com.netease.cloudmusic.lite", "网易云音乐极速版", "NetEase Cloud Music Lite", "网易云")
            add("com.tencent.qqmusic", "QQ 音乐", "QQ Music", "qq音乐", "qqm")
            add("com.kugou.android", "酷狗音乐", "Kugou Music", "酷狗")
            add("cn.kuwo.player", "酷我音乐", "Kuwo Music", "酷我")
            add("com.luna.music", "汽水音乐", "Soda Music", "汽水")
            add("com.ximalaya.ting.android", "喜马拉雅", "Ximalaya", "xmly")
            add("com.dragon.read", "番茄免费小说", "Tomato Novel", "番茄小说", "番茄")
            add("com.qidian.QDReader", "起点读书", "Qidian", "起点")
            add("com.tencent.weread", "微信读书", "WeRead", "微读")

            // --- Popular Chinese Shopping, Finance & Life Apps ---
            add("com.taobao.taobao", "淘宝", "Taobao", "tb", "taobao")
            add("com.taobao.idlefish", "闲鱼", "Idle Fish", "xy", "xianyu")
            add("com.tmall.wireless", "天猫", "Tmall")
            add("com.jingdong.app.mall", "京东", "JD", "jd", "jingdong")
            add("com.xunmeng.pinduoduo", "拼多多", "Pinduoduo", "pdd", "拼夕夕")
            add("com.eg.android.AlipayGphone", "支付宝", "Alipay", "zfb", "alipay")
            add("com.sankuai.meituan", "美团", "Meituan", "mt")
            add("com.sankuai.meituan.takeoutnew", "美团外卖", "Meituan Waimai", "外卖")
            add("me.ele", "饿了么", "Ele.me", "elm", "外卖")
            add("com.dianping.v1", "大众点评", "Dianping", "点评")
            add("com.MobileTicket", "铁路12306", "Railway 12306", "12306")
            add("com.sdu.didi.psnger", "滴滴出行", "DiDi", "滴滴", "didi")
            add("com.autonavi.minimap", "高德地图", "Amap", "高德", "amap")
            add("com.baidu.BaiduMap", "百度地图", "Baidu Maps")
            add("com.tencent.map", "腾讯地图", "Tencent Maps")
            add("com.unionpay", "云闪付", "UnionPay", "ysf")
            add("com.cainiao.wireless", "菜鸟", "Cainiao", "菜鸟裹裹")
            add("com.sf.activity", "顺丰速运", "SF Express", "顺丰")
            add("com.achievo.vipshop", "唯品会", "Vipshop")
            add("com.shizhuang.duapp", "得物", "Dewu", "毒")
            add("com.smzdm.client.android", "什么值得买", "SMZDM", "值得买")
            add("ctrip.android.view", "携程旅行", "Trip.com", "携程", "ctrip")
            add("com.Qunar", "去哪儿旅行", "Qunar", "去哪儿")
            add("com.taobao.trip", "飞猪旅行", "Fliggy", "飞猪")
            add("com.wuba", "58同城", "58.com", "58")
            add("com.hpbr.bosszhipin", "BOSS直聘", "BOSS Zhipin", "boss")

            // --- Popular Chinese Tools, Cloud, News & Input Apps ---
            add("com.baidu.netdisk", "百度网盘", "Baidu Netdisk", "度盘", "网盘")
            add("com.alicloud.databox", "阿里云盘", "Aliyun Drive", "阿里网盘")
            add("com.quark.browser", "夸克", "Quark", "夸克浏览器", "夸克网盘")
            add("com.UCMobile", "UC 浏览器", "UC Browser", "UC")
            add("com.tencent.mtt", "QQ 浏览器", "QQ Browser")
            add("com.baidu.searchbox", "百度", "Baidu", "手机百度")
            add("com.ss.android.article.news", "今日头条", "Toutiao", "头条")
            add("com.netease.newsreader.activity", "网易新闻", "NetEase News")
            add("com.tencent.news", "腾讯新闻", "Tencent News")
            add("com.sohu.inputmethod.sogou", "搜狗输入法", "Sogou Input", "搜狗")
            add("com.baidu.input", "百度输入法", "Baidu Input")
            add("com.iflytek.inputmethod", "讯飞输入法", "iFlytek Input", "讯飞")
            add("com.tencent.wetype", "微信输入法", "WeType")
            add("cn.wps.moffice_eng", "WPS Office", "WPS Office", "WPS")
            add("com.tencent.docs", "腾讯文档", "Tencent Docs")
            add("com.chaoxing.mobile", "学习通", "Chaoxing", "超星")
            add("com.netease.mail", "网易邮箱大师", "MailMaster")
            add("com.tencent.androidqqmail", "QQ 邮箱", "QQ Mail")
            add("com.greenpoint.android.mc10086.activity", "中国移动", "China Mobile", "10086")
            add("com.sinovatech.unicom.ui", "中国联通", "China Unicom", "10010")
            add("com.ct.client", "中国电信", "China Telecom", "10000")
            add("com.xunlei.downloadprovider", "迅雷", "Xunlei")
            add("com.eastmoney.android.berlin", "东方财富", "Eastmoney")
            add("com.hexin.plat.android", "同花顺", "10jqka")
            add("com.gotokeep.keep", "Keep", "Keep")
            add("com.lemon.lv", "剪映", "CapCut CN", "剪映")
            add("com.mt.mtxx.mtxx", "美图秀秀", "Meitu")
            add("com.gorgeous.lite", "轻颜相机", "Ulike")
            add("com.ruanmei.ithome", "IT之家", "ITHome", "ithome")

            // --- Popular Global Social & Messaging Apps ---
            add("org.telegram.messenger", "Telegram", "Telegram", "电报", "tg", "纸飞机")
            add("org.telegram.messenger.web", "Telegram 官网版", "Telegram Web", "电报", "tg", "纸飞机")
            add("org.telegram.plus", "Plus Messenger", "Plus Messenger", "Telegram", "电报", "tg")
            add("com.whatsapp", "WhatsApp", "WhatsApp", "wa")
            add("com.whatsapp.w4b", "WhatsApp Business", "WhatsApp Business", "wa")
            add("com.twitter.android", "X", "X (Twitter)", "Twitter", "推特", "推")
            add("com.instagram.android", "Instagram", "Instagram", "ins", "ig")
            add("com.facebook.katana", "Facebook", "Facebook", "fb", "脸书")
            add("com.facebook.orca", "Messenger", "Messenger", "Facebook Messenger")
            add("com.discord", "Discord", "Discord", "dc")
            add("com.reddit.frontpage", "Reddit", "Reddit")
            add("com.snapchat.android", "Snapchat", "Snapchat", "snap")
            add("jp.naver.line.android", "LINE", "LINE", "连我")
            add("com.kakao.talk", "KakaoTalk", "KakaoTalk", "kakao")
            add("org.thoughtcrime.securesms", "Signal", "Signal")
            add("com.zhiliaoapp.musically", "TikTok", "TikTok", "国际版抖音", "抖音国际版", "tt")
            add("com.ss.android.ugc.trill", "TikTok", "TikTok", "国际版抖音", "抖音国际版", "tt")
            add("com.instagram.barcelona", "Threads", "Threads")
            add("xyz.blueskyweb.app", "Bluesky", "Bluesky", "bsky")
            add("com.linkedin.android", "LinkedIn", "LinkedIn", "领英")
            add("com.pinterest", "Pinterest", "Pinterest")
            add("com.viber.voip", "Viber", "Viber")
            add("com.skype.raider", "Skype", "Skype")
            add("com.microsoft.teams", "Microsoft Teams", "Microsoft Teams", "Teams")
            add("com.Slack", "Slack", "Slack")

            // --- Popular Global Media, Entertainment & Reading Apps ---
            add("com.google.android.youtube", "YouTube", "YouTube", "油管", "yt", "ytb")
            add("com.google.android.apps.youtube.music", "YouTube Music", "YouTube Music", "ytm", "油管音乐")
            add("com.spotify.music", "Spotify", "Spotify", "声田")
            add("com.spotify.lite", "Spotify Lite", "Spotify Lite", "声田")
            add("com.apple.android.music", "Apple Music", "Apple Music", "苹果音乐")
            add("com.netflix.mediaclient", "Netflix", "Netflix", "奈飞", "网飞")
            add("tv.twitch.android.app", "Twitch", "Twitch")
            add("com.amazon.avod.thirdpartyclient", "Prime Video", "Prime Video")
            add("com.disney.disneyplus", "Disney+", "Disney+", "迪士尼")
            add("com.soundcloud.android", "SoundCloud", "SoundCloud")
            add("jp.pxv.android", "Pixiv", "Pixiv", "P站", "p站")
            add("com.mxtech.videoplayer.ad", "MX Player", "MX Player")
            add("com.mxtech.videoplayer.pro", "MX Player Pro", "MX Player Pro")
            add("org.videolan.vlc", "VLC", "VLC")
            add("com.duolingo", "多邻国", "Duolingo")

            // --- Browsers, AI & Productivity ---
            add("com.android.chrome", "Chrome", "Chrome", "谷歌浏览器")
            add("com.chrome.beta", "Chrome Beta", "Chrome Beta", "谷歌浏览器")
            add("com.chrome.dev", "Chrome Dev", "Chrome Dev", "谷歌浏览器")
            add("com.chrome.canary", "Chrome Canary", "Chrome Canary", "谷歌浏览器")
            add("org.mozilla.firefox", "Firefox", "Firefox", "火狐", "火狐浏览器")
            add("org.mozilla.fenix", "Firefox Nightly", "Firefox Nightly", "火狐")
            add("com.microsoft.emmx", "Microsoft Edge", "Microsoft Edge", "Edge", "Edge浏览器")
            add("com.brave.browser", "Brave", "Brave")
            add("com.opera.browser", "Opera", "Opera", "欧朋")
            add("com.vivaldi.browser", "Vivaldi", "Vivaldi")
            add("com.kiwibrowser.browser", "Kiwi Browser", "Kiwi Browser", "猕猴桃浏览器")
            add("mark.via", "Via 浏览器", "Via Browser", "via")
            add("mark.via.gp", "Via 浏览器", "Via Browser", "via")
            add("com.openai.chatgpt", "ChatGPT", "ChatGPT", "gpt", "OpenAI")
            add("com.anthropic.claude", "Claude", "Claude")
            add("com.google.android.apps.bard", "Gemini", "Gemini")
            add("com.deepseek.chat", "DeepSeek", "DeepSeek", "深度求索")
            add("com.github.android", "GitHub", "GitHub")
            add("com.termux", "Termux", "Termux")
            add("com.valvesoftware.android.steam.community", "Steam", "Steam")
            add("com.amazon.mShop.android.shopping", "Amazon", "Amazon", "亚马逊")
            add("com.paypal.android.p2pmobile", "PayPal", "PayPal", "贝宝")
            add("com.ubercab", "Uber", "Uber", "优步")

            // --- Geek & Derivative Third-Party Clients ---
            add("tw.nekomimi.nekogram", "Nekogram", "Nekogram", "neko", "Telegram", "电报", "tg")
            add("nekox.messenger", "NekoX", "NekoX", "Telegram", "电报", "tg")
            add("xyz.nextalone.nagram", "Nagram", "Nagram", "Telegram", "电报", "tg")
            add("xyz.nextalone.nnngram", "Nagram", "Nagram", "Telegram", "电报", "tg")
            add("com.radolyn.ayugram", "AyuGram", "AyuGram", "Telegram", "电报", "tg")
            add("com.exteragram.messenger", "exteraGram", "exteraGram", "Telegram", "电报", "tg")
            add("app.nicegram", "Nicegram", "Nicegram", "Telegram", "电报", "tg")
            add("org.thunderdog.challegram", "Telegram X", "Telegram X", "tgx", "电报", "tg")
            add("it.owlgram.android", "OwlGram", "OwlGram", "Telegram", "电报", "tg")
            add("org.forkgram.messenger", "Forkgram", "Forkgram", "Telegram", "电报", "tg")
            add("org.forkclient.messenger", "Forkgram", "Forkgram", "Telegram", "电报", "tg")
            add("top.qwq2333.nullgram", "Nullgram", "Nullgram", "Telegram", "电报", "tg")
            add("bin.mt.plus", "MT 管理器", "MT Manager", "MT")
            add("bin.mt.plus.canary", "MT 管理器", "MT Manager", "MT")
            add("com.ghisler.android.TotalCommander", "Total Commander", "Total Commander", "TC")
            add("com.mixplorer", "MiXplorer", "MiXplorer")
            add("com.mixplorer.silver", "MiXplorer Silver", "MiXplorer Silver")
            add("eu.thedarken.sdm", "SD Maid", "SD Maid", "SD女佣")
            add("eu.darken.sdmse", "SD Maid SE", "SD Maid SE", "SD女佣")
            add("moe.shizuku.privileged.api", "Shizuku", "Shizuku")
            add("com.topjohnwu.magisk", "Magisk", "Magisk", "面具")
            add("me.weishu.kernelsu", "KernelSU", "KernelSU", "ksu")
            add("me.bmax.apatch", "APatch", "APatch")
            add("org.lsposed.manager", "LSPosed", "LSPosed")
            add("io.github.lsposed.manager", "LSPosed", "LSPosed")
            add("com.github.kr328.clash", "Clash", "Clash")
            add("com.github.metacubex.clash.meta", "Clash Meta", "Clash Meta", "Mihomo")
            add("com.v2ray.ang", "v2rayNG", "v2rayNG")
            add("io.nekohasekai.sagernet", "SagerNet", "SagerNet")
            add("moe.nb4a", "NekoBox", "NekoBox")
            add("com.adguard.android", "AdGuard", "AdGuard")
            add("org.fdroid.fdroid", "F-Droid", "F-Droid")
            add("com.aurora.store", "Aurora Store", "Aurora Store", "极光商店")
            add("app.revanced.android.youtube", "YouTube ReVanced", "YouTube ReVanced", "油管", "yt", "revanced")
            add("eu.kanade.tachiyomi", "Tachiyomi", "Tachiyomi", "漫画")
            add("app.mihon", "Mihon", "Mihon", "Tachiyomi", "漫画")
            add("com.osfans.trime", "同文输入法", "Trime", "Rime", "中州韵")
        }

    fun entry(packageName: String): ScopeAppEntry? = entries[packageName]

    fun displayName(
        packageName: String,
        isChineseLocale: Boolean,
    ): String? = entries[packageName]?.displayName(isChineseLocale)

    fun matchesTerm(
        packageName: String,
        term: String,
    ): Boolean = entries[packageName]?.matchesTerm(term) == true

    fun size(): Int = entries.size
}
