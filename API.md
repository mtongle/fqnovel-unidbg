# fqnovel-unidbg HTTP API 文档

> 本文档与 `src/main/java/com/anjia/unidbgserver/web/` 下的控制器逐端点核对（2026-12，13 个控制器、11 个路由前缀）。
> 字段名取自实际 DTO 与响应构造代码；路径、方法、参数名、既有响应字段均为对外契约，只允许新增、不允许改名或删除。
> 若文档与实现不一致，以代码为准，并请同步修正本文档。

---

## 0. 通用约定

### 0.1 基础地址

- 默认监听：`http://127.0.0.1:8099`（`server.port` 可配置）
- 请求/响应编码：UTF-8
- 除特别说明外，请求体均为 `application/json`

### 0.2 三种响应信封

不同控制器历史上采用了三种响应形态，均属于对外契约，保持兼容：

**A. 业务信封（`FQNovelResponse<T>`）** — 小说、搜索、分类、段评接口

```json
{
  "code": 0,
  "message": "success",
  "data": {},
  "requestId": null,
  "serverTime": 1700000000000
}
```

| 字段 | 类型 | 说明 |
|---|---|---|
| `code` | int | `0` 成功；`-1` 业务/参数错误 |
| `message` | string | 结果描述，失败时为中文错误信息 |
| `data` | object/array | 业务数据，失败时通常为 `null` |
| `requestId` | string | 预留，当前恒为 `null` |
| `serverTime` | long | 服务端毫秒时间戳 |

> 重要：A 类接口的**参数校验失败仍返回 HTTP 200 + `code=-1`**。
> 这是前端（`static/js/public.js` 读取 `resp.code`）与 Legado 书源依赖的既有行为，不是遗漏。

**B. 操作结果信封** — 设备管理、全本下载、管理后台、缓存写操作

```json
{ "success": true, "message": "操作成功", "timestamp": 1700000000000 }
```

部分接口会追加 `bookId`、`deviceInfo`、`processedBooks`、`books`、`status` 等字段（见各端点）。

**C. 裸对象 / 流** — 缓存读取、健康检查、签名结果、全本下载流

- 健康检查：`{status, service, timestamp}`
- 缓存读取：DTO 或 `{bookId, count, chapterIds}` 等
- 签名：`{X-Argus, X-Gorgon, ...}`（以实际生成的头为准）
- 全本下载：`application/json` 逐行 JSON 流，每行一个 `FullBookDownloadResponse`（前端按行 `JSON.parse`）

### 0.3 统一错误响应（GlobalExceptionHandler）

未被控制器捕获的异常统一输出：

```json
{
  "success": false,
  "message": "参数类型不正确: count",
  "status": 400,
  "path": "/api/fqsearch/books",
  "timestamp": 1700000000000
}
```

- `success` / `message` 为原有字段；`status` / `path` / `timestamp` 为新增字段（只增不改）。
- 堆栈只写入服务端日志，响应中不包含异常类名、堆栈或 SQL 等内部细节。
- `401` 由 `AdminAuthFilter` 在过滤器层输出，响应体为 `{"success":false,"message":"未授权访问，请先登录"}`（该过滤器不在 web 包内，字段未扩展）。

### 0.4 HTTP 状态码语义

| 状态码 | 语义 | 触发点 |
|---|---|---|
| 200 | 成功（含 A 类信封的业务错误 `code=-1`） | 绝大多数端点 |
| 302 | 重定向 | `GET /api/admin` → `/admin/login.html` |
| 400 | 参数缺失/类型错误/请求体无法解析/业务校验失败 | 全局异常处理；Legado、SSR、签名接口的显式校验 |
| 401 | 未认证 / 密码错误 | `AdminAuthFilter`；`POST /api/admin/auth` 密码错误 |
| 403 | 拒绝访问 | 预留：业务代码抛 `ResponseStatusException(FORBIDDEN)` 时原样透传 |
| 404 | 资源不存在 | 缓存键不存在、设备配置不存在、未下载章节；完全未匹配的路径由 Spring Boot 默认错误页返回（响应体为 `{timestamp,status,error,path}`，非统一错误体） |
| 405 | 方法不支持 | 全局异常处理（带 `Allow` 响应头） |
| 409 | 状态冲突 | 预留：`ResponseStatusException(CONFLICT)` |
| 415 | Content-Type 不支持 | 全局异常处理 |
| 429 | 限流 | 预留：上游限流或业务主动抛 `ResponseStatusException(TOO_MANY_REQUESTS)` |
| 500 | 服务端内部错误 | 全局异常处理兜底；管理后台重启失败 |
| 503 | 服务不可用 | 管理密码未配置、`ContextRefresher` 缺失、异步请求超时 |

### 0.5 管理后台鉴权

- 除 `POST /api/admin/auth`、`GET /api/admin/health`、`GET /api/admin`（跳转登录页）外，
  所有 `/api/admin/**` 请求必须携带请求头 `X-Admin-Token`。
- 令牌通过 `POST /api/admin/auth` 获取，有效期 24 小时，`POST /api/admin/logout` 立即失效。
- 管理密码通过环境变量 `APPLICATION_ADMIN_PASSWORD` 注入（配置项 `application.admin-password`），未配置时认证接口返回 503。

### 0.6 异步与超时

多数业务接口返回 `CompletableFuture`，由 Spring MVC 异步派发；客户端无感知。
全本下载返回 `Flux` 流式响应。异步处理超时返回 503（`AsyncRequestTimeoutException`）。

