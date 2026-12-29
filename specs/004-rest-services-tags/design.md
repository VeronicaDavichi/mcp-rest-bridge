# Design: 管理面 REST：首页、服务、服务批量、标签（004-rest-services-tags）

> 父 [001](../001-backend-scope/README.md) · 依赖 [002](../002-backend-foundation/README.md)、[003](../003-database-schema/README.md) · 依据：接口稿 §5.1/§5.2/§5.3/§5.5/§6，数据库稿 §8.5~§8.8，决策记录 §6.7。

## 目标与范围

**19 个接口**的字段级契约：首页 2、服务 8、服务批量 4、标签 5。实现决策尽量在本 spec 定死（见 R1~R14），开发不再拍板。

## 通用约定（R1~R10）

| # | 决策 |
| --- | --- |
| R1 | 所有 `id` 出参为字符串；入参路径 id 解析为 Long，非法/不存在/跨租户 → `40401`（不泄露存在性）。 |
| R2 | 所有成功响应 HTTP 200 + `20000`；删除成功 `data=null`；批量部分失败 `20001`（见 R8）。 |
| R3 | 服务/标签的单条 `PUT` 与删除**必须带当前 `version`**（PUT 放 body；DELETE 放 query `?version=N`）；失配 → `40901`，`data.current` 为当前完整对象（标签为当前标签对象）。 |
| R4 | `PATCH .../status` 与批量 enable/disable/tags **不要求 version**；状态变化用幂等 set 语义（值未变则不写、不涨 version）。 |
| R5 | 列表排序固定：服务 `updated_at DESC, id DESC`；标签 `name_norm ASC, id ASC`；下拉 `name_norm ASC, id ASC`。分页默认 10、上限 100。 |
| R6 | `keyword` 对 `name_norm LIKE '%kw%'` 或 `description LIKE '%kw%'`（`kw` 转小写、转义 `%_\`）；`tagIds` 语义 = **任一命中**（OR），逗号分隔；`enabled` 精确匹配。 |
| R7 | 写路径一律「校验 → 预检唯一性（`40002`）→ 落库；落库瞬间唯一约束冲突 → `40901`」；跨租户一律 40401。 |
| R8 | 批量统一形态（见「批量」）：`ids` 或 `items` 1..200，去重保序；逐项独立事务（失败不影响其他项）；全成功 `20000`、有失败 `20001`，`data={successIds:[],failed:[{id,code,message,currentVersion?}]}`。 |
| R9 | 审计（002 AuditService）：服务 `SERVICE_CREATE/UPDATE/DELETE/STATUS`、`SERVICE_BATCH_ENABLE/DISABLE/DELETE/TAGS`；标签 `TAG_CREATE/UPDATE/DELETE/RENAME`。批量写 1 条汇总审计（target_type 对应批量）。detail_json 白名单：名称/id/计数，不含 URL 凭据。 |
| R10 | 所有 `LIKE` 都用参数绑定 + 转义；`name_norm` 规范化 = trim → NFKC → lowercase（下同）。 |

## 字段契约：服务与鉴权参数

`ServiceInput`（`POST /services`；`PUT /services/{id}` 追加 `version`）：

| 字段 | 类型 | 必填 | 校验 / 默认 |
| --- | --- | --- | --- |
| `name` | string | 是 | trim 后 1..100；租户内 `name_norm` 唯一（`40002`「服务名已存在」） |
| `shortName` | string | 是 | trim；无空白/控制字符；**半角单位 1..8**（ASCII=1，非 ASCII=2）→ 超限 `40001`；存 `VARCHAR(8)`（按字符） |
| `urlPrefix` | string | 是 | 绝对 http/https URL，≤500；禁 userinfo、query、fragment；**去末尾 `/`** 归一；否则 `40001` |
| `description` | string? | 否 | ≤500，trim；默认 null |
| `enabled` | boolean | 否 | 默认 `true` |
| `tagIds` | string[] | 否 | 去重保序；每个必须存在且未删；否则 `40001`（field `tagIds`）；默认 `[]` |
| `authParams` | AuthParamInput[] | 否 | ≤100；按数组顺序赋 `seq=1..n`；默认 `[]` |

`AuthParamInput`：

| 字段 | 类型 | 必填 | 校验 / 语义 |
| --- | --- | --- | --- |
| `id` | string? | 否 | 仅 PUT 可用（引用本服务现有行）；新建传 id → `40001`；未知/非本服务 id → `40001` |
| `location` | enum | 是 | `COOKIE\|HEADER\|QUERY\|BODY_RAW\|BODY_JSON\|FORM_DATA` |
| `originName` | string | 是 | 1..100；trim |
| `mcpName` | string | 是 | 1..64，`^[A-Za-z_][A-Za-z0-9_]*$`；服务内唯一；否则 `40001` |
| `description` | string? | 条件 | ≤500；**动态模式（value=null）必填** |
| `value` | string? | 否 | ≤1000；`null`=动态（进 inputSchema）；`''`=固定空串（不进）；非空=固定值（不进）。PUT 时 `***` = 保留原值（需带 id） |
| `sensitive` | boolean | 否 | 默认 `true`；固定值读回 `***`（动态或 false 按原值/null） |
| `relation` | enum | 是 | `AND\|OR`；**同服务所有行必须相同**，否则 `40001` |
| `required` / `nonEmpty` / `overridable` | — | 不接受 | 服务级恒 `required=1`、`nonEmpty=0`、`overridable=(value IS NULL)`；客户端传了忽略（或 `40001` 未知字段） |

- 动态模式：`overridable=1`、`description` 必填。固定模式：`overridable=0`。`value` 的 `NULL` 与 `''` 严格区分，禁止归一。
- **与工具参数的联合唯一（005 T7）**：保存服务鉴权参数时，所有**动态** `authParams.mcpName` 必须与该服务下全部未删工具的**动态**参数 `mcpName`（含派生 pathParams）互不重复；冲突 → `40001`（field `authParams[i].mcpName`）。保存工具时做对称校验。
- 校验顺序：字段规则 → mcpName 唯一 → tagIds 存在 → 服务名唯一。所有失败 `40001` 的 `data.errors[]` 列出全部字段错误。

`ServiceDetail` 出参：`{id,name,shortName,urlPrefix,description,enabled,tags:[{id,name,color}],authParams:[...],version,createdAt,updatedAt}`；authParam 出参多 `seq,required,nonEmpty,overridable`；`value` 规则：动态=null；固定+sensitive=`***`；固定+非敏感=明文。列表项用同结构去掉 `authParams`。

## 接口逐条

| 方法/路径 | 请求 | 响应 / 行为 |
| --- | --- | --- |
| `GET /dashboard/overview` | 无 | `{services,tools,resources:0,prompts:0}`；服务/工具 = 未软删总数（不论 enabled） |
| `GET /dashboard/traffic` | query `from,to,granularity(hour\|day)` | 默认 `to=now,from=now-7d,day`；范围：hour ≤7d、day ≤90d，否则 `40001`；`data={from,to,granularity,points:[{bucketStart,calls,failures,avgDurationMs}]}`；来源 `mcp_operation_log`（`source='MCP' AND action='TOOLS_CALL'`），按 UTC 自然桶（方言层时间桶 SQL），空桶补 0；`failures`=result FAIL；`avgDurationMs` 四舍五入，无数据 0。**A16 定案：指标=调用数/失败数/平均耗时** |
| `GET /services` | `keyword,tagIds,enabled,page,pageSize` | 分页 A；项=列表项；按 R5/R6 |
| `POST /services` | `ServiceInput` | 201? 否——HTTP 200 + 完整 `ServiceDetail`；`version=0`；记审计 |
| `GET /services/options` | 无 | `data=[{id,name,shortName,enabled}]`，全部未删服务，按 R5；不含敏感/鉴权 |
| `POST /services/test-connection` | `{urlPrefix,testPath,authParams?,serviceId?}` | 见下「测试路径」 |
| `GET /services/{id}` | — | `ServiceDetail`；40401 |
| `PUT /services/{id}` | `ServiceInput + version` | 整份替换；`version+1`；`40901` 带 current；返回新 Detail；URL 改动**不**回写已有工具（上游 URL 调用时实时拼） |
| `DELETE /services/{id}?version=N` | — | **级联**：服务软删 + 其下全部工具软删 + 鉴权参数软删 + `service_tag` 物理删（G2 定案）；`version` 必带；返回 null；记审计 |
| `PATCH /services/{id}/status` | `{enabled:boolean}` | 幂等 set；变更时 `version+1`；返回 `{id,enabled,version}`；禁用后其工具对外不可见（007 定义） |

**PUT 的 authParams 整表替换**：带 `id` 且 `value=***` → 保留库中原值（必须 sensitive? 不要求）；带 `id` 其它值 → 覆盖；不带 `id` → 新增；库中存在但请求未出现的 → 软删。全部在同一事务。

**测试路径（A19 定案）**：方法固定 `GET`；URL = 归一 `urlPrefix` + `testPath`（`testPath` 必以 `/` 开头，≤1000，否则 `40001`）；**真实外发**。只注入 `COOKIE/HEADER/QUERY` 的鉴权参数（动态参数无值则跳过；`BODY_*`/`FORM_DATA` 忽略）；`value=***` 时用 `serviceId` 查库按 `id`/`mcpName` 解析，解析不到 → `40001`。**不跟随重定向**；连接 3s / 总 5s；响应体最多读 4KB 作为 `bodyPreview`（UTF-8 lossy）；不落盘、不记日志。超时/DNS/连接失败也是 HTTP 200 + `20000`，返回 `{reachable:false,statusCode:null,durationMs,bodyPreview:null,error:{kind:"TIMEOUT"\|"DNS"\|"CONNECT"\|"TLS"\|"INVALID_RESPONSE",message}}`；收到响应 → `{reachable:true,statusCode,durationMs,bodyPreview,error:null}`（4xx/5xx 也是 reachable）。管理员/开发态动作：**不套 SSRF 私网黑名单**（内网测试是刚需），仍禁非 http(s)。（A19 定案，可复查）

## 批量（R8）

| 接口 | body | 行为 |
| --- | --- | --- |
| `POST /services/batch/enable`、`/disable` | `{ids:[string]}` | 逐项 set `enabled`；同值不写；变更时 `version+1`；失败项 `40401` |
| `POST /services/batch/delete` | `{items:[{id,version}]}` | 逐项按单删语义（含级联）；版本失配 `40901`+`currentVersion`；失败项不删 |
| `POST /services/batch/tags` | `{ids:[string],tagIds:[string],mode:"add"\|"remove"}` | tagIds 必须全部存在（否则整请求 `40001`）；add=INSERT IGNORE 语义、remove=物理删关联；**每个受影响服务 version+1**；`mode` 其他值 `40001` |

- 幂等/失败：对已删服务 → 失败项 `40401`；全部失败时 `20001`；成功项数 0 也按 `20001`。空 `ids`/items 超 200 → `40001`。
- 批量审计：1 条汇总（action 见 R9），`detail_json` 记 `{requested, successCount, failedCount}`。

## 标签

| 接口 | 请求 / 行为 |
| --- | --- |
| `GET /tags` | 无分页；`data=[{id,name,color,version,serviceCount,createdAt,updatedAt}]`，`serviceCount`=未软删服务关联数；按 R5 |
| `POST /tags` | `{name,color?}`；`name` trim 1..50、租户唯一（`40002`）；`color` 匹配 `^#[0-9A-Fa-f]{6}$` 或 null；返回标签对象；`version=0` |
| `PUT /tags/{id}` | `{name?,color?,version}`；至少一项；改名撞名 `40002`（不自动合并）；失配 `40901`+current；返回标签对象；`version+1` |
| `DELETE /tags/{id}?version=N` | 事务：删关联 → 受影响服务 `version+1` → 标签软删；返回 null |
| `POST /tags/rename` | `{tagIds?:string[],newName:string}`；`newName` 1..50；`tagIds` ≤100、去重、必须都存在；见下算法 |

