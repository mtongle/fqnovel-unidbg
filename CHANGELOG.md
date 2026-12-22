# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added
- 出口级风控限流退避（`RiskControlBreaker` + `EgressRiskInterceptor`）：所有上游 HTTP 请求统一经 `RestTemplate` 拦截器过出口闸门——令牌桶全局限流（默认 4 QPS / burst 4，可配）；**一轮设备重试全部失败**或上游 HTTP 403/429 时打开冷却窗口（指数退避 + 0~15% 抖动，默认首次 1 分钟、封顶 10 分钟），冷却期全部上游请求快速失败、设备池停止注册/补充/重建，冷却结束仅放行一个半开探测请求，成功才恢复；设备注册单独限流（默认最小间隔 2 秒）；`/api/admin/monitor` 增加 `riskControl` 状态字段
- 单设备风控拒绝的静默重试：正文/搜索/目录/段评/registerkey 遇到空响应或 ILLEGAL_ACCESS 时只换设备池下一台重试（不剔除设备、不注册新设备、不触发全局熔断），重试预算封顶 12 次；只有整轮耗尽才视为出口 IP 级封禁并进入退避
- 单章正文改用官方单章接口 `GET https://reading.snssdk.com/reading/reader/full/v`（参数 `item_id` + `novel_text_type=0`，正文在 `data.content`）：`/api/fqnovel/chapter`、`/api/fqnovel/chapter/enriched` 等单章场景不再用 `batch_full` 只塞 1 章；接口异常时自动回退 `batch_full`；批量接口 `/api/fqnovel/chapters/batch` 与整本下载仍走 `batch_full`

### Changed
- `FQNovelService`/`FQSearchService`/`FQCommentService`/`FQDiscoveryService`/`FQRegisterKeyService`：空响应 / ILLEGAL_ACCESS 不再执行「剔除设备+注册新设备」或「清缓存+全池重建+引擎重置」三联恢复（该行为会在风控期注册大量新设备，让封锁持续恶化），改为池内换设备重试；成功响应自动解除熔断
- 设备池健康维护任务（每 2 秒）：不健康设备满 3 秒即换（不必等下一次用户请求触发）；替换节奏受「注册最小间隔 3s + 滚动 60s 窗口最多 6 台」限速，且仅在服务健康活跃（60 秒内有过成功请求、熔断器未冷却、近 60 秒设备失败 <5 次）时才替换，空闲期不烧注册额度
- 修复 MD3 书源 `ruleContent.content`：纯 `@js:` 规则在 Legado 里 `result` 是整段响应 JSON（不是 `txtContent`），导致徽章转换不生效、把整段 JSON 当正文返回；改为 `$.data.txtContent@js:...`
- `DevicePoolService`：记录每台设备的连续失败（空响应/ILLEGAL_ACCESS），失败一次即标记不健康、`nextDevice()` 优先从健康设备轮询；只有服务有成功请求时才在后台分批替换不健康设备（受注册最小间隔约束、熔断期跳过），10 分钟后允许重新探测；`/api/admin/device-pool` 增加 `unhealthy` 计数。空池首次填充按 150ms 间隔注册；非空池补充/替换受出口风控与注册最小间隔约束，熔断期内 `rebuildPool`/补充设备一律跳过；`device_register` 空响应/风控响应判定为注册失败，连续失败 2 次停止本轮补充

- 书源 `jsLib` 弹窗链路升级：优先调用双参 `showBrowser(url, html)`（MD3/新版弹窗高度跟随 App「段评弹窗高度」设置），不支持时回退四参自定义配置，最后回退 `startBrowser`
- 书源分类发现页全部支持翻页：exploreUrl 与 4 个分组共 96 个子分类 URL 追加 `offset={{(page-1)*20}}`
- 说明：官方 gedoor/legado 已于 2026-05 清空仓库停更；现维护分支为 HapeLee/legado-with-MD3（MD3 重设计）与 LegadoTeam/legado（官方延续，含原生 ruleReview 段评规则——MD3 线尚不支持该字段，故 MD3 专版采用 dp: 气泡方案）

## [v0.0.7] - 2026-12-03

本版本为全面优化重构：后端并发/缓存/日志、Web 层异常体系、前台与 Admin 面板全部翻新。签名算法与所有既有 HTTP 端点契约（路径/参数/响应字段）保持不变。