### 0.7 兼容性承诺

- 所有端点路径、HTTP 方法、请求参数名、既有响应字段保持不变。
- 允许新增字段/端点；删除或改名视为破坏性变更。
- 签名算法与 `X-SS-*` 等签名头语义不在本文档范围内（见 `docs/` 与源码 `FQCrypto`）。

---

## 1. 端点总览

| 前缀 | 端点数 | 说明 |
|---|---|---|
| `/api/fqnovel` | 7 | 书籍信息、章节内容、段评增强、批量章节、评论徽章、健康检查 |
| `/api/fqnovel/category` | 3 | 分类发现页、分类落地页、分类 Cell |
| `/api/fqsearch` | 6 | 搜索（GET/POST）、目录（GET/POST）、快速搜索、简化章节 |
| `/api/fqcomment` | 4 | 段评统计/详情/回复、健康检查 |
| `/api/ssr` | 2 | 服务端渲染段评页面/回复片段 |
| `/api/legado` | 1 | Legado 书源段评聚合 |
| `/api/fullbook` | 11 | 全本下载与任务管理 |
| `/api/device` | 8 | 设备注册、配置、重启、设备池 |
| `/api/fq-signature` | 5 | 签名生成与测试 |
| `/api/cache` | 5 | Redis 缓存查看/删除（6 个方法+路径组合） |
| `/api/admin` | 13 | 管理后台认证、配置、监控、设备池 |

---

## 2. 小说内容 `/api/fqnovel`

### 2.1 `GET /api/fqnovel/book/{bookId}`

获取书籍详情。

| 参数 | 位置 | 类型 | 必填 | 说明 |
|---|---|---|---|---|
| `bookId` | path | string | 是 | 书籍 ID |

响应：`FQNovelResponse<FQNovelBookInfo>`。

`data` 主要字段（完整字段见 `dto/FQNovelBookInfo.java`）：
`bookId`、`bookName`、`bookShortName`、`author`、`authorId`、`description`、`coverUrl`、`detailPageThumbUrl`、
`status`、`creationStatus`、`updateStatus`、`totalChapters`、`wordNumber`、`category`、`categoryV2`、`tags`、
`firstChapterTitle`、`firstChapterItemId`、`lastChapterTitle`、`lastChapterItemId`、`lastChapterUpdateTime`、
`readCount`、`readCntText`、`score` 等。

错误：`bookId` 空白 → 200 + `{"code":-1,"message":"书籍ID不能为空"}`。

```bash
curl 'http://127.0.0.1:8099/api/fqnovel/book/6707112755507235848'
```

### 2.2 `GET /api/fqnovel/chapter/{bookId}/{chapterId}`

获取单章内容（GET 方式）。

| 参数 | 位置 | 类型 | 必填 | 说明 |
|---|---|---|---|---|
| `bookId` | path | string | 是 | 书籍 ID（首尾空白会被去除） |
| `chapterId` | path | string | 是 | 章节 ID（首尾空白会被去除） |
| `deviceId` | query | string | 否 | 指定设备 ID（缺省用设备池轮询） |
| `iid` | query | string | 否 | 应用 ID |
| `token` | query | string | 否 | 用户 token（付费章节需要） |

此外，入站请求中所有 `x-*`、`fq-*` 自定义头会被提取到 `extraHeaders` 透传给上游
（`Host`、`Accept`、`Content-*`、`User-Agent`、`sec-*` 等标准头会被过滤）。

响应：`FQNovelResponse<FQNovelChapterInfo>`，`data` 字段：
`chapterId`、`bookId`、`authorName`、`title`、`rawContent`、`chapterIndex`、`wordCount`、`updateTime`、
`prevChapterId`、`nextChapterId`、`isFree`、`txtContent`。

错误：书籍/章节 ID 空白 → 200 + `code=-1`。

### 2.3 `POST /api/fqnovel/chapter`

获取单章内容（POST 方式）。请求体 `FQNovelRequest`：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `bookId` | string | 是 | 书籍 ID |
| `chapterId` | string | 是 | 章节 ID |
| `deviceId` | string | 否 | 设备 ID |
| `iid` | string | 否 | 应用 ID |
| `token` | string | 否 | 用户 token |
| `extraHeaders` | object | 否 | 透传请求头 |

响应同上。错误：`书籍ID不能为空` / `章节ID不能为空`（200 + `code=-1`）。

### 2.4 `GET /api/fqnovel/chapter/enriched/{bookId}/{chapterId}`

获取段评增强章节：在正文各段落末尾插入评论数徽章（PNG 图片 URL），点击可打开 SSR 段评页。
对应 Legado 书源 `fqnovel-tongle-comments.json` 的 `chapterUrl`。

| 参数 | 位置 | 类型 | 必填 | 说明 |
|---|---|---|---|---|
| `bookId` | path | string | 是 | 书籍 ID |
| `chapterId` | path | string | 是 | 章节 ID |

响应：`FQNovelResponse<FQNovelChapterInfo>`（`rawContent` 为插入徽章后的 HTML 片段）。

错误：ID 空白 → 200 + `code=-1`；评论服务失败时由 `CommentEnrichmentService` 兜底为原始章节。

### 2.5 `POST /api/fqnovel/chapters/batch`

批量获取章节内容（推荐）。

