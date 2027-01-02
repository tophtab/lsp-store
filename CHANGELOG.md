# Changelog

从 1.0.5 起使用「增加 / 减少 / 修复」三个分类。

## 1.19.0

增加：

- 首页与探索搜索支持按宿主应用名称、常用昵称或包名查找模块；详情页作用域标签显示应用友好名称，支持点击切换包名显示、长按复制。
- 模块详情页菜单新增「分享模块」，可直接分享模块来源链接，支持全部 14 种语言。

减少：

- 清理宿主应用搜索中过短的拼音首字母与双字母缩写别名，减少无关模块误匹配。

修复：

- 修正酷安的错误搜索别名，替换为「小绿书」。

## 1.18.0

增加：

- 自定义下载镜像支持一键清除，并统一镜像选择、显示与下载地址的回退解析；自定义镜像测速与下载强制使用 HTTPS。
- 设置页 Shizuku 状态支持点击重新授权与刷新。

减少：

- 优化首页货架搜索、已安装模块扫描合并与详情页并发加载和缓存，减少列表卡顿与重复请求。

修复：

- 修复等待系统确认的安装项提前从「更新」列表消失的问题，保留「待确认」状态标签并避免重复触发「全部更新」。
- 修复 WebDAV 同步并发覆盖与设备本地安装/引导设置被误同步的问题。
- 修复详情翻译版本同步与富文本更新说明、AI 缓存校验、README 徽章与表格链接解析、引导页通知权限回退，并补齐下载/安装错误、安装日志、变体标签与 AI 错误的本地化。
- 限制分页加载页数上限并改用固定线程池、限制 README HTML 嵌套深度，降低异常仓库响应导致的资源耗尽风险。

## 1.17.2

增加：

- 无。

减少：

- 无。

修复：

- 修复 Shizuku 安装会话结束或超时解绑时 `destroy()` 未触发的问题（补齐固定事务码 `16777114`），避免 `:shizuku_installer` 远程服务进程在后台残留并持续占用内存。

## 1.17.1

增加：

- 无。

减少：

- 模块详情支持同包名并发请求合并、短期缓存与 ETag 304 条件请求；DeepL / 微软 HTML 翻译支持批量发送与在途请求去重，减少重复下载与翻译开销。
- 优化 README 列表解析、模块详情派生状态与 APK 资源过滤缓存、安装进度动画与安装历史吸顶渲染，减少界面卡顿。

修复：

- Shizuku IPC 移至后台线程执行，补齐服务绑定、空闲与子进程超时保护并池化复用 UserService 连接，降低安装卡死与断连风险。
- 设置读写、WorkManager 调度、关于页诊断统计与详情页启动 Intent 查询移至后台线程；WebDAV 同步补齐主线程安全边界校验；自动翻译先检查设置再卸载语言检测，减少无效后台开销。

## 1.17.0

增加：

- 设置中「静默安装」升级为三段式「安装方式」选择器（`系统 | Shizuku | Root`），新增 Shizuku 后端，通过 UserService 流式执行 `pm install` / `pm uninstall`，无需系统安装弹窗，也无需 Root。
- Shizuku 可作为后台自动更新的静默安装后端；「关于 → 诊断」同步显示当前安装方式。
- 兼容旧版 `root_install` 设置与 WebDAV 备份字段，并补齐全部 14 种语言字符串。

减少：

- 移除无用的 `settings_root` 设置项，统一由「安装方式」管理安装后端。

修复：

- 无。

## 1.16.1

增加：

- 无。

减少：

- 模块索引刷新与 WebDAV 同步支持条件请求（HTTP 304 / ETag），内容未变化时复用本地数据，减少重复下载与流量消耗。
- 移除页面人为的最大宽度限制，宽屏与平板下内容排布更充分，触控目标尺寸回归紧凑自然。

修复：

- 测速失败的镜像会被自动剔除，并收紧 RangeProbe 超时时间，减少下载卡在不可用镜像的情况。
- 目录搜索、库与作者页扫描、HTML 解析、下载启动 I/O 与磁盘持久化移至后台执行并细化锁粒度，减少界面卡顿。

## 1.16.0

增加：

- 设置中新增「下载加速」：支持官方 LSPosed CDN、GitHub 直连、自动优选（按测速轮换可用镜像）与自定义 HTTPS 镜像，下载失败时自动回退。
- AI 与翻译的 API Key、WebDAV 凭据改用 Android KeyStore 加密后存储。
- 完善的 Material 3 界面适配：对比度、字体缩放、TalkBack 无障碍语义与平板布局。

减少：

- 无。

修复：

- 模块源地址只允许 HTTP/HTTPS，HTTP 客户端强制 HTTPS 并禁止 SSL 重定向。
- 优化主线程响应、缓存 I/O 与网络并发，减少界面卡顿。

## 1.15.2

增加：

- 启用全新的矢量「鱼签」应用图标（支持自适应与单色主题图标），并更新默认深海青主题的浅色、深色、AMOLED 配色及启动页背景。

减少：

- 无。

修复：

- 静默 Root 安装默认仅安装到当前用户空间（`--user`），避免同时装入工作资料、应用分身等其他用户空间。

## 1.15.1

增加：

- 无。

减少：

- 无。

修复：

- AI 设置的接口地址省略 `http://` 或 `https://` 时自动补全为 `https://`（例如 `api.deepseek.com/v1`），显式写出的 `http://` 仍按明文访问。

## 1.15.0

增加：

- AI 设置新增「启用 AI」总开关，关闭时在模块详情页隐藏 AI 区块并保留已存配置，主设置页区分显示「已配置 / 已关闭 / 未配置」。
- 模型选择弹窗新增实时搜索过滤，并支持在无匹配或接口不支持 `/models` 时直接使用自定义模型名。
- 取消 WebDAV 同步间隔的 168 小时上限，支持任意不小于 1 的整数小时。

减少：

- 精简 AI 设置、WebDAV 同步与模块来源等二级设置页中的冗余说明文字与重复小标题。

修复：

- 允许明文 HTTP 访问，修复局域网或本地 OpenAI 兼容代理无法获取模型列表及调用 AI 接口的问题；同时兼容末尾带 `/models` 的接口地址并校验 URL 格式。
- 统一 AI 设置、WebDAV 同步与模块来源页面的卡片布局、按钮位置与单行设置项高度，修复旧版 AI 设置中「模型」输入框与选择栏重复显示及行高偏高的问题。

## 1.14.0

增加：

- AI 设置中的模型改为从接口获取：点击「模型」一行会请求当前接口的 `/models` 列表，直接在弹窗里选择，不再需要手动输入。
- 接口地址与 API Key 改为必填，保存、测试与获取模型前都会校验；API Key 留空时仍沿用已保存的密钥。
- API Key 输入框标签精简为「API Key」。

减少：

- 无。

修复：

- 无。

## 1.13.0

增加：

- 模块详情页重新设计：Hero 卡片更紧凑，包名可点击复制，并展示已安装版本、安装包大小、星标与版本数量；作用域标签过长时自动折叠。
- 资源与版本选择器展示变体标签、推荐标记、安装包大小、下载量与发布时间；版本列表标出当前已安装的版本。
- 已安装且带桌面入口的模块在安装按钮旁新增「打开应用」；安装按钮滚出屏幕后，右下角悬浮按钮继续提供安装、更新或取消操作。
- 更新日志与 README 渲染增强：支持 GitHub 提示块、任务列表、带链接的徽章与图片、深浅色 `<picture>` 图片、居中内容、截图表格画廊、横向滚动表格与图片预览；AI 解读改为分节与列表展示。

减少：

- 无。

修复：

- 无。

## 1.12.17

增加：

- 无。

减少：

- 无。

修复：

- 已安装页刷新时改为逐页流式更新列表，不再等待整个索引下载完成；已显示的更新项保持原有顺序，新发现的更新追加到末尾，列表不再随刷新跳动，也不再自动滚回顶部。

## 1.12.16

增加：

- 无。

减少：

- 检查更新间隔的预设选项从 5 个（1/2/3/5/7 天）精简为 3 个（1/3/7 天）。

修复：

- 无。

## 1.12.15

增加：

- 无。

减少：

- 移除设置页探索模式的未使用说明与孤立字符串，所有语言版本同步精简各设置项说明文字。

修复：

- 设置页检查更新间隔：移除单独的「自定义」分段，改为长按预设选项自定义小时数；自定义值替换最接近的预设段显示并保留长按提示。