### Added
- 测试从 91 个增至 232 个（+141）：service 层新增并发 single-flight、设备池轮询溢出、Redis 降级与批量删除、下载去重等用例；web 层新增统一异常体系与全部 controller 的 MockMvc 覆盖
- 新增 `AdminMonitorController`：管理端监控与设备池接口从 `AdminController` 拆分（同 `/api/admin` 前缀，路径不变）
- web 层 helper：`ApiResponses` / `ParamValidator` / `FQResponses` / `RequestHeaders`，统一响应构造与参数校验
- 前台暗色模式（跟随系统 + 手动切换记忆）、移动端响应式布局、axe 无障碍扫描 0 violations
- Admin 后台自含设计系统：墨/宣纸双主题、登录加载态与安全错误文案、配置页最小差异保存与脏状态提醒、设备页搜索/筛选与危险操作二次确认

### Changed
- 并发与线程池：消除「异步方法内等待另一异步任务」的池自锁（同步内核 + 统一 bizExecutor 边界）；`DevicePoolService` 轮询索引改 floorMod；全本下载按书 in-flight 去重、章节列表双重检查防击穿；`DeviceManagementService` 线程池有界化
- 签名引擎外围（签名字节级不变）：`IdleFQ` 懒加载 + 启动预热，启动期 2 个引擎降为 1 个；签名缓存 single-flight 并发合并；签名缓存 TTL 30min → 120s（仅影响完全相同 URL+headers 的重放窗口）
- `RedisService`：SET+SADD+EXPIRE 合并 pipeline、批量 DEL（500/批）、全链路 fail-soft——缓存故障降级 WARN 不再抛 500
- `HttpClientConfig`：TCP_NODELAY / keepalive / 连接池参数可配，`@PreDestroy` 释放资源，关闭 HttpClient 内建重试（重试统一由 service 层控制）
- 日志治理：logback 修复 CONSOLE appender 重复注册导致的整行日志×2；正常响应降 DEBUG、慢请求 WARN；初始化失败只记录一次
- Web 层：错误响应统一为 `{success, message, status, path, timestamp}`（400/404/405/415/503 等，不泄漏堆栈）；业务错误契约保持 HTTP 200 + code=-1 不变；`AdminAuthFilter` 401 体同步统一
- API.md 重写为 66 个端点的中文 HTTP API 参考（脚本对账 66/66）；`api.html` 同步重构并删除后端不存在的 `/api/img/proxy` 文档；SSR 页与全站静态资源版本升级 v3
- pom：新增 `spring-boot-starter-validation`（启用 Bean Validation 参数校验）与 `commons-pool2`（使 `spring.redis.lettuce.pool.*` 配置真正生效）；版本号 0.0.5 → 0.0.7 对齐 tag

### Fixed
- 修复段评请求 query 参数与签名/Cookie 使用不同设备的错配
- 修复管理端监控接口 Redis 探测连接泄漏与 signatureCache 空值 NPE
- 修复设备轮询 `Integer.MIN_VALUE` 负索引导致的越界风险
- 修复空目录静默返回 0 章（改为显式报错）

## [v0.0.6] - 2026-08-09

### Added
- 新增 `FQCryptoTest` 加解密单元测试（round-trip / registerkey / gzip / hex 校验）
- 新增全局 `GlobalExceptionHandler` 统一错误响应结构（缺失参数/类型错误 → 400）
- 配置编辑器 `config.html`：schema 新增 profiles 组（`spring.profiles.active`，`noAutoInsert`）与 redis 组 `spring.redis.password` 可编辑字段；掩码字段未重输时不再阻断保存，placeholder 改为「留空则保留原值（已脱敏）」
- 新增 `ConfigManagementServiceTest`：脱敏占位符替换、未知键逐字保留、无效 YAML 拒绝等 10 个用例
- 静态 HTML 响应（根 /admin/ /error/ 三层）`Cache-Control: no-cache`，CSS/JS 保持 `max-age: 7d`，保证面板去重与配置改动即时生效（`StaticHtmlCacheConfig`）
- 评论数徽章改为 HTTP PNG 端点 `GET /api/fqnovel/comment-badge/{count}`（`CommentBadgeController` + `BadgeImageRenderer`）：替换原内联 SVG data-URI，进程内缓存（上限 128 条）、`Cache-Control: max-age=86400`；路径段容忍 Legado 点击元数据后缀（只取前导数字，其余忽略），无有效数字/非正数返回 400；新增 `CommentBadgeControllerTest`