请求体 `FQBatchChapterRequest`：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `bookId` | string | 是 | 书籍 ID |
| `chapterRange` | string | 二选一 | 章节范围，如 `1-30`、`5`、`5-10`（最多 30 章） |
| `chapterIds` | string[] | 二选一 | 具体章节 ID 列表（提供后忽略 `chapterRange`） |
| `deviceId` | string | 否 | 设备 ID |
| `iid` | string | 否 | 应用 ID |
| `token` | string | 否 | 用户 token |
| `extraHeaders` | object | 否 | 透传请求头 |

响应：`FQNovelResponse<FQBatchChapterResponse>`，`data` 字段：
`bookId`、`bookInfo`、`requestedRange`、`successCount`、`totalRequested`、
`chapters`（`Map<章节ID, {chapterName, rawContent, txtContent, wordCount, chapterIndex, isFree}>`）。

错误（200 + `code=-1`）：`书籍ID不能为空`、`章节范围或章节ids不能为空`、`无效的章节范围格式`、
`章节数量必须在1-30之间，当前请求: N`、`无法获取章节对应的itemIds，请检查章节范围是否有效`、
`获取批量章节内容失败: <上游信息>`。

```bash
curl -X POST 'http://127.0.0.1:8099/api/fqnovel/chapters/batch' \
  -H 'Content-Type: application/json' \
  -d '{"bookId":"6707112755507235848","chapterIds":["6707197312789119502"]}'
```

### 2.6 `GET /api/fqnovel/comment-badge/{count}`

段评评论数徽章（PNG）。

- `count` 为路径段，**只取前导数字**，其后的点击元数据后缀（如 `,{"click":...}`，会被百分号编码）会被忽略。
- 返回 `image/png`，`Cache-Control: public, max-age=86400`。
- 进程内按 count 缓存 PNG（上限 128 条，超限清空重建）。

错误：无前导数字、`count<=0` 或超出 int 范围 → 400（统一错误体）。

### 2.7 `GET /api/fqnovel/health`

```json
{ "status": "UP", "service": "FQNovel Service", "timestamp": 1700000000000 }
```

---

## 3. 分类发现 `/api/fqnovel/category`

### 3.1 `GET /api/fqnovel/category/front`

分类发现页（热门分类、下拉分类、Tab 配置与 Tab 内容）。

| 参数 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `categoryTab` | int | 否 | Tab 类型 |
| `needHot` | boolean | 否 | 是否包含热门分类 |
| `source` | string | 否 | 来源标识 |

响应：`FQNovelResponse<FQCategoryFrontResponse>`，`data` 字段：
`rule`、`downCategory`、`hotCategory`（分类项：`id/name/bookNum/cover/description/top/tag/dim/topMark/genreType/bookType/...`）、
`categoryTabConfig`（`tabTypeList/tabNameList/defaultTab/tabList`）、
`categoryTabData`（`categoryTab/tabName/cellData/hideSideBar/subTabs/selectedSubTab`）。

### 3.2 `GET /api/fqnovel/category/landing`

分类落地页（分类下书籍列表）。

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `categoryId` | string | 是 | - | 分类 ID |
| `offset` | int | 否 | 0 | 偏移量，≥0 |
| `limit` | int | 否 | 20 | 每页数量，1–50 |
| `subCategoryId` | string | 否 | - | 子分类 ID |
| `sortBy` | string | 否 | - | `hot` / `new` / `overall` |
| `bookStatus` | string | 否 | - | `serial` / `finish` |
| `wordNumber` | string | 否 | - | `0-30w` / `30w-50w` / `50w+` |

响应：`FQNovelResponse<FQCategoryLandingResponse>`，`data` 字段：
`books`（同搜索 `BookItem`）、`category`、`categoryDesc`、`hasMore`、`offset`、`rule`、`selector`、`sessionId`、`style`。

错误（200 + `code=-1`）：`分类ID不能为空`、`limit 必须在 1-50 之间`、`offset 不能为负数`。

### 3.3 `GET /api/fqnovel/category/cell`

分类 Cell 内容区块。

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `newCategoryTab` | int | 否 | 0 | Tab 类型 |
| `reqType` | int | 否 | 0 | 请求类型 |
| `distinctStyle` | int | 否 | 0 | 去重样式 |

响应：`FQNovelResponse<FQCategoryCellResponse>`，`data` 字段：`cells`、`hasMore`、`reqTimestamp`、`reqType`。

---

## 4. 搜索与目录 `/api/fqsearch`

### 4.1 `GET /api/fqsearch/books`

搜索书籍（GET）。

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `query` | string | 是 | - | 搜索关键词（会 trim） |
| `tabType` | int | 否 | 1 | 1 综合 / 2 听书 / 3 书籍 / 4 社区 / 5 全文 / 6 用户 / 8 漫画 / 11 短剧 / 13 买书 |
| `offset` | int | 否 | 0 | 偏移量，≥0 |
| `count` | int | 否 | 20 | 每页数量，1–50 |
| `searchId` | string | 否 | - | 二次搜索 ID |

服务端会将 `passback` 设为与 `offset` 相同，并走「两阶段增强搜索」（先搜索再补详情）。
响应：`FQNovelResponse<FQSearchResponse>`，`data` 字段：
`books`（`bookId/bookName/author/coverUrl/status/wordCount/rating/category/...`）、`total`、`hasMore`、`searchId`。