**统一改名（合并）算法**（单事务）：
1. 规范化 `newName`；查未删同名标签 `target`。
2. `tagIds` 为空：有 `target` → 合并结果为 `target`、`created=false`；无 → 新建标签（`color=null`）、`created=true`、无合并。
3. `tagIds` 非空：无 `target` → 取选中里 **id 最小**者为 `target` 并改名为 `newName`；有 `target` → 以 `target` 为准。
4. 把每个选中标签（除 `target`）的关联改挂 `target`（去重），软删这些标签；受影响服务 `version+1`；`target.version+1`（新建则 0）。名称唯一冲突 → `40002` 回滚。
5. 返回 `{tag:{id,name,color,version,serviceCount},created,mergedTagIds:[...],affectedServiceCount}`；`mergedTagIds`=被软删的原标签 id；`affectedServiceCount`=曾关联任一选中标签的未删服务数（新建=0）。
- 审计 `TAG_RENAME`，`detail_json` 记 `created/mergedCount/affectedServiceCount`（不含旧名）。

## 错误与验收

- 40001 典型：`name` 空/超长；`shortName` 超 8 半角单位；`urlPrefix` 非法；`authParams[*]` 字段错/重复 mcpName/relation 不一致/动态无 description/`***` 无 id；`tagIds` 不存在；批量空/超 200；`mode` 非法；测试路径非法；`from/to/granularity` 非法。
- 40002：服务名重复；标签名重复（PUT/创建）。40401：对象不存在/跨租户。40901：version 失配；唯一约束落库冲突；批量项版本失配。40300：由 009 的权限层返回（本 spec 不产生）。
- 验收：每个接口 1 组正例 + 上述错误码反例；软删后同名重建；`***` 保留原值（查询仍见旧值）；服务删除级联工具；标签合并影响服务数；批量部分成功 `20001`；`test-connection` 成功/超时/拒绝/302 不跟随；两库（MySQL/PG）结果一致。

## 不做 / 后续

- 标签按颜色冲突校验、服务排序/自定义排序、导出服务、服务健康探测（A4/A18 已定：圆点=启用状态）；`/mcp/servers` 占位不实现；`resources`/`prompts` 首页计数恒 0；审批模式下的可见性/提交走 010。本 spec 用 dev 固定主体（`DevAuthFilter`：tenantId=1/userId=0/ROOT）跑通，真实鉴权与权限由 009 接入。