## 1.12.14

增加：

- 无。

减少：

- 无。

修复：

- 仓库与浏览列表：为仓库页「最近更新」与「星标最多」分离独立的 `LazyStaggeredGridState` 并在切换分页/搜索视图时重置列表与动画器，同时对 `LazyVerticalStaggeredGrid` 补齐 `clipToBounds`，修复从详情页返回后切换分页时旧卡片叠加残留并覆盖顶部搜索栏与分段控件的问题。

## 1.12.13

增加：

- 无。

减少：

- 无。

修复：

- 下载与安装：取消全部下载后队列任务不再重启或记为失败；下载超时真正生效（含无日志目录路径）；清理/失效时先结束残留任务；APK versionCode 合并 `versionCodeMajor`。
- WebDAV 与备份：更换服务器地址/用户名或清空地址时清除旧密码；仅持久化显式变体偏好，合并/覆盖恢复保留本机 `confirmedInstall` 与签名，并采纳传入的显式偏好；强制刷新绕过 OkHttp 磁盘缓存，清理缓存时同步驱逐并解除 Coil 的缓存引用；记录真实刷新来源。
- 仓库与设备识别：单包变更与全量扫描串行化；忽略空签名模块；弱 PackageManager 种子在探测匹配后应用；仅在合格已安装包中选举仓库副本；legacy 模块检查 APK 标记，Vector 3.x+ 映射 API 102；翻译跳过空白 HTML 片段并识别 `Hant` 脚本。
- 界面与状态：待确认项不再触发周期性对账，运行中行不计入「全部更新」；更新通知点击在配置变更后不丢失；单主版本线时才过滤版本行并剥离大写 `V` 前缀；空 feed 时保留首页头部；详情/浏览/收藏监听安装与包变化并在刷新失败时保留内容；设置页连续收集翻译设置、保留长按间隔、旋转不丢状态、补 `imePadding` 并在 `appScope` 上保持 WebDAV 变更；修复若干排版与离线可恢复列表问题。

## 1.12.12

增加：

- 无。

减少：

- 移除已安装页仅剩单栏时的单独标题样式，始终保留「仓库中」和「未找到仓库」两个分栏，搜索与切换时界面保持稳定。

修复：

- 无。

## 1.12.11

增加：

- 无。

减少：

- 移除底部导航栏与侧边导航栏「已安装」图标上的更新数量角标，保持导航栏简洁（可用更新仍置顶显示在已安装页顶部与「全部更新」悬浮按钮中）。

修复：

- 无。

## 1.12.10

增加：

- 仓库索引增量刷新与流式首屏：支持第 1 页 ETag 短路与发布时间水线增量拉取、5 分钟跨重启冷却期、HTTP/2 并发分页提速、全量刷新第 1 页先上屏、非阻塞异步落盘及启动缓存预热。
- 模块详情页新增 2 分钟内存 LRU 缓存（手动刷新可跳过）。

减少：

- 移除 Ktor 客户端依赖并统一迁移至 OkHttp；移除 `material-icons-extended` 依赖并内联已使用的 32 个图标；按已支持语言裁剪 `resources.arsc`，显著缩小 APK 体积。

修复：

- 修复 WebDAV 周期同步在重试耗尽后停止调度的问题，并将启动同步移至前台避免后台 Worker 重复触发。
- 修复后台自动更新与安装边界问题：适配 Android 15+ `dataSync` 前台服务超时并在后台自动更新时不启动前台服务；在批量更新完成或自更新前再记录冷却时间；后台自动清理超过 24 小时的过期挂起安装；保留现代 libxposed 模块标记、监听包卸载事件并收紧自动备份允许列表。
- 优化启动、扫描与界面性能：按需懒加载容器组件、持久化已安装模块指纹以加速增量扫描、将列表排序与缓存统计移出主线程，预模糊星空壁纸并在后台暂停流星动画。

## 1.12.9

增加：

- 无。

减少：

- 无。

修复：

- 修复 WebDAV 同步与备份：云端下载遇到库冲突时会回滚已应用的设置，避免本地库与云端设置不一致；恢复和持久化备份时会规范化设置值并校验哈希；重置同步周期后会先等待完整周期再执行。
- 修复下载与安装稳定性：取消、清理和保留策略到期时的文件竞态；从镜像回退时丢弃上一来源的分片再续传；修正下载通知进度与后台服务停止；加固安装任务恢复、批量安装取消、APK 探测与 ZIP 解析的边界处理。
- 修复 README 显示与链接：保留多行代码块的缩进和换行，去除高亮 `<span>` 包装，正确处理表格表头与引用块内的嵌套内容，并规范化相对链接与 GitHub 文件链接。
- 修复设置与界面交互：点击当前已保存的调色板色块会关闭动态取色；WebDAV 保存时正确复位同步状态并禁用输入；跳过引导立即完成；从详情页安装完成后不再重复弹出完成提示。
- 优化性能与启动：首帧直接读取主题和引导状态，避免深色模式启动时白屏闪烁；AI、翻译、WebDAV、设置和安装历史的读写移到后台并合并重复读取。

## 1.12.8

增加：

- 无。

减少：

- 无。

修复：

- 修复下载保留时间设为 0（或有限周期到期）时，私有缓存目录中的 APK 未随保留策略清理，导致设置页仍显示「已下载的 APK」占用的问题；保留时间为 0 时会在安装完成、取消或清理时自动移除不再使用的缓存 APK，同时保护正在下载和待确认安装的包。
- 设置页的已下载 APK 占用大小会在清理、下载或安装结束后自动刷新。

## 1.12.7

增加：

- 无。

减少：

- 无。

修复：

- 修复后台自动更新周期调度：新建或重置周期任务时改为先等待完整检查间隔再执行，单次检查重试耗尽后不再终止周期任务，WebDAV 同步仅在更新调度参数确实变化时才重置周期，并增加本地冷却时间避免自更新杀进程后下次打开 App 立刻重复触发自动更新。
- 仅在带自启动管理的厂商 ROM（如 MIUI/HyperOS、OPPO、vivo、华为/荣耀等）上提示手动开启自启动，AOSP/Pixel 等系统不再弹出多余提示。

## 1.12.6

增加：

- 无。

减少：

- App 不再通过 Root 修改系统的自启动开关，切换到「仅通知」或「自动安装」时统一提示「请手动开启自启动」。
- 移除 MIUI/HyperOS 自启动检测和「自启动已开启」提示，不再依赖厂商私有 AppOps。

修复：

- 修复手动关闭自启动、切回「自动安装」后仍被当作已开启的问题。

## 1.12.5

增加：

- 无。

减少：

- 自动安装不再在每次启动时检测并补开自启动，只在切换到该模式时处理。

修复：

- 修复 MIUI/HyperOS 自启动检测：开关未显式开启（系统返回默认值）时按关闭处理，不再误判为已开启。
- 切换到「自动安装」时会通过 Root 补开自启动并提示「自启动已开启」；仅通知或补开失败时提示「请手动开启自启动」。
- 小米手机刷非 MIUI ROM 时不再误提示需要自启动。

## 1.12.4

增加：

- 切换到「自动安装」时，通过 Root 把 MIUI/HyperOS 系统自启动从关闭改为开启后，提示「自启动已开启」；App 启动时自动补开同样提示。
- 切换到「仅通知」且自启动未开启时，提示后台更新需要自启动。

减少：

- 无。

修复：

- 无。

## 1.12.3

增加：

- 无。

减少：

- 「已安装」页移除单独的导入页面：未找到仓库的模块改为在每行显示链条图标，点击即可在当前页选择仓库模块关联；已关联或改名的模块仍可在「更多」菜单中取消关联。

修复：

- 已安装行的按钮顺序恢复为「关联」在前、「打开应用」在后。

## 1.12.2

增加：

- 无。

减少：

- 无。

修复：

- MIUI/HyperOS 关闭自启动时，自动安装模式现在会通过 Root 自动开启同一项系统权限，App 进程被系统回收后仍能按周期检查并静默更新，无需再手动进入系统设置；仅通知模式在没有 Root 时仍提示需要开启自启动。

## 1.12.1

增加：

- 无。

减少：

- 精简详情页右上角「更多」菜单：移除「收藏 / 取消收藏」「分享」「打开应用」与「应用信息」，收藏仍可从顶栏按钮操作。

修复：

- 无。

## 1.12.0