错误（200 + `code=-1`）：`搜索关键词不能为空`、`搜索类型tabType不能为空`、
`count 必须在 1-50 之间`、`offset 不能为负数`；缺少 `query` 参数 → 400。

### 4.2 `POST /api/fqsearch/books`

搜索书籍（POST），请求体 `FQSearchRequest`：`query`（必填）、`offset`、`count`、`tabType`、`searchId`，
以及 `passback`（缺省时自动等于 `offset`）等字段（其余为上游埋点参数，均有默认值，可不传）。

响应与错误同 4.1。

### 4.3 `GET /api/fqsearch/directory/{bookId}`

获取书籍目录（GET）。

| 参数 | 位置 | 类型 | 必填 | 说明 |
|---|---|---|---|---|
| `bookId` | path | string | 是 | 书籍 ID（trim） |

响应：`FQNovelResponse<FQDirectoryResponse>`，`data` 字段：
`banRecover`、`additionalItemDataList`、`catalogData`（`catalogId/catalogTitle/itemId`）、
`itemDataList`（`itemId/title/chapterIndex/volumeName/chapterWordNumber/version/contentMd5/isFree/isLocked/...`）、
`fieldCacheStatus`、`bookInfo`、`serialCount`。

错误：`书籍ID不能为空`（200 + `code=-1`）。

### 4.4 `POST /api/fqsearch/directory`

获取书籍目录（POST），请求体 `FQDirectoryRequest`：
`bookId`（必填）、`bookType`、`itemDataListMd5`、`catalogDataMd5`、`bookInfoMd5`、`needVersion`。

响应同上。错误：`书籍ID不能为空`。

### 4.5 `GET /api/fqsearch/quick`

快速搜索（仅需关键词，`tabType=3`、`offset=0`、`count=10`）。

| 参数 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `query` | string | 是 | 搜索关键词 |

响应同 4.1。错误：`搜索关键词不能为空`。

### 4.6 `GET /api/fqsearch/chapters/{bookId}`

简化章节列表（目录查询，`needVersion=false`）。

| 参数 | 位置 | 类型 | 必填 | 说明 |
|---|---|---|---|---|
| `bookId` | path | string | 是 | 书籍 ID |

响应同 4.3。错误：`书籍ID不能为空`。

---

## 5. 段评 `/api/fqcomment`

> 上游路径、`item_version`、`comment_source` 等细节见附录 A。服务端会自动选择设备并生成签名，`aid/iid` 无需传入。

### 5.1 `POST /api/fqcomment/idea`

段评统计（各段落评论数）。

请求体 `FQCommentIdeaRequest`：

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `chapterId` | string | 是 | - | 章节 ID（上游 `item_id`） |
| `bookId` | string | 否 | - | 书籍 ID（写入 `business_param`） |
| `commentSource` | int | 否 | 2 | 评论来源（2=段评） |
| `groupType` | int | 否 | 15 | 分组类型（15=Item） |

响应：`FQNovelResponse<JsonNode>`，`data` 为上游原始 JSON（结构多变，前端/书源自行解析）。

错误：`章节ID不能为空`（200 + `code=-1`）。

### 5.2 `POST /api/fqcomment/list`

段评详情（某段落的评论列表）。

请求体 `FQCommentListRequest`：

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `chapterId` | string | 是 | - | 章节 ID（上游 `group_id`） |
| `bookId` | string | 是 | - | 书籍 ID |
| `paraIndex` | int | 否 | - | 段落索引（从 0 开始） |
| `reqType` | int | 否 | - | 请求类型 |
| `commentSource` | int | 否 | 2 | 评论来源 |
| `commentType` | int | 否 | 1 | 排序：1 SmartHot / 2 TimeAsc / 3 TimeDesc |
| `count` | int | 否 | 20 | 每页数量 |
| `groupType` | int | 否 | 15 | 分组类型 |
| `cursor` | string | 否 | - | 翻页游标 |

响应：`FQNovelResponse<JsonNode>`（上游原始 JSON）。

错误：`章节ID不能为空`、`书籍ID不能为空`（200 + `code=-1`）。

```bash
curl -X POST 'http://127.0.0.1:8099/api/fqcomment/list' \
  -H 'Content-Type: application/json' \
  -d '{"chapterId":"7422333445566778899","bookId":"7276384138653862966","paraIndex":0}'
```

### 5.3 `POST /api/fqcomment/reply/list`

段评回复列表。

请求体 `FQCommentReplyListRequest`：

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `commentId` | string | 是 | - | 评论 ID |
| `bookId` | string | 否 | - | 书籍 ID |
| `chapterId` | string | 否 | - | 章节 ID（上游 `group_id`） |
| `commentSource` | int | 否 | 502 | 评论来源（502=回复） |
| `groupType` | int | 否 | 15 | 分组类型 |
| `count` | int | 否 | 20 | 每页数量 |
| `cursor` | string | 否 | - | 翻页游标 |

响应：`FQNovelResponse<JsonNode>`。错误：`评论ID不能为空`。

### 5.4 `GET /api/fqcomment/health`

`{status, service:"FQComment Service", timestamp}`。

---

## 6. SSR 段评页面 `/api/ssr`

两个接口均返回 `text/html;charset=UTF-8`，可直接在浏览器/WebView 中打开。

### 6.1 `GET /api/ssr/comment-page`