### Changed
- `ConfigManagementService.saveConfigFromYaml`：脱敏占位符 `****` 永不落盘——值恰为占位符的键行用磁盘旧值整行替换（保留缩进与行内注释），磁盘无此键则删除该行；其余行（含未知键）逐字保留；`spring.config.location` 支持 `file:` 前缀剥离；SnakeYAML 语法错误统一转 `IllegalArgumentException`（返回 400「YAML 格式无效」而非 500）
- 管理面板去重：删除重复功能页 `admin/{search,download,books,reader,comments}.html`，导航收敛为 概览/配置/设备池/系统监控；公开 `books.html`「下载管理」改指 `/download.html`
- `DeviceGeneratorService`/`DeviceRegisterClientService`：注明 MD5 为 OpenUDID 注册协议必需（不可替换为 SHA-256）；`FQEncryptServiceWorker` 签名缓存键由 MD5 改 SHA-256，消除弱哈希缓存碰撞
- 仓库卫生：删除 `tools/` 下 3 个未用 Python 脚本（`batch_device_register_xml.py`/`export_book_cached_merge.py`/`fullbook_download_and_merge.py`），`.gitignore` 补忽略本地工具目录（`.mimosa`/`.opencode`/`openspec`）
- 构建升级：Spring Boot 2.6.3→2.7.18、spring-cloud 2021.0.7→2021.0.9、Java 11→17
- 命名统一：6 个 `Fq` 前缀类重命名为 `FQ`（`git mv` 保留历史）
- DTO 清理：`FQRegisterKeyPayload`/`FQBatchFullResponse` 内嵌加密/解密逻辑移至 service 层
- `bin/restart.sh`：端口 9999→8099、`mvn`→`./mvnw`
- 删除 jib 死配置、SleuthAsyncConfig 无引用 Bean、断链符号链接、模板文件与遗留日志
- `FQEncryptController`：`.get()` 阻塞改返回 CompletableFuture

### Fixed
- `FQNovelService`：批量章节 `dataMap.get(itemIds.get(0))` 双重 NPE 判空
- `FullBookDownloadService`：章节排序按 chapterIndex（原按标题字典序）、Flux 取消检查、除零保护
- `FQEncryptServiceWorker`：线程池耗尽时无限忙等改有限次重试
- `CommentEnrichmentService`：段评图标段落索引与 API `para_index` 对齐（空段/标题行错位修复）
- `RedisService.deleteBook`：补删 novel 前缀孤儿 key
- `DeviceManagementService`：移除 `System.exit(0)` 自杀式重启、`registerDeviceAndRestart` 补齐 autoRestart 行为
- `FQRegisterKeyService`：方法级 synchronized 改设备维度分段锁
- 搜索/分类接口：count/limit/offset 范围校验、quickSearch 补默认 tabType

### Security
- `AdminAuthFilter`：URL 解码防 `/api/%61dmin` 编码绕过、fail-closed 校验、令牌 24h TTL + 过期清理、兼容尾斜杠
- `AdminController`：移除 `admin123` 默认密码（改为必填环境变量 `APPLICATION_ADMIN_PASSWORD`）、常量时间密码比较、`/config` 返回敏感键脱敏
- `application.yml`：删除 Redis 明文密码（改 `REDIS_PASSWORD` 注入）、host 0.0.0.0→127.0.0.1、删除幽灵 `profiles.active=prod`
- 全 service 签名结果含 `error` 键时中止（原把 error 当 HTTP header 静默发出）
- `LoggingAspect`：query string 敏感参数脱敏、POST body 经 `ContentCachingRequestWrapper` 真实读取

### 已知问题
- `DeviceManagementService` 端口 9999 修复未做（设备注册/重启流程生成的清理脚本仍写死 9999 端口，需后续安全计划处理）

## [v0.0.5] - 2026-07-17

### Added
- feat(admin): 重构管理后台，新增9个功能页面和公共JS库
- feat(tracing): configure Sleuth async MDC propagation via ThreadPoolTaskExecutor
- feat(log): add AOP logging aspect with token masking and truncation
- feat(log): add colored console appender with traceId pattern and Sleuth sampler config
- chore(deps): add spring-cloud-sleuth 3.1.x, spring-boot-starter-aop, spring-cloud BOM 2021.0.7

### Fixed
- fix(frontend): comprehensive frontend fix — CSS variable, sidebar, nav, return links
- fix(security): 修复 SnakeYAML RCE、API 未授权访问、客户端认证绕过
- fix(log): remove e.printStackTrace(), i18n CacheController errors, add missing @Slf4j