增加：

- 重构应用配色体系并在设置 → 外观与引导页提供四套色卡切换：默认「深海青」、以及「现代钴蓝」「极简黑白」「群星夜色」（星云渐变色卡，统一收编进 `SettingsRepository` 并纳入 WebDAV 同步，兼容旧版配置无缝迁移）。
- 全面升级核心组件与页面交互：卡片改为干净色调抬升与发丝边框、分段器改为柔和滑块轨道、搜索框改为胶囊样式并补齐已安装页一键清除按钮；已安装页单分段隐藏冗余通栏按钮并区分「可更新 / 已是最新」分组；底部与侧边导航使用空心/实心图标对并在「已安装」展示可更新数量角标；二级页面加入轻快过渡动画；仓库与探索页长按忽略后提供 Snackbar 撤销；详情页顶栏加入快捷收藏，下载按钮与行进度胶囊升级为双层裁剪高对比渲染；设置页精简为「外观 / 下载与安装 / 更新 / 翻译与 AI / 探索 / 存储与备份 / 高级」并在检查间隔提供显式「自定义」按钮。

减少：

- 无。

修复：

- 修复模块详情页 Hero 卡片误用 `isSystemInDarkTheme()` 与 README 暗色检测在手动切主题或群星模式下不准确的问题。
- 修复 `HomeViewModel` 未监听包安装/卸载广播导致仓库页「已安装」状态不实时刷新的问题。
- 修复详情页对无桌面入口模块显示无效「打开应用」菜单、已安装页与详情页多处 `startActivity` 缺少异常保护、AI 状态旋屏丢失与配置变更不同步、设置页开关行无法整行点击及标题字号倒置、外观互斥项未正确禁用提示、引导页权限列表双层分割线等问题。

## 1.11.0

增加：

- 「已安装」页面右上角新增「更新历史」入口：本机记录所有手动、批量与后台自动安装/更新/重装/降级及失败记录（最多 200 条，不参与 WebDAV 同步）；行内展开可查看跨版本更新日志或失败详情，长日志滚动时模块标题吸顶。
- 新增「探索」模式，在设置 → 探索里提供「关闭 / 替换仓库 / 添加」三态选择、已看模块冷却期（3 / 7 / 14 / 30 天）与重置浏览记录。探索页复用仓库页布局与全量搜索能力，主列表过滤已忽略、已安装、已收藏及冷却期内已看模块，分别记住「最近更新」与「最多星标」滚动锚点，下拉或再点底栏图标刷新队列。
- 模块卡片的「已安装 / 已收藏 / 已看」状态统一以同款文字标签放在底栏右侧箭头旁；探索页本轮操作过的卡片原地保留并降为 80% 透明度，下次刷新退场。

减少：

- 无。

修复：

- 无。

## 1.10.4

增加：

- 无。

减少：

- 页面提示统一精简为「结果 + 必要对象」：无安装器、包名不匹配、变体原因、桌面图标、后台更新自启动、WebDAV 各类错误等 24 条提示删除了解释性从句，中文最长约 12 字、英文约 40 字符，Android 12+ 不会再被系统截断。
- 批量更新失败只提示「失败：N」，不再最多拼三行「模块名: 原因」；逐模块失败仍显示在「已安装」列表的行状态里。
- 安装、下载、卸载失败不再把安装器或异常返回的原文塞进提示：提示改为本地化短句，原始文本只写 logcat。
- 所有提示统一使用短时长：只为多行批量摘要保留的长时长已删除。

修复：

- 无。

## 1.10.3

增加：

- 无。

减少：

- 各页面的短提示（诊断信息已复制、批量安装摘要、保存失败、通知权限被拒等）改用系统原生 Toast：页面底部不再压一条 Snackbar，也不再为提示保留常驻宿主组件和协程作用域。Toast 由系统绘制并自动收尾，Android 12+ 最多两行，批量失败摘要这类长内容由系统截断。

修复：

- 无。

## 1.10.2

增加：

- 设置 → 更新改为「关闭 / 仅通知 / 自动安装」三选一：两种启用状态共用同一个周期检查，仅通知无需 Root，自动安装通过 Root 静默完成；关闭 Root 时自动降级为仅通知，自动安装期间 Root 不可用会在重试耗尽后发出失败提醒。MIUI/HyperOS 上未开启系统自启动时，切换模式会提示开启，避免 App 关闭后后台检查不运行。

减少：

- 无。

修复：

- 模块详情页在未配置 AI 模型时不再显示空的「AI」区块，标题、按钮和间距都不占位；配置入口仍在 设置 → AI。

## 1.10.1

增加：

- 无。

减少：

- 无。

修复：

- 重新发布 1.10.0 的内容，修复模块索引未收录 1.10.0 的问题；功能与 1.10.0 相同。

## 1.10.0

增加：

- 模块详情页新增「AI」区块：通俗解释，以及针对本机的安装建议（推荐 / 可选 / 没必要 / 不建议）。默认 DeepSeek，可换任意兼容 OpenAI 接口的服务，在设置 → AI 里配置接口、模型和 Key，并提供「保存并测试」。
- 外观设置新增「群星星空」主题，默认关闭。

减少：

- 无。

修复：

- 无。

## 1.9.1

增加：

- 无。

减少：

- 无。

修复：

- 仓库页和已安装页的搜索支持空格分词：输入 `抖音 微信` 会匹配同时包含这两个词的模块，不再把空格当成必须连续出现的普通字符。
- 已安装页统一按仓库标题、包名、摘要和已安装名称、包名、描述匹配，多个词可以跨两侧组合；更新行使用同一规则。

## 1.9.0

增加：

- 仓库页搜索框右侧新增「收藏」和「已忽略仓库模块」入口，已安装页搜索框右侧新增「已忽略更新模块」入口，不用再进设置页翻找（#107）。

减少：

- 设置页不再有「资料库」分组，原来的入口都移到了仓库页和已安装页的搜索框旁。
- 移除「最近浏览」：不再记录浏览过的模块，也不再提供列表。已有备份文件仍可正常导入导出。

修复：

- 无。

## 1.8.0

增加：

- 设置的「下载」分组新增「下载保留时间」，位于「同时下载数」下方，提供 0、1 周、2 周、4 周和 ∞ 五档；默认 ∞，永久保留。

减少：

- 按保留期限自动清理商店导出的 APK，支持默认下载目录和自选目录；选择 0 时清理已有副本并停止保留新副本，安装照常进行，其他文件不受影响。

修复：

- 下载导出任务快速完成后，不再阻止后续再次导出 APK。

## 1.7.3

增加：

- 无。

减少：

- 无。

修复：

- 键盘弹出时，「已安装」「仓库」「设置」页的列表底部不再多出一条与底部导航栏等高的空白带，列表一直铺到键盘上沿。

## 1.7.2

增加：

- 无。

减少：

- 已安装列表、详情页和更新检查共用同一份安装索引与变体结果，同时打开多个页面不再重复扫描已安装应用。
- README 只解析一次结构，折叠块和表格在滚动到可见时才渲染，长 README 的详情页打开更快。
- 删除无引用的对话框、设置读写、DTO 字段与重复的状态拷贝，减少界面刷新时的无用工作。

修复：

- 補齊繁體中文缺少的兩條翻譯（倉庫版本過舊提示、已忽略更新提示）。

## 1.7.1

增加：

- 无。

减少：

- 清理未使用的前端组件和辅助函数，统一首页与已安装页的加载、菜单和卸载展示，并拆分已安装、设置、详情页面及更新、变体、翻译和 APK 探测职责。

修复：

- 仓库首页、搜索结果和作者页的长按忽略改为按住 400 毫秒后开始缩小变淡，再用 100 毫秒完成反馈；满 500 毫秒震动并显示提示，在原卡片边界内松手才忽略。
- 移出卡片、加入第二根手指或触摸中断会取消本次忽略；接管后持续消费触摸直到全部手指抬起，修复跨卡片多指取消后误滚动、误刷新或误忽略。
- 取消后卡片恢复，每次新按压重新计算宽限时间；手势计时不受系统动画倍率影响。忽略后的卡片淡出和相邻卡片补位更连贯，最后一项也会完成淡出后再显示空状态。

## 1.7.0

增加：

- 忽略列表支持添加关键词：模块标题、包名或简介命中关键词时从所有仓库浏览列表隐藏；已安装模块和更新检查不受影响，列表显示每个关键词当前的匹配数量。
- 后台检查间隔支持 1–168 小时的任意整点值：长按预设间隔输入小时数，自定义值不再占用预设选中态，并在设置行显示当前小时数。