| 参数 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `bookId` | string | 是 | 书籍 ID |
| `chapterId` | string | 是 | 章节 ID |
| `paraIndex` | int | 是 | 段落索引，≥0 |
| `cursor` | string | 否 | 翻页游标 |

返回完整 HTML 页面；参数非法 → 400（统一 JSON 错误体）；上游失败时返回页面内错误提示（HTTP 200）。

### 6.2 `GET /api/ssr/comment-replies`

| 参数 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `commentId` | string | 是 | 评论 ID |
| `bookId` | string | 否 | 书籍 ID |
| `chapterId` | string | 否 | 章节 ID |
| `cursor` | string | 否 | 翻页游标 |

返回 HTML 片段。`commentId` 空白时返回 `<div class="reply-error">评论ID不能为空</div>`（HTTP 200，供页面内联容错）。

---

## 7. Legado 书源聚合 `/api/legado`

### 7.1 `POST /api/legado/comment`

将段评详情聚合成 Legado 书源可直接消费的文本列表。

请求体 `LegadoCommentRequest`：

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `bookId` | string | 是 | - | 书籍 ID |
| `chapterId` | string | 是 | - | 章节 ID |
| `paraIndex` | int | 是 | - | 段落索引 |
| `count` | int | 否 | 20 | 获取数量 |
| `cursor` | string | 否 | - | 翻页游标 |

响应：

```json
{
  "comments": ["评论1", "评论2"],
  "commentCount": 2,
  "hasMore": false,
  "nextCursor": ""
}
```

上游失败时返回空列表（`comments=[]`、`commentCount=0`、`hasMore=false`），HTTP 仍为 200。

错误（400）：`书籍ID不能为空`、`章节ID不能为空`、`段落索引不能为空`。

```bash
curl -X POST 'http://127.0.0.1:8099/api/legado/comment' \
  -H 'Content-Type: application/json' \
  -d '{"bookId":"7276384138653862966","chapterId":"7422333445566778899","paraIndex":0,"count":20}'
```

---

## 8. 全本下载 `/api/fullbook`

下载结果同时写入 Redis（`saveToRedis=true` 时），可通过下方进度/章节接口查询。
流式接口返回逐行 JSON（每行一个 `FullBookDownloadResponse`），前端按行解析。

`FullBookDownloadResponse` 字段：
`bookId`、`bookInfo`、`totalChapters`、`downloadedChapters`、`currentBatchSize`、`currentBatchIndex`、
`totalBatches`、`chapters`、`chapterIds`、`completed`、`progress`、`message`、`timestamp`。

### 8.1 `POST /api/fullbook/download`

请求体 `FullBookDownloadRequest`：

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `bookId` | string | 是 | - | 书籍 ID |
| `batchSize` | int | 否 | 30 | 每批章节数（≤0 时服务端按 20 处理） |
| `saveToRedis` | boolean | 否 | true | 是否写入 Redis |
| `streamResponse` | boolean | 否 | true | 是否流式返回 |
| `startIndex` | int | 否 | 0 | 起始章节索引 |
| `maxChapters` | int | 否 | 0 | 最大章节数（0=全部） |

响应：`Flux<FullBookDownloadResponse>`（`application/json` 流）。
错误：`bookId` 空白 → 400 `书籍ID不能为空`。

### 8.2 `GET /api/fullbook/download`

简化下载。

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `bookId` | string | 是 | - | 书籍 ID |
| `batchSize` | int | 否 | 30 | 每批章节数 |
| `maxChapters` | int | 否 | 0 | 最大章节数（0=全部） |
| `saveToRedis` | boolean | 否 | true | 是否写入 Redis |

### 8.3 `POST /api/fullbook/download/{bookId}`

简化下载（POST，默认 `batchSize=30`、`saveToRedis=true`、`streamResponse=true`）。

### 8.4 `GET /api/fullbook/chapters/{bookId}`

已下载章节列表。响应：`FQNovelChapterInfo[]`；无缓存 → 404。

### 8.5 `GET /api/fullbook/progress/{bookId}`

下载进度：

```json
{
  "bookId": "...",
  "bookName": "...",
  "totalChapters": 100,
  "downloadedChapters": 40,
  "progress": 40.0,
  "completed": false,
  "timestamp": 1700000000000
}
```

获取失败 → 400 + `{"error":"获取下载进度失败: ..."}`（沿用既有字段，非统一错误体）。

### 8.6 `POST /api/fullbook/auto-resume/{bookId}`

恢复单本书下载。响应：`{success, message, bookId, timestamp}`；失败 → 400（`success=false`）。

### 8.7 `POST /api/fullbook/auto-resume-all`

检查并恢复所有未完成任务。响应：`{success, message, processedBooks, timestamp}`（始终 200）。

### 8.8 `POST /api/fullbook/trigger-auto-resume`

手动触发定时自动恢复任务。响应：`{success, message, processedBooks, timestamp}`。

### 8.9 `GET /api/fullbook/check-all-status`

只检查不恢复。响应：`{success, message, books, timestamp}`。

### 8.10 `DELETE /api/fullbook/chapters/{bookId}`

删除已下载章节。响应：`{success, message, timestamp}`；失败 → 400。

### 8.11 `GET /api/fullbook/health`

`{status, service:"Full Book Download Service", timestamp}`。

---

## 9. 设备管理 `/api/device`

### 9.1 `POST /api/device/register`

注册新设备并更新配置。

