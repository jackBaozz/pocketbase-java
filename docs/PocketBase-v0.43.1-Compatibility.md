# PocketBase v0.43.1 兼容性变更

PocketBase Java **v0.7.1** 从 Java v0.7.0 升级。对照[官方发布记录](https://ganigeorgiev.com/pocketbase/pocketbase/releases)及固定源码标签 [v0.43.0](https://proxy.golang.com.cn/ganigeorgiev.com/pocketbase/pocketbase/@v/v0.43.0.info)（`928fa9bcfc4744c5c3dc057d3766dd28984c2e99`）→ [v0.43.1](https://proxy.golang.com.cn/ganigeorgiev.com/pocketbase/pocketbase/@v/v0.43.1.info)（`8e44a21343687c926bc03aadf19e64cf2065ad5d`）。这是补丁版本，未新增 HTTP 路由或要求应用数据迁移。

| 官方变更 | Java v0.7.1 实现 |
| --- | --- |
| 非超管不能 `expand` 隐藏的关系字段 | 在共享记录输出层检查每一段正向、反向及嵌套关系。反向展开使用原关系字段的 `hidden` 属性；只省略无权展开的分支，不把整个请求改为错误响应。对于可展开的关系，仍须通过目标记录的 View API rule。超管可正常展开。 |
| 官方反向展开使用来源字段确定集合和形状 | 支持 `collection_via_field`（及旧拼写 `collection(field)`）。反向展开默认返回数组；存在相应单列唯一索引时返回对象。单段最多取 1,000 条匹配的反向记录，展开最多六层，与官方边界一致。 |
| 新日志持续写入时，日志分页不重叠 | 第一页不加额外时间边界；加载更早日志时使用第一页首条日志的 `created` 作为上限，和已有筛选及图表时间范围同时生效。直接打开含页码的链接也先获取第一页。刷新会重建该基准，允许新日志出现。这个机制不冻结数据库，当前快照期间删除日志或新增日志恰好具有相同时间戳时仍可能影响偏移分页。 |
| 调整日志图表纵轴宽度 | 使用官方 55/65/70px 档位，并为实际格式化后的长数字预留足够空间。 |

日志时间过滤和排序按实际时间而非不同精度的 ISO 字符串顺序进行，不改变 API 返回的时间格式。列表在相同时间戳下按日志 ID 确定顺序。

## 不适用的 Go 变更

Go 嵌入式 `ExpandRecord(s)` 的自定义 fetch 回调参数由集合改为关系字段（反向关系使用合成字段）。Java 不提供该 Go/JSVM 扩展接口，普通 REST 参数不变。官方 `modernc.org/sqlite` 1.64.0、`golang.org/x/*` 及 Go 1.27.5 构建变更不适用于 Java 的 JDBC、JVM 或 GraalVM，未替换 Java 数据库驱动。

## 验收入口

- `V0431CompatibilityTest`：匿名、已登录用户和超管的展开权限、查看规则、嵌套分支、反向关系对象/数组形状和登录响应。
- `LogQuerySupportTest`：不同小数秒精度的日志时间排序和分页上限。
- `AdminUiPlaywrightTest`：持续写入日志时加载下一页、带页码直接访问、图表长数字布局、后台页脚版本。
- `cd ui && npm test && npm run build`：前端单测、九语言 key 一致性、嵌入管理资源构建。

本地验收：SQLite 367 项通过、1 项跳过（Dart），其中 16 项 Playwright 全部通过；JSONL 349 项通过、3 项跳过（Dart 和两个关系库专用用例）。前端 70 项测试通过，JAR 打包成功。macOS ARM64 Native 通过 SQLite 启动与重启持久化、CORS、OAuth2 回调、Admin UI 及官方 JS SDK 0.29.0 冒烟。未在本轮本地运行真实 MySQL/PostgreSQL 或 Dart SDK 验收。

上一版本的 OAuth2、SDK、数据库和原生构建兼容范围见 [v0.43.0 报告](PocketBase-v0.43.0-Compatibility.md)。