减少：

- 下载进度最多每 100 ms 更新一次，前台通知的纯进度更新最多每秒一次；开始、暂停、恢复、取消、失败和完成仍立即发布。
- 资料库无关字段写入不再触发关联集合、忽略关键词和 APK 状态计算；首页只在索引、忽略集合或关键词变化时重新排序。
- 打开详情页和结算安装确认只查询相关包名；完整扫描复用未变化应用的标签、metadata 和 APK 标记。
- 多 APK 选择只在自动选择信息不足时探测；单个 APK 或能唯一确定的历史类型直接进入下载安装。
- 自动更新完成汇总改用低重要性静默通知，不再播放提示音或震动。

修复：

- 已取消、已清理或已被重试替代的下载回调不能再覆盖新任务；等待中的进度订阅只观察本任务并交付最终字节数。
- APK Range 探测按请求区间限制读取并校验长度与区间；同资产请求锁在使用者退出后回收，失败缓存限制为 500 项并保留 10 分钟。
- 重叠的索引刷新复用已完成的成功结果；索引、安装列表和探测缓存使用临时文件原子替换，清理后旧请求不能写回缓存。
- 应用图标在后台读取和转换，缓存按包名、更新时间和尺寸失效；README 在后台解析并按块懒加载。
- 计数文案改用复数资源，按实际数量选择语言形式；清理未使用字符串，并将简体与繁体中文的“静默安装”说明更新为“通过root权限静默安装和更新APK”。

## 1.6.0

增加：

- 详情安装、单项更新、全部更新和后台自动更新共用应用级任务状态，覆盖准备、排队、下载、等待安装和待确认；任务关联仓库包名与 APK 实际包名，并在进程重启后恢复 pending。
- 明确 APK 偏好与本机确认的安装来源独立保存；恢复自动选择保留成功记录，备份继续保存用户偏好，合并保留本机确认，替换清除旧确认。
- 详情按钮依据当前所选 APK 显示安装、更新、重新安装或降级安装；自动版本随刷新跟随最新，手选历史版本保持不变。
- 后台检查间隔支持长按分段控件自定义小时数（1–168 小时），自定义值时显示当前小时数，不再局限于整天预设。

减少：

- 同一模块的重复请求不再重复下载、安装，也不计入本批的新任务；外部安装待确认期间禁用重复提交。
- 点击默认 APK 不再自动固定变体偏好，安装成功也不覆盖用户明确选择。
- 「自动更新完成」汇总通知改到独立的低重要性静音渠道，不再播放提示音或震动；需要用户处理的更新仍走原来的提醒渠道。

修复：

- 依据 PackageManager 确认的包名、版本和更新时间保存实际来源 release，修复 release 4571 内版本码 4559 的 APK 安装后循环提示更新；同一 tag 的重新发布、后续新 release 及外部替换仍可检测。
- 批量交接给外部安装器后显示“批量更新请求已处理”，全部确认成功才显示“全部模块更新完成”；失败、跳过和取消仍优先提示，其他模块继续处理。
- pending 和回调携带任务 ID，返回前台只结算此前待确认的任务；旧任务的取消、进度和完成回调不会清理随后开始的新任务。
- 等待安装槽位的模块可以取消，不影响其余批量任务；外部安装取消时先使该 APK 缓存失效，再释放任务，避免清理到新一轮下载。
- 各入口先读取共享探测缓存，相同资产的并发探测合并；详情只接收当前 release 的当前请求结果，推荐 APK 在资源列表首位。
- 缺少最新版本资源时不自动替换成较低版本，手选资源被移除时显示不可用；旧资产偏好迁移后不会在恢复自动选择时被再次恢复，旧“不适用”结论清理也保留已有偏好。
- 下载完成后直接交给安装器，不再按包名、模块声明或设备兼容性拦截，也不添加警告或二次确认；所有 APK 都可手选。
- 手选 APK 保存稳定的文件身份，MiCTS / VISTrigger 等同包名不同 flavor 不再在下次更新时切回默认包；探测失败也保留选择。
- 安装器返回失败或未完成的安装被放弃后使该下载缓存失效，重试会重新下载，不必清空全部下载。
- 改包名后统一跟踪新包；旧包保留在设备上时也不会反复重装已更新的新包。详情主机的一次回退不再影响后续请求。
- 动态监听包变更，交互安装在应用回到前台后继续下一项；不再为批量更新中的每个模块重复打开未知来源设置。
- 断点续传收到缺少有效 `Content-Range` 的 `206` 响应时改为重新下载，不再把无法确认起点的数据追加到旧文件。
- 启动后补全 LSPosed API 或厂商 OS 信息时，详情页会重新计算默认 APK 和资源列表；可信变体也不再用旧探测结果禁用已选安装包。
- 「全部更新」和后台自动更新遇到 APK 改包名时，按安装包的实际包名记录安装状态并保存模块链接，包广播可以正常完成结算。
- 已安装列表的扫描不再一次性向 `PackageManager` 索取所有应用的 meta-data 与 provider：先取包列表，再逐个补全模块信息；单个包读取失败只影响它自己，包多时也不会让整次刷新失败。

## 1.5.5

增加：

- 仓库首页与作者页的模块卡片支持三秒长按直接忽略：不用再进详情页找「忽略模块」菜单，
  也不弹确认框，松手后卡片立刻从列表消失；普通点击和滚动不受影响。
- 多 APK 的 release 总会给出一个可安装的默认包，不再需要用户确认：**已安装的模块跟已装副本**
  （探针包名、`primaryCpuAbi`、libxposed 代际、`minSdk`），**未安装的模块跟设备**
  （ABI、LSPosed API、厂商 OS/Android 版本、`minSdk`）；设备也分不出来时按
  「原版构建 → OS/API 版本更高 → 下载量最高 → 文件名」排序。
- 详情页资源列表把默认包标成「推荐」，装之前就能看到会装哪个文件；换成别的仍然是一次点击。

减少：

- 无。

修复：

- 「全部更新」和后台自动更新不再跳过「变体分不出来」的模块：以前它们被标成跳过，既不下载也不安装，
  只在后台通知里列一下。
- 详情页一键安装、已安装页单项更新不再弹「此版本包含多个变体，请选择一个」对话框。
- 资源行的标签顺序统一成 ABI → API → minSdk（原顺序是 ABI → minSdk → API）。
- 详情页的默认 APK 跟随探测结果和已安装副本更新；手动选过的 APK 在仍然可用时保持优先，
  失效后回退到当前默认包，不再显示一个包却安装另一个。
- 详情页、已安装页的变体选择器、单条更新、「全部更新」和后台检查统一使用同一个「预期包名」：
  已安装模块用实际安装的包名，未安装模块用仓库包名；链接或改名的模块不再出现选择时可用、
  安装前被拒的情况。
- 预发布开关统一按仓库包名读取，并兼容旧数据里按已安装包名保存的记录；关闭时清理旧记录，
  更新列表、详情页和批量更新不再得出不同结论。

## 1.5.4

增加：

- 无。

减少：

- 无。

修复：

- 安装包自己声明的 `minSdk` 高于设备时不再拦截安装：详情页不再灰掉该候选、也不再禁用安装按钮，只在资源行留一句提示，装不装由系统安装器判断（#75）。
- 修掉随之暴露的误报：Android 11 起 `PackageManager` 不再描述 `minSdk` 高于自己的安装包，以前这种包会被判成「不是 Xposed 模块」直接拒装；本地门禁改为回退读安装包内的清单，仍按真实包名与 Xposed 声明判断（#75）。
- `minSdk` 提示的两个数字统一成 Android 版本号，不再出现「需要 Android 35+（你的是 14）」这种 API 级别与系统版本混用。

## 1.5.3

增加：

- 无。

减少：

- 无。

修复：

- 文件名里的 `minsdkNN` 标记不再作为硬门槛：它只排序并显示提示，是否可装由安装包自己的 `minSdk` 决定，作者写错文件名不会再让模块从更新列表消失、详情页安装按钮也不会因此禁用。
- 原生库 ABI 不匹配改为提示：安装不会因此失败，模块也可能不使用 native 部分，门禁与变体打分都不再拒绝。
- 文件名形似配套应用的 APK（`client`/`provider`/`bridge`/`demo` 等）在探测到包名一致或有 Xposed 声明后不再被灰掉，可以被选中安装。
- 连续三次安装失败不再写「不适用」结论：失败只让模块重新探测变体，模块始终留在更新列表，详情页仍可重试。
- 发布时间未知时不信任历史「不适用」结论，改为重新判断，避免模块再次被永久隐藏。
- 详情页的候选行与安装按钮使用同一个期望包名，不再出现「列表没灰、按钮却禁用」的不一致。