请求体 `DeviceRegisterRequest`：

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `deviceBrand` | string | 否 | 随机 | 设备品牌（空则随机生成） |
| `deviceType` | string | 否 | 随机 | 设备型号（空则随机生成） |
| `useRealAlgorithm` | boolean | 否 | true | 使用真实算法生成 OpenUDID |
| `useRealBrand` | boolean | 否 | true | 使用真实品牌型号 |
| `autoUpdateConfig` | boolean | 否 | true | 自动更新配置 |
| `autoRestart` | boolean | 否 | true | 自动重启项目 |

响应：`DeviceRegisterResponse`：`success`、`message`、`deviceInfo`、`errorCode`、`timestamp`。
成功 200，失败 400（`success=false`）。

### 9.2 `POST /api/device/update-config`

请求体 `DeviceInfo`（字段：`deviceBrand`、`deviceType`、`deviceId`、`installId`、`cdid`、`resolution`、
`dpi`、`hostAbi`、`romVersion`、`osVersion`、`osApi`、`userAgent`、`cookie`、`aid`、`versionCode`、
`versionName`、`updateVersionCode`、`androidId`、`openudid`、`clientudid`、`sigHash`、`ipv6Address`、
`deviceManufacturer`、`cpuAbi`、`releaseBuild`、`displayDensity`、`rom`、`reqId`、`apkFirstInstallTime`、
`genTime`、`rticket`）。

响应：`{success, message, timestamp}`；失败 400。

### 9.3 `POST /api/device/restart`

重启进程。响应：`{success, message, timestamp}`；失败 400。

### 9.4 `POST /api/device/register-and-restart`

注册并自动更新配置、重启。响应：`{success, message, deviceInfo, timestamp}`；失败 400。

### 9.5 `GET /api/device/current-config`

当前设备配置。响应：`DeviceInfo`；不存在 → 404。

### 9.6 `GET /api/device/pool/status`

设备池状态（直接返回服务层 Map：`enabled`、`targetSize`、`currentSize`、`nextIndex`、`devices`）。

### 9.7 `POST /api/device/pool/rebuild`

重建设备池，返回重建后的状态 Map。

### 9.8 `GET /api/device/health`

`{status, service:"Device Management Service", timestamp}`。

---

## 10. 签名生成 `/api/fq-signature`

调用 unidbg 模拟 `libmetasec_ml.so` 生成签名头。返回值以实际生成结果为准（常见 `X-Argus`、`X-Ladon`、
`X-Khronos`、`X-Gorgon`、`X-Helios`、`X-Medusa`、`X-Soter` 等）。

> 注意：签名引擎不可用/线程池繁忙时，接口仍返回 HTTP 200，响应体为 `{"error":"..."}`。
> 调用方必须先判断是否存在 `error` 字段再使用签名头。

### 10.1 `POST /api/fq-signature/generateSignature`

请求体：`{"url":"...", "headers":"..."}`（`headers` 为原始多行头字符串，可省略，默认空串）。
`url` 空白 → 400 `URL参数不能为空`。

### 10.2 `POST /api/fq-signature/generateSignatureWithMap`

请求体：`{"url":"...", "headerMap":{"X-A":"1"}}`。`headerMap` 必须是 JSON 对象，否则 400 `headerMap 必须是 JSON 对象`。

### 10.3 `POST /api/fq-signature/generateSignatureSimple`

请求体：`{"url":"..."}`（等价于空 headers）。

### 10.4 `GET /api/fq-signature/test?url=...`

GET 测试接口，`url` 必填；缺失 → 400 `缺少必填参数: url`。

### 10.5 `GET /api/fq-signature/health`

`{status, service:"FQ Signature Service", timestamp}`。

---

## 11. 缓存 `/api/cache`

> 仅用于本地排查，直接读写服务使用的 Redis 键。

| 方法 | 路径 | 说明 | 响应 |
|---|---|---|---|
| GET | `/api/cache/book/{bookId}/info` | 缓存书籍信息 | `FQNovelBookInfo`；无 → 404 |
| GET | `/api/cache/book/{bookId}/chapters` | 缓存章节 ID 列表 | `{bookId, count, chapterIds}`；无 → 404 |
| GET | `/api/cache/keys?pattern=...` | SCAN 查询键（非 KEYS） | `{pattern, count, keys}` |
| GET | `/api/cache/value?key=...` | 读取字符串值 | `{key, value}` |
| GET | `/api/cache/delete?key=...` | 删除键（GET 兼容） | `{key, deleted}` |
| DELETE | `/api/cache/delete?key=...` | 删除键 | `{key, deleted}` |

`deleted` 为 Redis 返回的布尔值（键不存在时为 `false`）。

---

## 12. 管理后台 `/api/admin`

鉴权规则见 0.5。除特别说明外均返回 JSON。

### 12.1 `POST /api/admin/auth`

请求体：`{"password":"..."}`。

| 场景 | 状态码 | 响应 |
|---|---|---|
| 未配置管理密码 | 503 | `{success:false, message:"管理后台未配置密码，请通过环境变量 APPLICATION_ADMIN_PASSWORD 设置"}` |
| 密码为空/空白/请求体为空 | 400 | `{success:false, message:"密码不能为空"}` |
| 密码错误 | 401 | `{success:false, message:"密码错误"}` |
| 成功 | 200 | `{success:true, message:"认证成功", token:"<24h 有效令牌>"}` |

### 12.2 `POST /api/admin/logout`

