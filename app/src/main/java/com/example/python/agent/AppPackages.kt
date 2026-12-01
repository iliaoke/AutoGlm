package com.example.autoglm.agent

object AppPackages {
    val MAP: Map<String, String> = mapOf(
        // Social & Messaging
        "微信" to "com.tencent.mm",
        "QQ" to "com.tencent.mobileqq",
        "微博" to "com.sina.weibo",
        // E-commerce
        "淘宝" to "com.taobao.taobao",
        "京东" to "com.jingdong.app.mall",
        "拼多多" to "com.xunmeng.pinduoduo",
        "淘宝闪购" to "com.taobao.taobao",
        "京东秒送" to "com.jingdong.app.mall",
        // Lifestyle & Social
        "小红书" to "com.xingin.xhs",
        "豆瓣" to "com.douban.frodo",
        "知乎" to "com.zhihu.android",
        // Maps & Navigation
        "高德地图" to "com.autonavi.minimap",
        "百度地图" to "com.baidu.BaiduMap",
        // Food & Services
        "美团" to "com.sankuai.meituan",
        "大众点评" to "com.dianping.v1",
        "饿了么" to "me.ele",
        "肯德基" to "com.yek.android.kfc.activitys",
        // Travel
        "携程" to "ctrip.android.view",
        "铁路12306" to "com.MobileTicket",
        "12306" to "com.MobileTicket",
        "去哪儿" to "com.Qunar",
        "去哪儿旅行" to "com.Qunar",
        "滴滴出行" to "com.sdu.didi.psnger",
        // Video & Entertainment
        "bilibili" to "tv.danmaku.bili",
        "抖音" to "com.ss.android.ugc.aweme",
        "快手" to "com.smile.gifmaker",
        "腾讯视频" to "com.tencent.qqlive",
        "爱奇艺" to "com.qiyi.video",
        "优酷视频" to "com.youku.phone",
        "芒果TV" to "com.hunantv.imgo.activity",
        "红果短剧" to "com.phoenix.read",
        // Music & Audio
        "网易云音乐" to "com.netease.cloudmusic",
        "QQ音乐" to "com.tencent.qqmusic",
        "汽水音乐" to "com.luna.music",
        "喜马拉雅" to "com.ximalaya.ting.android",
        // Reading
        "番茄小说" to "com.dragon.read",
        "番茄免费小说" to "com.dragon.read",
        "七猫免费小说" to "com.kmxs.reader",
        // Productivity
        "飞书" to "com.ss.android.lark",
        "QQ邮箱" to "com.tencent.androidqqmail",
        // AI & Tools
        "豆包" to "com.larus.nova",
        // Health & Fitness
        "keep" to "com.gotokeep.keep",
        "美柚" to "com.lingan.seeyou",
        // News & Information
        "腾讯新闻" to "com.tencent.news",
        "今日头条" to "com.ss.android.article.news",
        // Real Estate
        "贝壳找房" to "com.lianjia.beike",
        "安居客" to "com.anjuke.android.app",
        // Finance
        "同花顺" to "com.hexin.plat.android",
        // Games
        "星穹铁道" to "com.miHoYo.hkrpg",
        "崩坏：星穹铁道" to "com.miHoYo.hkrpg",
        "恋与深空" to "com.papegames.lysk.cn",
        // System & International Apps
        "AndroidSystemSettings" to "com.android.settings",
        "Android System Settings" to "com.android.settings",
        "Settings" to "com.android.settings",
        "Chrome" to "com.android.chrome",
        "chrome" to "com.android.chrome",
        "Google Chrome" to "com.android.chrome",
        "Clock" to "com.android.deskclock",
        "Contacts" to "com.android.contacts",
        "Files" to "com.android.fileexplorer",
        "Gmail" to "com.google.android.gm",
        "Google Maps" to "com.google.android.apps.maps",
        "Telegram" to "org.telegram.messenger",
        "Twitter" to "com.twitter.android",
        "X" to "com.twitter.android",
        "WeChat" to "com.tencent.mm",
        "wechat" to "com.tencent.mm",
        "WhatsApp" to "com.whatsapp",
        "Whatsapp" to "com.whatsapp",
    )

    fun getPackageName(appName: String): String? = MAP[appName]
}