## 1.5.2

增加：

- 无。

减少：

- 无。

修复：

- 旧版本因 libxposed API 号而记下的「不适用」结论不再永久生效：升级后自动清除，模块重新出现在更新列表，详情页的安装按钮也不再被禁用（#65、#69）。
- 「不适用」结论只覆盖它被判断出来的那个版本：作者发布新版本后会重新检查，系统升级后此前因 minSdk 不兼容的模块也会重新判断（#69）。
- 详情页的安装按钮只看当前版本的判断结果，不再被历史结论锁死（#69）。

## 1.5.1

增加：

- 无。

减少：

- 无。

修复：

- 关联或改名的模块（安装包名与仓库包名不同）在「全部更新」中不再停在「等待安装」：安装阶段按仓库包名更新该行，成功与失败都会正确显示，轮到安装之前仍可取消。
- 正在下载时清除已下载 APK 不再让安装流程卡住：等待以取消结束并释放下载位。
- 模块详情页与「已安装」页对「有更新」的判断统一：版本号相同但重新发布的版本也会提示更新。
- 从更新通知进入「已安装」页后再旋转屏幕或重建界面，不再被强制弹回该页。

## 1.5.0

增加：

- 设置 > 资料库新增备份与恢复：可导出收藏、最近浏览、忽略项、跳过版本、预发布选择、手动关联和变体选择，导入时可选择合并或替换；设置和翻译 API 密钥不会写入备份（#59）。
- 设置 > 下载新增下载位置：默认 Download/LSP_Store，可通过系统文件夹选择器改到 SD 卡或其他文档提供方；选择跨重启保留，恢复默认会释放旧授权（#57）。
- Root 模式下卸载已安装模块改为静默卸载：应用内确认后通过 su 直接移除，失败时回退系统卸载页；非 Root 模式仍走系统确认页（#58）。
- 设置 > 关于整合原「应用信息与诊断」的全部内容；「Root 权限 / Root 静默安装」更名为「安装 / 静默安装」（#63）。

减少：

- 设置 > 资料库移除「导入已安装模块」入口；「已安装」页的导入入口保留（#61）。

修复：

- 提示条显示期间切换页面再返回时不再重复出现；提示在离开页面时即被消费（#64）。
- 已安装页在没有浮动操作按钮时不再在列表底部留出多余空白；有更新时仍会为按钮预留空间（#64）。
- Root 模式下的卸载确认按钮改为红底白字的破坏性按钮，与 Komi 最新设计一致（#64）。

## 1.4.0

增加：

- 设置 > 外观新增「隐藏启动器图标」：默认关闭。开启后 LSP Store 从启动器消失，可从
  LSPosed Manager > 模块 > LSP Store 重新打开，通知等后台功能不受影响（#52）。
- 可以忽略仓库中的模块：首页货架与搜索、作者页、收藏和最近浏览都不再显示该模块，但保持安装
  并仍可在「已安装」页管理；在 设置 > 忽略的仓库模块 里恢复。模块详情页的更多菜单新增
  「忽略模块 / 取消忽略」（#53）。

减少：

- 模块详情页的更多菜单去掉「刷新」（下拉刷新即可）和「忽略此版本」（已安装模块的更多菜单
  仍然提供）。
- 设置 > 资料库去掉「导入已安装模块」入口（「已安装」页的入口保留）。

修复：

- 翻译 README 时，翻译服务调整内联标记（链接、代码片段）的位置不再导致整篇翻译失败并退回
  原文；丢失、重复或未知的标记仍会被拒绝，避免标记错乱（#56）。

## 1.3.0

增加：

- 定期后台检查更新：默认关闭，可在设置里选择每 1 / 2 / 3 / 5 / 7 天检查一次，并可限定只在非计费
  网络下运行。发现新版本后发通知，点通知直达「已安装」页；通知按更新集合去重，权限被拒时不落
  签名，授予后同一批更新仍会提示（#45）。
- Root 用户可在后台静默安装更新（需同时开启「Root 静默安装」和「自动安装更新」）：沿用批量更新
  管线，本应用自身仍最后安装；没有 root 时只通知。后台检查忽略已忽略的模块、跳过的版本与不可用
  变体，与「已安装」页共用同一套判断。

减少：

- 无。

修复：

- 无。

## 1.2.0

增加：

- 「全部更新」把 LSP Store 自身排到最后安装：其余模块全部交给安装器后才更新本应用，避免替换
  正在运行的 APK 时进程重启打断整批更新（#48）。

减少：

- 无。

修复：

- 更新模块时不再因为 `module.prop` 里声明了更高的 libxposed API 而拒绝安装：按加载器的实际策略
  （`targetApiVersion` + `assets/xposed_init`）判断，声明值只参与排序并显示为警告（#47）。
- 识别 Vector 的 manager 包名（`org.matrix.vector.manager`），并修正版本号到 libxposed API 的映射：
  1.10/1.11 是 API 100，Vector 2.0 / 2.1 / 2.2 分别是 100 / 101 / 102。

## 1.1.9

增加：

- 自动翻译先判断内容语言：简介、说明和更新内容已经是应用语言时不再翻译，只把真正需要翻译的部分发给翻译服务。
- 详情页顶栏的翻译按钮改为开关样式：翻译中与已翻译时保持高亮，读屏会读出选中状态。

减少：

- 无。

修复：

- 切换底部标签后，之前在某个分区打开的模块详情、作者或库页面不会再跟着回来，标签总是回到列表页。
- 手动点「翻译」后，即使页面内容已经是当前语言（或中英混排）也会按请求翻译；翻译全部失败时按钮退回原文状态，不再显示成已翻译。

## 1.1.8

增加：

- 下载完成的 APK 会保存一份到公共 `Download/LSP_Store`，可在文件管理器中直接找到；设置里的「清除已下载的 APK」会同时删除私有缓存和这份副本。
- 单条更新的行可以按行取消和重试，与其他行互不影响。

减少：

- 最低支持版本提升到 Android 10（API 29），不再支持 Android 8.1 / 9。

修复：

- 单个模块更新时整页「更新」按钮会被禁用 180 秒的问题。
- 系统安装器被取消后 pending 安装记录不清除、模块从更新列表消失、必须重启应用的问题；现在会自动对账，下拉刷新也会立即触发一次。

## 1.1.7

增加：

- 无。

减少：

- 无。

修复：

- 已安装列表现在能识别使用新版 libxposed 声明方式的模块（例如 Wren）：这类模块不在 manifest 里声明自己，而是在 APK 内携带 `META-INF/xposed/` 标记，之前会被当成普通应用过滤掉。
- 识别时同时检查 base APK 和 split APK，以分包方式安装的模块也不会漏掉；已安装模块数量随之修正。

## 1.1.6

增加：

- 无。

减少：

- 下拉刷新所需的滑动距离从约 160dp 缩短到约 96dp，刷新指示器的移动距离也相应缩短；仓库、搜索结果、已安装和模块详情页一致。

修复：

- 无。

## 1.1.5

增加：

- 首次引导新增「读取应用列表」授权：部分国产系统（HyperOS、ColorOS 等）在 Android 的包可见性之外还单独管控应用列表，允许后才能识别已安装的 LSPosed 模块。

减少：

- 首次引导不再要求先授予「安装未知应用」权限才能完成；仍可在引导中提前授权，第一次安装时也会照常引导开启。

修复：

- 无。

## 1.1.4

增加：

- 平板横屏新增常驻的左侧导航栏：仓库 / 已安装 / 设置三个入口垂直居中、间距一致，进入模块详情时不再收起。
- AMOLED 纯黑默认开启，仍可在设置中关闭。

减少：

- 无。

修复：

- 平板竖屏恢复底部导航栏，与手机布局一致。
- 设置页在宽屏下，左右空白区域现在也能滑动。
- 已安装页、仓库页的列表末端和悬浮按钮不再被系统导航栏遮挡。
- 首次引导要求在授予「安装未知应用」权限后才能完成；欢迎页描述改为项目简介。