请求头 `X-Admin-Token` 必填（缺失/无效 → 401）。响应：`{success:true, message:"已退出登录"}`。

### 12.3 `GET /api/admin/config`

返回当前配置文件 YAML（`text/plain`）。敏感键（`password/passwd/secret/token/api-key/access-key/cookie`）
的值被替换为 `****`。

### 12.4 `PUT /api/admin/config`

请求体：完整 YAML 文本（`text/plain` 或 `application/json` 字符串）。

- 成功：`{success:true, message:"配置已保存，可使用热重载或重启加载生效", timestamp}`
- YAML 非法：400 `{success:false, message:"YAML 格式无效: ..."}`
- 空内容：400 `{success:false, message:"配置内容不能为空"}`
- 其他失败：500 `{success:false, message:"保存失败"}`

### 12.5 `POST /api/admin/refresh`

热重载配置。`ContextRefresher` 不可用 → 503；
成功：`{success:true, message:"配置已热重载", changedKeys:[...], timestamp}`；失败 500。

### 12.6 `POST /api/admin/restart`

重启项目。成功：`{success:true, message:"重启已触发", timestamp}`；失败 500。

### 12.7 `GET /api/admin/monitor`

运行监控快照，顶层字段：

| 字段 | 说明 |
|---|---|
| `jvm` | `totalMemory`/`totalMemoryMB`/`freeMemory`/`freeMemoryMB`/`maxMemory`/`maxMemoryMB`/`usedMemory`/`usedMemoryMB`/`memoryUsagePercent`/`availableProcessors`/`uptime`/`systemLoadAverage` |
| `threads` | `activeCount`/`totalCount` |
| `devicePool` | 设备池状态 |
| `signatureCache` | 签名缓存统计（Worker 存在时） |
| `redis` | `connected`/`ping` 或 `connected:false` + `message`/`error` |
| `httpClient` | `connectTimeoutMs`/`readTimeoutMs`/`maxConnections`/`maxConnectionsPerRoute` |
| `disk` | `totalSpaceMB`/`freeSpaceMB`/`usableSpaceMB`/`usedPercent` |

### 12.8 `GET /api/admin/device-pool`

设备池状态 Map（同 9.6）。

### 12.9 `POST /api/admin/device-pool/rebuild`

`{success:true, message:"设备池已重建", status}`。

### 12.10 `POST /api/admin/device-pool/remove?deviceId=...`

`deviceId` 空白 → 400 `{success:false, message:"deviceId 不能为空"}`；
成功：`{success:true, message:"设备已移除", status}`；未找到：`{success:false, message:"未找到设备或设备池未启用"}`（200）。

### 12.11 `POST /api/admin/device-pool/add`

`{success, message, status}`。

### 12.12 `GET /api/admin/health`

公开接口：`{status:"UP", service:"Admin Management", timestamp}`。

### 12.13 `GET /api/admin`

302 重定向到 `/admin/login.html`（无需令牌）。

---

## 附录 A：上游番茄接口逆向资料

> 以下内容来自 APK 反编译（番茄小说 6.8.1.32）、Rust 二进制逆向（Tomato-Novel-Downloader v2.4.10，
> official-api feature）与公开资料，用于理解本服务转发/解析的上游协议。
> 上游协议可能随 App 版本变化，**以本服务实现与实测为准**。

### A.1 关键源类（APK）

- `com.dragon.read.saas.ugc.rpc.CommentApiService`
- `com.dragon.read.saas.ugc.model.GetIdeaListRequest`
- `com.dragon.read.saas.ugc.model.GetCommentListRequest`
- `com.dragon.read.saas.ugc.model.CommentBusinessParam`
- `com.dragon.read.net.CommentManager`

关键源结构（Rust）：`CommentStatsPayload`（6 字段）、`CommentListPayload`（11 字段）、
`ReviewItem`（14 字段）、`ReviewResponse`。

### A.2 上游段评端点（与服务端路由的对应关系）

| 上游方法 | 上游路径 | 用途 | 本服务端点 |
|---|---|---|---|
| POST | `/novel/commentapi/idea/list/{item_id}/v1` | 段评统计（各段评论数） | `POST /api/fqcomment/idea` |
| POST | `/novel/commentapi/comment/list/{group_id}/v1` | 段评详情（段内评论列表） | `POST /api/fqcomment/list`、`/api/legado/comment`、SSR |
| POST | `/novel/commentapi/reply/list/{comment_id}/v1` | 段评回复列表 | `POST /api/fqcomment/reply/list` |

> 早期文档把「统计」写在 `comment/list`、「详情」写在 `idea/list`，与代码实现相反，此处已纠正。
> 本服务固定 `item_version="1"`，`comment_source` 默认 2（段评）/502（回复），`group_type` 默认 15。

#### 统计请求参数（`CommentStatsPayload`）

| 字段 | 类型 | 说明 |
|---|---|---|
| `chapter_id` | string | 章节 ID |
| `aid` | string | 固定 `"1967"` |
| `install_id` | string | 设备注册所得 |
| `item_version` | string | 本服务固定 `"1"` |
| `business_param` | string | 业务参数（含 book_id） |
| `comment_source` | string | 评论来源枚举值 |

统计响应由 `extract_para_counts_from_stats()` 解析，支持至少 5 种格式：

