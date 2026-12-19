# PocketBase v0.43.3 兼容性变更

PocketBase Java **v0.7.2** 从 Java v0.7.1 升级，覆盖官方 [v0.43.1](https://proxy.golang.com.cn/ganigeorgiev.com/pocketbase/pocketbase/@v/v0.43.1.info)（`8e44a21343687c926bc03aadf19e64cf2065ad5d`）→ [v0.43.2](https://proxy.golang.com.cn/ganigeorgiev.com/pocketbase/pocketbase/@v/v0.43.2.info)（`e8c0117a0cd66d425b7a3d29764fa0ca3c550c6a`）→ [v0.43.3](https://proxy.golang.com.cn/ganigeorgiev.com/pocketbase/pocketbase/@v/v0.43.3.info)（`4149fda8c52905f09fdfc8e8265aa56c3f057016`）。这是补丁升级，未新增 HTTP 路由或要求应用数据迁移。

| 官方变更 | Java v0.7.2 实现 |
| --- | --- |
| 文件操作安全加固（v0.43.2, #8384）：操作前校验新建记录 ID、仅在干净 EOF 时视为空目录 | 新增共享 `RecordFileSafetySupport`，在 `RecordRepository` 与 `JsonFileStore` 创建新记录及执行文件操作前校验 `id` 字段规则、默认 255 长度上限、非法/控制字符、Windows 保留名及大小写不敏感唯一性；统一约束存储目录与文件名、拒绝路径越界和符号链接。删除文件仅限现有记录自身引用的普通文件名并同步清理缩略图缓存；`isEmptyDirectory` 在异常时返回 `false`。 |
| 多文件字段创建回归修复（v0.43.3）：移除新建记录上传前的空目录检查 | `writeFileChanges` 不再要求新建记录目录在写入前为空，允许同一请求创建含多个文件字段（及多文件上传）的记录并避免同请求文件名冲突；关系库带文件写入使用事务并在失败或 `/api/batch` 回滚时删除已写入文件与空新记录目录，JSONL 存储亦在落盘失败时回滚内存记录、已写文件与空目录。同时修复 `/api/batch` 四段式 `PUT /api/collections/{collection}/records` 从 `body.id` 解析 upsert 目标且不修改原请求体。 |
| `__pbDBOptimize__` cron 改为每日两次（`0 */12 * * *`），SQLite 使用 `PRAGMA optimize=0x1fffe` | `RelationalStorageEngine` 与 `JsonFileStore` 的 `__pbDBOptimize__` 表达式均更新为 `0 */12 * * *`；SQLite 优化改为 `database.dsl().fetch("PRAGMA optimize=0x1fffe")`（配合 `PRAGMA wal_checkpoint(TRUNCATE)`）以强制检查全部表的统计信息。 |
| 允许超管在实时订阅过滤中使用隐藏字段 | `RecordFieldResolverSupport` 将隐藏字段校验前移至非关系叶节点返回之前，并新增共享 `matchesRealtimeFilter`：复用 `rejectSuperuserOnlyRuleFields` 与 `SearchFieldValidationSupport.validateRecordFilter`，允许超管按隐藏字段与隐藏关系过滤实时事件；非超管使用隐藏字段、`@request.*`/`@collection.*`、未知字段或非法表达式时返回 `false`（静默不投递事件，不影响写入方请求）。 |

## 不适用的 Go / JSVM 变更

- Go/JSVM 的 `record.GetUnsavedFiles(fieldName)` 规范化为返回空切片而非 `nil`（及 `types.d.ts` 更新）：Java 不提供该 Go/JSVM 运行时接口。
- `golang.org/x/*` 依赖升级仅适用于 Go 构建。
- 官方 Admin UI 源码（`ui/src/*`）无功能变动，仅更新版本号并重新构建；npm `pocketbase` JS SDK 最新仍为 `0.29.0`。

## 验收入口

- `V0433CompatibilityTest`：多文件字段创建与下载、重复/异大小写/越界/保留 ID 拒绝且保护既有文件、跨记录删除防护、4 段式 batch upsert、失败 batch 文件与空目录回滚、`__pbDBOptimize__` 调度与 SQLite `sqlite_stat1` 统计、超管/普通用户/访客实时隐藏字段过滤。
- `RecordFieldResolverSupportTest`：隐藏字段排序与实时过滤（直接隐藏字段、隐藏正向/反向关系、`@request.*`、畸形表达式）。
- `LocalPocketBaseServerTest`、`PocketBaseClientTest`：同步 `__pbDBOptimize__` 为 `0 */12 * * *`。
- `AdminUiPlaywrightTest`：验证后台页脚版本为 `PocketBase v0.7.2`。
- `cd ui && npm test && npm run build`：前端单测、九语言 key 一致性及嵌入资源重建。

本地验收：SQLite 370 项通过、1 项跳过（Dart），其中 16 项 Playwright 全部通过（含页脚 `PocketBase v0.7.2`）；JSONL 352 项通过、3 项跳过（Dart 和 2 个关系库专用用例）。前端 13 个测试文件 / 70 项测试全部通过，embedded Admin UI 构建与 `spotless:check`（173 个 Java 文件）通过，`target/pocketbase-java-0.7.2-all.jar` 打包成功。未在本轮本地运行真实 MySQL/PostgreSQL、Dart SDK 或 GraalVM Native Image 验收。

上一版本的展开权限、日志分页与图表尺寸兼容范围见 [v0.43.1 报告](PocketBase-v0.43.1-Compatibility.md)。