## 1.1.3

增加：

- 无。

减少：

- 无。

修复：

- 简介翻译的请求改为表单提交，与 Komi 的实现一致；长文本不再受 URL 长度限制。

## 1.1.2

增加：

- 无。

减少：

- 设置 → 翻译 的「已禁用」选项：翻译服务默认使用 Google，模块页是否翻译仍由「自动翻译」开关控制。

修复：

- 已安装页和仓库页的下拉刷新指示器不再压在搜索框和胶囊按钮上方，现在位于胶囊下方，并且只有列表区域能触发刷新。
- 设置页分区顺序调整为「外观 → 翻译 → 下载 → Root → 资料库 → 存储 → 高级」。

## 1.1.1

增加：

- 无。

减少：

- 设置 → 下载 中「同时下载数」下方的说明文字。
- 设置 → 翻译 中的「保存」按钮：选择服务商、输入密钥或切换自动翻译后立即生效并保存。

修复：

- 无。

## 1.1.0

增加：

- 每条更新行显示自己的下载进度、等待安装和安装状态，运行中可单独取消；「全部更新」进行中可随时停止。
- 设置 → 下载 可设同时下载数量（1–5，默认 3），批量更新与模块页安装共用这个上限。
- 设置 → 翻译 新增「自动翻译」开关：打开模块页时自动翻译描述，目标语言跟随应用语言。
- 平板和宽屏窗口改用侧边导航栏，手机仍保持底部导航栏。

减少：

- 无。

修复：

- Wi-Fi 断开、切换网络或应用进程被杀后，下载会从已下载的部分继续，不再从头开始或直接失败。
- 重新输入搜索词时，结果列表从顶部开始显示。
- 设置页顶栏多余的空白副标题。

## 1.0.6

增加：

- 无。

减少：

- 无。

修复：

- 从模块详情页返回时列表停在原处，不再跳回顶部。
- 仓库页选中的分段（最近更新 / 最热门）一起保留。

## 1.0.5

增加：

- 关于页源码卡片的箭头。

减少：

- 无。

修复：

- 已安装列表按应用名称排序。
- README 表格图片不再显示为 `OBJ`。
- 模块仓库同步补上截图，详情页截图不再 404。

## 1.0.4

### Fixed

- The "updated" time on module cards, the detail header and the "recently
  updated" sort no longer comes from GitHub's repo-level `updated_at`, which a
  star, a README edit or a metadata push refreshes. It now uses the publication
  time of the newest release (stable, pre-release or snapshot); modules that
  never published a release show no time and sort after the ones that did.
  HyperClipFix, for example, showed "1 hour ago" because someone starred its
  module repo; its last release was two days old.

## 1.0.3

### Changed

- Settings -> About lost the "not affiliated with the LSPosed project" card and
  its two buttons. The module is distributed through the module index itself, so
  the disclaimer was noise; the slot now holds a clickable card that opens
  https://github.com/tophtab/lsp-store and asks for a star.
- The About and Diagnostics screens show the commit the APK was built from:
  `BuildConfig.BUILD_SHA`, e.g. `1.0.3 · 3f2a91c`. The version name no longer
  carries a `.dev.<sha>` suffix, because a commit's APK is now published as-is
  when that commit is tagged - its `versionName` has to stay the plain release
  version for the tag check and for the module index. The stamped sha is the
  on-device identifier in its place, and it is also written into the `dev`
  pre-release notes.

### Release tooling

- CI builds the app once per push. Previously the gate job produced an unsigned
  release APK that nothing consumed and the snapshot/release job rebuilt it from
  a second cold Gradle User Home, so R8 and lint ran twice: 10m22s of wall clock
  for a commit that was also tagged. A push now takes ~3m30s.
- A master push uploads the signed APK as a workflow artifact. A tag pointing at
  a commit that already has one downloads and publishes it instead of compiling,
  which makes a release take about a minute and makes the released file exactly
  the build that was tested. Without an artifact (tag pushed together with
  master, or expired after 30 days) it falls back to a full build.
- The full lint no longer runs on pushes: `assembleRelease` already runs
  `lintVital`, and `MissingTranslation`/`ExtraTranslation` are now promoted to
  fatal checks so the published APK is gated by the project's error policy in
  ~40s instead of ~150s. Full lint, warnings included, stays on pull requests.
- The guard against a second release on the same tag reads the release list
  instead of `/releases/tags/<tag>`, which returns 404 for drafts - the state a
  failed run leaves behind. It fails closed when the list cannot be read.
- The Gradle configuration cache is enabled, docs-only commits no longer trigger
  a build, and `android-actions/setup-android` installs the SDK packages in one
  step (the runner image no longer puts `sdkmanager` on `PATH`).

## 1.0.2

### Changed

- A finished refresh now returns the Repository and Installed lists to the top.
  Both view models bump a `refreshTick` once a load lands, and the screens answer
  it with `animateScrollToItem(0)`. This covers pull-to-refresh, re-tapping the
  current bottom tab (which already scrolled) and the silent startup refresh, so
  a cold start ends on the newest modules instead of wherever the list was left.
  The tick is only honoured on success: a failed refresh keeps the scroll
  position and the cached content.

### Release tooling

- The Xposed-Modules-Repo mirror step now creates the index release as a draft,
  uploads the APK and `SHA256SUMS`, and only then publishes it with the release
  notes as the body. The index bot validates a release once, when its content is
  published: 1.0.1 and 1.0.2 were published first and given their APK afterwards,
  so the index never saw them and both stayed drafts (invisible at
  modules.lsposed.org, so nobody was offered the update). 1.0.2 was republished
  that way by hand.

## 1.0.1

### Packaging

- Store listing only: `fastlane/metadata/android/en-US/images/phoneScreenshots/` now
  holds the current three tabs (installed, repository, settings) named `1.png`–`3.png`
  as F-Droid expects, replacing the five screenshots from the old four-tab UI. No app
  code changed; the version was bumped because F-Droid and IzzyOnDroid only read
  `fastlane/` from the latest release.
- README: a screenshot tour above the download link, and the feature list trimmed to
  names only.

## 1.0.0

### Packaging

- Build toolchain moved to AGP 9.4.1 / Gradle 9.8.2 / Kotlin 2.4.21 and
  `compileSdk 37` (Android 17), which is what the libxposed 102 artifacts require.
  `targetSdk` stays at 36 and `minSdk` at 27, so the runtime support matrix does not
  change. The `org.jetbrains.kotlin.android` plugin is gone: AGP 9 compiles Kotlin
  itself, and the `kotlin { compilerOptions { jvmTarget } }` block went with it
  (`jvmTarget` now defaults to `compileOptions.targetCompatibility`).
- `io.github.libxposed:service` is now 102.0.0, matching the API and `module.prop`
  versions; the earlier 101.0.0 pin only existed because 102 required `compileSdk 37`.
- First public release, version 1.0.0 (versionCode 10000). The version code is
  `major * 10000 + minor * 100 + patch`, so minor and patch must stay below 100.
- The application id is now `io.github.tophtab.lspstore`, and the Kotlin namespace
  follows it. The old `org.lspstore` id was never published, so no installed copy
  is orphaned.
- `minSdk` is 27 (Android 8.1), the floor LSPosed itself supports; the README no
  longer claims 8.0.
- Release APKs are self-signed from CI instead of being left unsigned for a store
  to sign, because the module repository distributes them as-is.

### Release tooling

- A minimal libxposed declaration (`META-INF/xposed/module.prop`, `java_init.list`,
  `scope.list`) plus an empty `LspStoreModule` entry class, so the app can be listed
  in the official module index and installed or updated from LSPosed Manager. The
  scope is the app's own package and the entry class hooks nothing; every feature
  works without the module being activated.
- `io.github.libxposed:service` ships its `XposedProvider` into the manifest. That provider
  is how a modern module is recognised without opening its APK, so the store now
  detects itself as an installed module and updates itself through the same
  installed-module flow as everything else, instead of needing a separate
  self-update path.
- `release-notes/` holds the text published as GitHub release notes, which the
  module index renders as the release description.
- The release job refuses to publish an unsigned APK, checks that the tag matches
  the APK's `versionName`, and uploads `SHA256SUMS` next to the APK.

### Added

