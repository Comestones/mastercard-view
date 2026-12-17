# Mastercard 汇率微件

[下载签名 APK](https://github.com/Comestones/mastercard-view/raw/refs/heads/main/MastercardView.apk) · Android 12 及以上 · 2×2 桌面微件

安装后打开「Mastercard 汇率」，按系统提示添加到主屏幕。也可以长按 Pixel 桌面空白处，在「微件」里找到它。

汇率来自[快易理财网的万事达美元卡人民币历史汇率](https://www.kylc.com/huilv/cardtrend/mastercard/usd/cny.html)。大号数字表示消费 **1 元人民币折合的美元金额**，保留 8 位小数。箭头表示相较上一自然日的变化。日期采用网站报价日，当天尚未公布时显示最近一期。

## 使用

- 点曲线，在近一个月和近 7 天之间切换。每个日期只有一个点，重复刷新会更新同日数值。
- 点右上角刷新。首次添加时请求数据，之后按 24 小时周期交由系统调度。省电模式、断网可能延迟更新。
- 点汇率数字，在浏览器打开数据来源。网络或解析失败时保留上一次有效的报价和曲线。

## 手机存储

同一用户的所有实例共享一份记录和周期选择。应用在私有目录原子替换一个文件，内容为 8 字节头和最多 31 条每日记录，每条 8 字节，合计至多 256 字节。文件系统占用和 Android 管理的安装空间另计。移除最后一个微件时删除记录并取消待执行任务。

仅申请联网及读取网络状态权限。应用直接访问快易，曲线在内存绘制，无数据库、广告、分析服务或网页落盘。数据供参考，实际入账以发卡行账单为准。本项目与 Mastercard 和快易理财网无隶属关系。

## 本地构建

Windows 上配置 JAVA_HOME、KOTLIN_HOME 和 ANDROID_HOME。已验证 JDK 17、Kotlin 命令行编译器 2.5.0、Android SDK Platform 36 和 Build Tools 36.0.0。

~~~powershell
.\build.ps1
.\build.ps1 -Live -Sign -NewKey
.\build.ps1 -Sign
~~~

第一条执行离线测试并生成 .build\out\unsigned.apk。第二条适合首次签名，额外检查真实网页，第三条复用已有签名。签名 APK 输出到项目根目录。签名文件保存在当前 Windows 用户的 %LOCALAPPDATA%\MastercardView\signing，口令由 DPAPI 保护。更新已安装的应用需要同一签名密钥。