1. 对象映射：`{"0":{"count":3},"1":{"count":1}}`
2. `data` 嵌套：`{"data":{"0":{"count":3}}}`
3. `paras` 包装：`{"paras":{"0":{"count":3}}}`
4. 数组形式（`data_list`/`list`/`idea_list`/`ideas`）：`{"data_list":[{"para_index":0,"count":3}]}`
5. 多层嵌套（`detail.data_list`/`detail.list`/`data.data_list`）

#### 详情请求参数（`CommentListPayload`）

| 字段 | 类型 | 说明 |
|---|---|---|
| `chapter_id` | string | 章节 ID |
| `aid` | string | 固定 `"1967"` |
| `install_id` | string | 设备注册所得 |
| `item_version` | string | 来自目录 API（本服务固定 `"1"`） |
| `business_param` | string | 业务参数（book_id/item_version/para_index） |
| `comment_source` | string | 评论来源（段评=2） |
| `comment_type` | string | 排序模式（0/2） |
| `count` | u64 | 每段返回数量 |
| `group_type` | string | 分组类型（15） |
| `extra_query` | string | 额外查询参数 |
| `para_index` | i32 | 段落索引（从 0 开始） |

> 每个段落需单独请求详情接口；不应在段落级再开并发（已在章节级 worker 池内运行，段级并发易触发风控）。

#### 详情响应（`ReviewResponse` / `ReviewItem`）

```rust
struct ReviewResponse { reviews: Vec<ReviewItem>, meta: ReviewMeta }
struct ReviewMeta { para_content: Option<String> }
```

`ReviewItem`：`user`、`text`、`images`、`created_ts`、`created_iso`、`digg_count`、`reply_count`、
`comment_id`、`content_type`、`extra`、`total`、`content`、`cursor`、`comment`/`common`/`expand`。
`ReviewUser`：`user_id`、`user_name`、`user_avatar`、`gender`、`image_data_list`/`image_data`、
`user_title_info`、`sticker`。
`ReviewImage`：`url`、`height`、`format`、`web_url`。

### A.3 前置条件：设备注册与密钥

1. `POST https://log.snssdk.com/service/2/device_register/` — 获取 `device_id`、`install_id`、`iid`
2. `GET https://log.snssdk.com/service/2/app_alert_check/` — 激活 `iid`
3. `POST https://api5-normal-sinfonlinec.fqnovel.com/reading/crypt/registerkey` — 获取 AES 解密密钥

`DeviceProfile` 主要字段：`device_brand`、`device_model`、`os_version`、`os_api`、`cpu_abi`、
`rom_version`、`cdid`/`clientudid`、`resolution`、`dpi`、`manifest_version_code`、`device_platform`。

### A.4 枚举值

**comment_source**：0 None / 1 NovelBookComment / 2 NovelParaComment（段评）/ 3 NovelParaCommentExposed /
4 NovelItemComment / 502 NovelParaReply（回复）。

**comment_type（sort_mode）**：0 默认 / 1 SmartHot / 2 TimeAsc / 3 TimeDesc。
段评策略：优先 `2`，失败兜底 `0`。

**group_type**：15 = Item（段评）。

**server_channel**：17 = NovelItemCount（统计）/ 18 = NovelItemList（列表）。

### A.5 安全头 / 风控

| 头 | 来源 | 说明 |
|---|---|---|
| `X-Argus` | 纯 Rust 实现（非 JNI） | 反爬签名 |
| `X-Ladon` | 同上 | 辅助签名 |
| `X-Khronos` | Unix 时间戳 | 防重放 |
| `x-ss-req-ticket` | 每请求 | 请求票据 |
| `x-vc-bd` | App 版本 | 版本兼容标识 |
| `x-tt-store-region` | `cn-zj` | 区域标识 |
| `x-xs-from-web` | 布尔值 | 来源标记 |
| `x-reading-request` | 布尔值 | 阅读请求标识 |
| `tt-data` | `a` | 设备数据参数 |
| `Cookie` | `install_id=; store-region=cn-zj` | 会话 |

User-Agent 示例：

```
com.dragon.read.oversea.gp/70132 (Linux; U; Android 11; zh_CN; MI 9; Build/RQ3A;tt-ok/3.12.13.4-tiktok)
```

### A.6 已知问题与限制

1. **域名差异**：海外版 APK（`com.dragon.read.oversea.gp`）生成的 `X-Argus` 在大陆版 `api.fqnovel.com`
   的 commentapi 路径上返回 `Code 110001 "未知异常"`；推荐 `api5-normal-sinfonlinec.fqnovel.com`。
2. **段评必须 EPUB**：Rust 下载器中段评仅当输出格式为 EPUB 时启用（`progress.rs:123`）；
   本服务的段评接口不依赖输出格式。
3. **并发控制**：章节级 worker 1–8 线程，段落级串行，媒体下载 worker 在段评 worker 间均分。
4. **item_version 依赖**：上游要求目录 API 返回值；本服务固定传 `"1"`。
5. **软限流**：上游失败时 200ms 退避。

### A.7 缓存格式（Rust 下载器）

```json
{
  "chapter_id": "7422333445566778899",
  "book_id": "7276384138653862966",
  "item_version": "1",
  "top_n": 10,
  "paras": {
    "0": { "count": 3, "detail": { "reviews": [], "meta": { "para_content": "..." } } },
    "1": { "count": 1, "detail": null }
  }
}
```

路径 `{book_folder}/segment_comments/{chapter_id}.json`，原子写入（`.part` → `rename`）。