- Per-module pre-release tracking, komi style. The More sheet on an installed
  module (above "Ignore this version") and a chip on the module page toggle
  **Pre-releases** for that one module, with a checkmark showing the current
  state; it only appears for modules that actually published a pre-release.
  While it is on, that module's update checks follow its pre-release stream
  instead of only its stable releases. The two streams are still compared and
  the newer one wins, so an older beta can never hide a newer stable build (24
  of the 29 modules with pre-releases ship exactly that), modules that only ever
  published a pre-release finally show up as updatable, and same-code
  re-uploads still count when the chosen stream was published later. The choice
  is stored per repository package (`pre_release_modules`) and defaults to off.
  The module page lists the pre-release builds too, so the update it proposes can
  actually be installed.

### Removed

- The proxy feature is gone. Settings no longer offers an HTTP/SOCKS proxy with
  credentials or a connection test, and the OkHttp clients used for repository
  requests, APK probes and downloads no longer install a proxy selector or
  authenticator.
- APK signature verification before install. The store no longer compares the
  downloaded APK's signer with the installed module and no longer blocks the
  install on a mismatch: replacing a package is the installer's and
  PackageManager's call, and on a rooted device a patched installer (or root
  install) may legitimately accept an APK the stock installer would refuse. The
  mismatched-signature dialog, its uninstall-and-install shortcut and the
  `ApkVerifier` / `ApkVerification` code are gone. `ApkGate` still rejects APKs
  that cannot run on this device at all (minSdk, ABI, LSPosed API, not an APK).
- The global update-channel picker. Settings no longer offers Stable/Beta
  (Nightly was already hidden), so a beta preference written by an older build
  no longer applies; pre-releases are now chosen per module instead (see
  "Per-module pre-release tracking"). `UpdateChannel` is gone from the
  domain, the stored `update_channel` preference is neither read nor written,
  and the diagnostics page no longer lists a channel it can no longer display.
- Automatic update checks in the background, and with them the whole
  background pipeline: the periodic WorkManager job, the "check in the
  background" switch, the interval picker, the "check now" button, `BootReceiver`
  and its boot permission, the "auto-update when rooted" switch, the
  `auto_update` preference, the update notification (channel, permission use and
  the deep link that opened the Installed tab). `UpdateCheckWorker`,
  `UpdateScheduler` and `UpdateNotifier` are gone. The app no longer polls the
  repository on its own: updates are computed from the index it already
  refreshes while you browse, and installing stays manual — silently via root
  when "Root 静默安装" is on, otherwise through the system installer. The
  settings group that used to hold all of this is now a single "Root" switch.

### Fixed

- A resumed APK download no longer fails with a bare `HTTP 416`. The downloader
  only sends `Range` when the partial file can actually be continued: a file
  that already covers the whole asset (a pause that landed after the last write,
  or an asset re-uploaded smaller under the same URL) is fetched again, and a
  server that refuses or misplaces the range now gets one fresh request from
  byte 0 instead of the error being reported. The completion size check also
  prefers the total the server reports over the repository index's size, so a
  stale index entry cannot turn a finished download into a failure.
- "Update all" no longer ends on a bare "Failures: 1". The batch queue now
  keeps the reason for every module it could not install — download/resolve
  failure, or the installer's own message — and the summary toast lists them
  one per line (`Failures: 2` / `MapAdKiller: unknown failure code 7` /
  `Foo: no APK asset`), up to three names, with the count always giving the
  real total. It stays a transient message: no new screen, no dialog.
- Modules whose updates were ignored from the Installed tab now appear in the
  settings list next to per-version skips, so the list reflects everything that
  is currently being suppressed.
- Screens no longer get the status-bar inset twice. The root scaffold passes no
  insets to the nav host (the bottom bar owns the navigation-bar inset) and each
  screen's own scaffold + top bar applies the status bar exactly once, so the
  empty band above every page is gone.

### Changed

- The Repository screen no longer truncates its shelves. "Recently updated"
  and "Most starred" each list every module in the index instead of the first
  15, and "Most starred" also keeps modules with no stars (at the end) rather
  than filtering them out. There is no other module-browsing screen, so the
  cut-off made the rest of the repository unreachable.
- The Installed row's overflow now offers both update-suppression actions:
  "Skip this version" and "Permanently ignore updates" (the latter restores
  update checks when tapped again). Skips are stored as the repository tag
  instead of the numeric versionCode, so modules that reuse `versionCode` 1 for
  every release only hide the version the user actually saw. Old numeric skips
  keep their previous code-wide meaning. The Ignored updates list now shows the
  author's version name (e.g. `3.0`), not the internal versionCode or the raw
  `code-versionName` tag.
- The Nightly update channel is no longer offered. The repository currently
  publishes no snapshot releases, so the old preference is read as Beta.
- A downloaded APK is only installed when its release matches the version the
  update list promised. A stale mirror detail (which can lag days behind the
  index) now fails with "repository is still serving an older release" instead
  of installing the old build and prompting again.
- PackageManager scans are reused for 30 seconds by callers that do not force a
  refresh; installs, package broadcasts and pull-to-refresh still rescan.

- Removed the manga theme style. The app now always uses the classic komi
  layout with a Material 3 "icon cyan" scheme: the launcher icon's background
  (`#CDF2F0`) is the `primary` colour, paired with a dark teal `onPrimary`,
  while supporting roles and cyan-tinted surfaces come from tonal palettes
  anchored to the same hue. The bottom bar got an icon-cyan indicator pill,
  and the personality switch is gone from Settings and onboarding.
- An `ApkGate` rejection (minSdk above the device, unmatched ABI, LSPosed API
  too new, not an APK) now only records one failed attempt. It no longer flips
  the module's variant state to `NOT_APPLICABLE`, which used to drop that module
  out of the Installed update list and out of background checks after a single
  mismatch.
- "Update all" in Installed now downloads up to three module APKs concurrently
  and installs each one as soon as its download finishes. Installs are still
  serialized so installer dialogs never stack, but a slow download no longer
  blocks modules whose APK is already ready. Each update row shows its own
  download / queued / installing progress.
- Renamed "Skipped updates" to "Ignored update modules". The Hidden modules
  feature has been removed entirely, and the Repository page no longer shows
  an available-updates banner.
- Installed and Repository are cache-first. The last saved module index
  (`module_index.json`) and the last installed-module scan
  (`installed_modules.json`) are painted immediately, then PackageManager is
  rescanned and the repository is refreshed in the background. The first screen
  of a session performs the network refresh; later screens reuse the in-memory
  index. Pull-to-refresh still forces a fetch, and a failed refresh keeps the
  cached content instead of replacing it with an error.
- Repository refresh now requests the single-file `/modules.json` index (the same
  endpoint the official LSPosed Manager uses) before falling back to the
  paginated `module-list/{page}.json` endpoints. A rejected single-file request
  is remembered for the process so later refreshes go straight to pagination.
- The bottom bar is now Installed / Repository / Settings and the app opens on
  Installed. The separate Search tab and screen are gone: the Repository page
  has an inline search field that filters the full module index. The Home and
  Installed refresh icons were removed; pull-to-refresh remains.
- Up-to-date installed rows now have komi-style open and more-actions controls.
  The overflow sheet offers open, app info and uninstall.

- Repository and author module cards no longer swap in the installed APK's
  launcher icon. An installed module is flagged by the `Installed` chip only, so
  every card in a feed looks the same; the Installed tab still shows the real
  launcher icon.
- The detail hero no longer repeats version information. The installed / beta /
  nightly version chips and the `Installed <version>` chip are gone, and the
  bordered installed-status pill only remains for "update available" and
  "pending install" (plain "installed" was redundant next to the Reinstall
  button). The Stats section now only shows stars / releases / scope, like komi's
  repo stats; the version picker above the install button still shows the
  release being installed.
- The Source / Website / Repo text buttons were removed from the detail hero;
  the repository still opens from the top-bar browser action.
- The detail hero is now a plain tinted card: the diagonal accent stripes and
  the 100dp module avatar (which also carried the circular download spinner)
  are gone, and the author handle and title sit on a normal 20dp margin. Download
  progress still shows in the install controls below the picker.
- Readme badges (shields.io and friends) render at 18dp instead of up to 40dp,
  so a row of badges no longer dominates the About this app section. Badge cells
  inside readme tables shrank the same way.
- The readme now renders like komi's markdown: tables become bordered panels
  with a header row, ordered lists are numbered, `<details>` blocks are
  collapsible, horizontal rules are kept, links are accent-coloured and
  underlined, inline code gets a tinted background and theme-aware
  (`#gh-light-mode-only` / `#gh-dark-mode-only`) images respect the active theme.
