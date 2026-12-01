# PocketBase v0.43.0 兼容性变更

PocketBase Java **v0.7.0** 从 Java v0.6.2（官方 v0.42.3 兼容基线）升级。对照官方固定标签 [v0.42.3](https://proxy.golang.org/ganigeorgiev.com/pocketbase/pocketbase/@v/v0.42.3.info)（`c5003ce63deee71cc6821f338f0d4e1994b3db40`）与 [v0.43.0](https://proxy.golang.org/ganigeorgiev.com/pocketbase/pocketbase/@v/v0.43.0.info)（`928fa9bcfc4744c5c3dc057d3766dd28984c2e99`）。历史基线和验收见[文档索引](README.md)。

## HTTP 与 Admin UI

| 官方 v0.43.0 变更 | Java v0.7.0 实现 |
| --- | --- |
| OAuth2 回调及跨 IP 确认 | `GET/POST /api/oauth2-redirect` 直接返回 HTML，不再跳转到管理界面哈希路由。与原 SSE 连接 IP 一致时直接完成；IP 不一致且提供商返回授权码时，显示两个 IP、确认和取消按钮。Apple 的 `form_post` 和名称接力保留。 |
| `POST /api/oauth2-redirect/confirm` | `state` 为原订阅 ID；`key` 为确认页的一次性值，省略或传空表示取消。成功返回 HTML 200，失败或取消返回 HTML 400。系统通过原来的 `@oauth2` SSE 发送 `{state, code, error?}`，随后仅移除 `@oauth2` 订阅。 |
| 确认限制及隐私 | 同一 `state` 和来源 IP 每 180 秒允许 3 次有效提交，限制独立于常规 API 限流配置。超限时向原订阅发出错误并关闭本次认证。回调码和确认 key 不会出现在活动日志的 URL，失败仍记录 WARN。 |
| 搜索历史下拉宽度 | 记录页与日志页共用下拉组件，桌面固定宽 400px，窄视口最多占 90%。可以应用前一次搜索或移除历史；Java 版仍只在当前浏览器会话内保留历史。 |
| 无 JavaScript 说明 | 内嵌的 `/_/` 在关闭 JavaScript 时显示静态说明；搜索历史交互文案覆盖全部九个语言目录。 |
| SQL JOIN 别名冲突 | Java 的嵌套关系和规则解析按路径分段遍历记录，不借助由集合名及字段名拼接的 SQL JOIN 别名。以 `a.b_c` 和 `a_b.c` 并存作为回归，不更改用户定义的视图 SQL。 |

升级后请继续用 SDK 提供的 OAuth2 登录流程，或者让调用方处理回调 HTML，不要再依赖回调的 HTTP 303/307 或管理界面跳转。反向代理下仍应正确配置 `trustedProxy.headers`，仅信任由受控代理覆盖的请求头。
Java 为每条 SSE 连接最多保留 16 个待确认回调，待确认授权码的总长度上限为 65,536 字符，超出时优先移除最早的待确认项。

## Java 适配边界

上游 `core.App.Context()`、`App.WithContext(ctx)`、Go 插件的事件/方法签名以及 JSVM `$app.withContext(...)` 和 `TimeoutContext` 属于官方 Go/JSVM 嵌入式运行时。本项目没有这些扩展运行时，HTTP 兼容不包含对应的 Go 或 JSVM 扩展 API。备份、SQL 和头像下载通过各自现有的 Java 服务与生命周期执行，未增加名义上相同但行为不同的公开接口。`golang.org/x/*` 依赖升级不适用于 Java。

## 验收入口

- `RouteConformanceTest`、`LocalPocketBaseServerTest` 和 `RealtimeHubTest`：路由、同 IP、跨 IP、Apple 回调、错误/取消、一次性消费、独立限流、慢流及日志脱敏。
- `RecordFieldResolverSupportTest`：同名拼接风险的嵌套关系路径仍独立解析。
- `LocalPocketBaseServerTest`：在同一条 HTTP/1.1 连接上连续触发两项维护任务，两次都必须返回 204；未消费的非空请求体会明确关闭连接。
- `JsSdkSmokeTest`：使用官方 JS SDK v0.29.0 和本地 OAuth2 提供商，验证跨 IP 确认后自动完成授权码交换。
- `cd ui && npm test`：前端单测及九语言 key 集合一致性；`npm run build` 生成嵌入管理资源。
- `AdminUiPlaywrightTest`：无 JavaScript 说明、搜索历史在桌面与窄屏的宽度、后台其余回归。
- GitHub `CI Release Gate`：SQLite、JSONL、MySQL、PostgreSQL、官方 SDK、Admin UI 和 Linux Native。MySQL 8.0 和 PostgreSQL 15 由独立的临时服务启动，缺少数据库连接不能以跳过测试通过。`Native Release Build` 发布 Linux amd64、macOS arm64 和 Windows amd64 二进制。
