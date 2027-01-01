# PocketBase v0.44.0 兼容性变更

Java v0.7.2 → v0.8.0。比对 [v0.43.3](https://proxy.golang.com.cn/ganigeorgiev.com/pocketbase/pocketbase/@v/v0.43.3.info) 与 [v0.44.0](https://proxy.golang.com.cn/ganigeorgiev.com/pocketbase/pocketbase/@v/v0.44.0.info) 的固定源码包、CHANGELOG 和测试。新标签指向 `150266e5f3e444a47b2e979ac430dd85dbbdc733`。无新增 HTTP 路由。

## 对客户端的影响

- 认证记录更新时，已有非空 tokenKey 发生变化才在更新快照中附加 `tokenKeyChanged: true`。PATCH 与 SSE 均遵守字段选择，不返回密钥，不写入持久化记录。重新 GET、创建、普通更新均无此标记。升级前检查认证集合是否已有同名字段，该名称现为保留字。
- 一体化 OAuth2 流程读取 POST /api/realtime 订阅时的真实 Sec-Fetch-Site 请求头。缺失、same-origin、same-site 沿用原 IP 判断，其余非空值即使同 IP 亦需确认。确认与取消复用 POST /api/oauth2-redirect/confirm，不在页面显示授权码。包含 @oauth2 的连接使用五分钟空闲窗口，其他消息不续期，仍有 Java 原有连接时长上限。
- OAuth2 首次创建时，createData 优先，其次是提供商用户名，最后用显示名生成小写用户名。Java 的 Inflector.slugify 支持上游的拉丁字母、希腊字母和西里尔字母映射。未知字符视为分隔符，不为中文推断拼音。检查字段长度、正则及唯一性，冲突或不合规时支持固定前缀加数字的生成模板（如 user[0-9]{6}），不解释任意生成表达式。未生成合法值时沿用原字段必填与默认值处理。
- 后台记录与日志搜索历史上限从 15 提高到 30，调整按钮多行行高。独立确认页按原因区分跨站和跨 IP 提示，取消按钮在前。

## 适配边界

Java 没有 Go 的 JSVM/goja 运行时，未引入 $inflector 全局对象、Go 依赖及 Svelte 构建工具链。Java 复用通用 OAuth2 用户资料解析器，不增加新的第三方提供商。原有历史差异见 [v0.43.3 报告](PocketBase-v0.43.3-Compatibility.md)。

## 本地验证

- SQLite clean package：374 项，373 通过、1 跳过（Dart），含 16 项后台浏览器测试。JSONL 独立回归（不重复浏览器测试）：358 项，355 通过、3 跳过。
- 前端 Vitest 70 项通过，重建嵌入式 Admin UI。Spotless 检查通过。
- 全量测试后将官方 JS SDK 冒烟用例从 0.29.0 更新至 0.30.0，在 SQLite 和 JSONL 上分别重跑通过。验证跨 IP OAuth2 登录、显示名生成用户名，以及超管修改自身密码后 SDK 清除旧令牌。
- 未验证 MySQL、PostgreSQL、Dart SDK 和 Native Image。本机 Docker 服务不可用，PATH 中未找到 Dart。