### Changed
- refactor: 清理代码并优化前后端
- refactor(log): standardize log levels — reduce excessive INFO, fix empty catch blocks
- refactor(log): remove 40 isDebugEnabled() guards across controllers

## [v0.0.4] - 2026-06-25

### Added
- SSR段评页面评论图片展示：解析 API 返回的 content.image_data_list.image_data[]
- 分类发现/落地页 API: GET /api/fqnovel/category 系列端点
- Legado 书源新增分类支持（男生/女生/出版/有声书）
- 管理后台界面重构与优化

### Fixed
- SSR段评回复"加载更多"按钮卡住问题，改造 loadMoreReplies 逻辑
- 段评详情页头像 http → https 统一，消除混合内容警告
- 仅有图片无文字的评论也能正常渲染
- renderCommentPage 添加 exception 异常兜底

### Changed
- 图片处理改进：评论头像通过 processAvatars() 主动 fetch+heic2any 转换HEIC
- 回复头像异步加载后调用 processAvatars() 处理，保留 onerror 兜底
- 评论内联图片用 onerror=fixHeicImg(this) 按需转换，避免全量转换浪费
- 移除全局 error 监听器，改用每个 `<img>` 独立 onerror 处理
- TempFileUtils: HashMap → ConcurrentHashMap，处理并发创建临时文件
- FQApiUtils: 支持可选的搜索API域名
- 设备池: IdleFQ 重置时 TempFileUtils 缓存保护
- .gitignore: 添加 .sisyphus/ 和 fqnovel-unidbg.jar

## [v0.0.3] - 2026-06-25

### Added
- 段评增强章节内容：章节正文段落末尾自动插入评论数徽章
- SSR 段评预览页面：服务端渲染的段评列表页，支持明暗主题、展开全文、回复分页
- SSR 段评回复：支持分页加载回复，每页 5 条，滚动加载
- 图片代理：服务端直转图片，HEIC→JPEG 自动转换
- comment reply/list API endpoint
- enriched chapter content endpoint with comment badges

### Fixed
- IdleFQ重置时因TempFileUtils缓存被清空导致资源文件提取失败
- 固定段评SVG按钮高度+自适应宽度，回复加载后自动滚动
- force https avatar URLs and improve reply display
- update comment JSON field paths and fix error handling
- 添加遗漏的静态资源和工具类文件

### Changed
- 合并书源为段评增强版，移除冗余文件
- 优化 README，添加动态徽章、贡献者头像栏和正式介绍
- 更新 README，补充 SSR 段评页面、图片代理、段评增强等新模块

### Test
- 添加 SSR parser 和 rendering 单元测试

## [v0.0.2] - 2026-05-23

### Added
- 段评接口支持，适配扁平响应格式
- 设备池增强

### Fixed
- 更新段评DTO字段，移除无效serverChannel参数
- 修正段评API上游路径和请求参数
- add .gitattributes for LFS tracking and enforce git lfs pull in workflow

### Changed
- Java 11 升级
- 全面文档更新

## [v0.0.1] - 2026-05-04

### Added
- 项目初始化：基于 unidbg 的 FQNovel 模拟签名引擎
- 签名结果 Caffeine 本地缓存，去重 Map 重载逻辑
- HTTP 连接池、Caffeine 缓存依赖及统一线程池配置
- 设备池功能：设备注册、管理与自动重启
- 全本下载 + Redis 缓存查看 API
- 全文导出工具与缓存合并脚本
- 正文接口增加重试与自动刷新 RegisterKey
- 自动检查任务进度和错误处理优化
- 扩展 API 接口返回所有字段
- GitHub Actions 自动发布工作流，附带 Legado 书源模板和预配置版本

### Fixed
- Legado 书源配置增强，支持备用字段与纯数字 bookId 识别
- ILLEGAL_ACCESS 三重恢复机制（signer 重置 + 测试覆盖）
- totalChapters 字段显示问题及多种 fallback 策略
- 章节目录大小用于 totalChapters；null-safe maxChapters
- rticket 初始化错误
- 设备注册并重启接口优化

### Changed
- Service 层统一依赖注入，Redis KEYS 改用 SCAN
- 添加 Maven Wrapper、运行脚本、AI Agent 文档及 .gitignore 更新
- 设备注册接口改为仅注册+写入配置，无内部重启
- 修复 folk → fork 拼写错误
- 优化设备注册并重启接口