- The installed list (up to date, not in repository and pending rows) now shows
  the real launcher icon from `PackageManager` instead of a generic extension
  glyph, matching the update rows.
- Search no longer lists the whole repository, or a "modules found" count, while
  the query is empty. The empty state is just the recent-search history; results
  and the count only appear once something is typed.

- Module details now use komi's single-scroll layout: an AppHeader-style hero
  card with the accent stripe and a 100dp avatar, a release-channel selector,
  What's new, About this app and the full release history. GitHub-only stats
  (forks, issues, license) are omitted because the LSPosed repository has no
  such fields.
- The detail page now follows komi's block order block for block: hero, install
  controls, a new Stats section (stars / releases / scope, then installed / latest
  versions), What's new and About this app. The hero gained komi's bordered
  installed / update-available status pill and drops the `@` before the author
  handle.
- The stable / beta / nightly selector was removed from the detail page. The
  repository has 1162 modules but only 32 publish a beta and none publish
  nightly builds, so the row was almost always a single useless choice; the
  global update channel in Settings still drives the default version.
- The detail release history list was replaced with komi's version and asset
  dropdowns: a labelled picker row above the install button opens bottom sheets
  that list releases (with Latest / beta badges and a selected check) and the
  APKs of the chosen release (name, size, downloads). The install button now
  installs the selected APK.
- Further komi detail alignment: the download / verify / install progress ring
  is drawn around the 100dp hero avatar, the top-bar overflow is a bottom action
  sheet instead of a dropdown, the hero title auto-sizes from 18 to 30sp, the
  detail page supports pull-to-refresh, What's new collapses behind a gradient
  with a Read more / Show less pill, the readme renders headings / code blocks /
  quotes / lists, dialogs use the shared `KomiDialog` panel, the install button
  shows the live download percentage, the version sheet filters by release line
  and the asset sheet marks the ABI match, and an install log block records the
  download / install steps.
- Module tiles only show an icon for installed modules, using the real APK
  icon from `PackageManager`. The author's GitHub avatar is no longer shown as a
  stand-in for modules that are not installed.
- Feed and search cards no longer show the stable/beta version chips; the
  installed badge is the only chip left.
- The detail readme is rendered as Compose text and image blocks instead of a
  WebView. A WebView nested in the scrolling column swallowed vertical drags, so
  only the readme itself could scroll; the whole page now scrolls as one column.
- Readme images now decode SVG too (Coil `coil-svg`), request with a browser
  User-Agent so CDN-hotlinked shields.io badges load, and flow consecutive
  badges inline at a capped size.
- Search dropped the favourites-only filter and the per-card favourite button.

- Search no longer shows stable/beta/nightly chips; results now include every
  release stream. Sort stays available from the search top bar.
- Home only keeps the recently updated and most starred tabs. The beta builds
  and library tabs were removed; library shortcuts live in Settings.
- Settings now follows komi's grouped-row layout: compact segmented controls in
  the row's trailing slot, expandable proxy and translation sections, and drill
  rows for library, mirrors, diagnostics and about. The duplicate sort control
  was dropped from Settings and remains on the search screen.

- The frontend now mirrors komi-store's personality system and defaults to its
  manga theme: cream paper / ink palette with a cobalt accent, Anton display +
  JetBrains Mono, uppercase labels, 3dp ink outlines, offset hard shadows,
  screentone card texture, an ink masthead and a 66dp ink-pill bottom bar. The
  classic personality (Geist, 16dp outlined panels, 72dp icon-over-label bar) is
  selectable in Appearance and during onboarding, alongside AMOLED and Material
  You. Both share komi's layout: width-capped staggered feed, full-width module
  cards, section-head + grouped-row settings, and a search field above the
  installed list.
- Installs are delegated to the device's APK installer through a `VIEW` intent,
  mirroring komi-store: InstallerX Revived, Dhizuku, AppManager and the stock
  installer are all picked up through the normal APK handler. The in-app
  `PackageInstaller` session path was removed - it could only ever reach the
  system installer, and on devices where that confirmation never surfaced the
  install died with `INSTALL_FAILED_ABORTED: User rejected permissions`.
- Delegated installs go through a single install slot (komi's
  `SystemInstallSerializer`): released by `PACKAGE_REPLACED`/`PACKAGE_ADDED` or a
  15 s timeout, so batch updates no longer stack installer dialogs. The installed
  list refreshes from the package broadcast. Like komi-store, the only install
  notification is the foreground download one, which is removed when the
  download completes; no "waiting for the installer" notification is posted.
  Instead, the hand-off is persisted as a pending-install state
  (`PendingInstallRepositoryImpl`): pending entries get their own section in
  Installed and a chip plus a disabled install button in Details, and are
  released by the package broadcast, by the target version appearing on the
  device, or manually via the pending row's cancel action.
- "Install unknown apps" is checked right before delegating; when it is off the
  user is sent to the toggle with a clear message instead of getting an aborted
  install.
- Root installs still run `pm install` through `su` and complete in-process.
- The module source list now matches what the hosts actually serve, and every
  endpoint has its own host order instead of one shared rotation. The catalogue
  is fetched from the paginated `module-list` endpoint on `modules.lsposed.org`
  (real time), and `modules.json` on `backup.modules.lsposed.org` is the
  one-request fallback; module details still come from `modules.lsposed.org` and
  now fall back to the backup host. `modules-blogcdn.lsposed.org` (answers 418)
  and `modules-cloudflare.lsposed.org` (no DNS record) are gone, and the source
  picker no longer probes every host with `module-list/1.json`, which used to
  report the backup host as unreachable even though it is the only host serving
  `modules.json`. The paginated catalogue stays the default on purpose: update
  checks read the index, and the backup mirror publishes a deployment that is
  several days old. Pinning the backup host in the source picker flips that
  order, because the choice is otherwise meaningless: that host serves no
  paginated catalogue at all, so it can only mean "take the older single file".

## 0.2.0

Correctness and release-readiness pass.

### Fixed

- Download cache keys now include the full asset identity. Modules and releases
  that reuse names such as `app-release.apk` no longer overwrite or reinstall
  each other's APKs.
- Imported/linked modules are verified, installed and managed using the
  installed package name; linked modules no longer disappear from the installed
  screen.
- Android 8.0/8.1 no longer crashes on `PackageInfo.longVersionCode`.
- Module index cache reads/writes moved off the main thread, with a stale-cache
  fallback when the repository is unreachable.
- APK verification rejects an APK whose package name does not match the expected
  package.
- Installs use PackageInstaller sessions with a result callback and show the
  confirmation flow; signature mismatches now offer uninstall-then-install.
- Batch and background updates pick an APK matching the device ABI instead of
  always taking the first asset.
- Search channel chips actually filter results.
- AMOLED black now also applies with dynamic color enabled.
- Proxy "Test" uses the values currently in the form, not the last saved config.
- Author pages work for names containing spaces or slashes.
- Backup import rejects unsupported backup versions.
- Notifications open the Installed screen.

### Added

- Module scope, release notes and additional contributors on the detail screen.
- Offline browsing from the cached index.
- ABI-aware asset selection and unit tests for download keys / ABI matching.
- Backup rules that exclude proxy credentials and translation API keys.
- Per-app language configuration (Android 13+), monochrome launcher icon.
- CI workflow, release minification/shrinking and an unsigned release build.
- Apache-2.0 license, fastlane/F-Droid metadata with icon, feature graphic and
  phone screenshots, translated metadata for the 13 other locales.
- Detect modern libxposed modules via their XposedProvider in addition to the
  legacy xposedmodule meta-data.
- "Check for updates now" action in Settings running the background worker once.
- Foreground download service with progress and a cancel-all notification action.
- Localized network/timeout/server error messages instead of raw exception text.
- Dedicated monochrome notification icon.
- Unknown imported modules can be opened in their linked module detail page.
- Dependency, icon-density and ellipsis polish; lint has 0 errors and no
  actionable warnings.
- Toolchain move to AGP 8.10.1, Gradle 8.14.6, Kotlin 2.2.21, compileSdk/targetSdk
  36, Compose BOM 2025.12.01, lifecycle 2.10.0, activity 1.13.0. Upgrading lifecycle past 2.8.7
  needed AGP 8.10 because newer AndroidX lint checks use a newer lint API.
