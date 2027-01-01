# PocketBase Java Docs

Baseline tracked: PocketBase v0.44.0

The current Java-adapted compatibility baseline is PocketBase v0.44.0 (Java project v0.8.0).
The v0.44.0 report covers token invalidation signals, OAuth2 confirmation and username generation, and Admin UI updates.
The v0.43.3 compatibility report covers v0.43.2–v0.43.3 file operation hardening, multi-file-field creation, twice-daily `__pbDBOptimize__` with `PRAGMA optimize=0x1fffe`, and superuser realtime hidden-field filtering.
The v0.43.1 compatibility report covers hidden relation expansion, stable log pagination, and log chart axis sizing.
The v0.43.0 compatibility report covers cross-IP OAuth2 confirmation, standalone callback pages, Admin UI search history, and the Java mapping for upstream runtime changes.
The v0.42.3 RPD covers the three patches after v0.42.0, including OAuth2 callback pages and warnings, realtime subscription IP handling, the SQLite cleanup threshold, and JS SDK 0.29.0 verification.
The v0.42.0 RPD compares fixed v0.41.1/v0.42.0 module archives and tracks strict invalid-token handling, JPEG XL original previews, OAuth2 provider ordering, log count/compaction, chart layout, Java-specific exclusions, and actual local validation.
The v0.41.1 RPD tracks the 6 upstream commits between v0.41.0 and v0.41.1, Admin UI footer `Docs` link fix, and v0.5.1 release validation.
The v0.41.0 RPD tracks the upstream host migration, lower default thumbnail pixel limit, SMTP MIME and image-preview fixes, and Java-specific exclusions; validation and delivery progress are recorded there.
The v0.40.6 RPD maps 12 upstream commits/29 changed files to thumbnail source-pixel limits, local storage bucket protection, minor UI fixes, and the v0.4.6 version update; Go-specific updater and dependency changes are documented separately.
The v0.40.5 RPD maps the 19 upstream commits/28 changed files to configurable CORS, async editor completions, stable scrolling, and the v0.4.5 version update, with actual regression results and platform-specific exclusions.
The v0.40.4 RPD records the completed Java-adapted log isolation, bootstrap cleanup, lifecycle, JS SDK 0.28.1, regression matrix, and v0.4.4 release validation.
The v0.40.3 RPD records the completed index WHERE parenthesis parsing, geoDistance clamping, proxy header ASCII fix, self-referenced cascade delete reload, dark-mode primary-button contrast, and v0.4.3 release validation.
The v0.40.2 RPD tracks index validation, editor autocomplete, and filter compatibility alignment.
The v0.40.0 upgrade documents cover the major feature release; the v0.40.1 RPD tracks its two JSON/OAuth2 regression fixes.
The v0.39.9, v0.39.10, and v0.39.11 documents remain available as historical incremental analyses;
their version references describe the upstream release that was compared at that time.

## 文档索引

| 文档 | 说明 |
|---|---|
| [PocketBase-v0.44.0-Compatibility.md](PocketBase-v0.44.0-Compatibility.md) | **当前基线**：令牌失效信号、OAuth2 跨站确认与用户名生成、后台搜索历史。 |
| [PocketBase-v0.43.3-Compatibility.md](PocketBase-v0.43.3-Compatibility.md) | 官方 v0.43.1 → v0.43.3 差异、文件与 ID 安全加固、多文件字段创建、数据库优化 cron 及超管实时隐藏字段过滤。 |
| [PocketBase-v0.43.1-Compatibility.md](PocketBase-v0.43.1-Compatibility.md) | **历史基线**：官方 v0.43.0 → v0.43.1 差异、隐藏关系展开权限、日志分页和图表布局。 |
| [PocketBase-v0.43.0-Compatibility.md](PocketBase-v0.43.0-Compatibility.md) | **历史基线**：官方 v0.42.3 → v0.43.0 差异、跨 IP OAuth2 确认、搜索历史和 Java 适配范围。 |
| [RPD-PocketBase-v0.42.3-Compatibility-Development-Plan.md](RPD-PocketBase-v0.42.3-Compatibility-Development-Plan.md) | **历史基线 RPD**：官方 v0.42.0 → v0.42.3 固定版本差异、OAuth2 与实时订阅、日志阈值、WebM、审查修复和 v0.6.2 验收。 |
| [RPD-PocketBase-v0.42.0-Compatibility-Development-Plan.md](RPD-PocketBase-v0.42.0-Compatibility-Development-Plan.md) | **历史基线 RPD**：官方 v0.41.1 → v0.42.0 固定版本差异、无效 token 401、JXL 原图预览、OAuth2 排序、日志计数/空间回收、任务跟踪和 v0.6.0 验收。 |
| [RPD-PocketBase-v0.41.1-Compatibility-Development-Plan.md](RPD-PocketBase-v0.41.1-Compatibility-Development-Plan.md) | **已完成基线 RPD**：官方 v0.41.0 → v0.41.1 逐提交差异映射、Admin UI 页脚 `Docs` 链接修复、v0.5.1 与本地验收记录。 |
| [RPD-PocketBase-v0.41.0-Compatibility-Development-Plan.md](RPD-PocketBase-v0.41.0-Compatibility-Development-Plan.md) | **已完成基线 RPD**：官方 v0.40.6 → v0.41.0、新主机来源、缩略图默认上限、SMTP/预览修复、v0.5.0 与本轮验收和交付跟踪。 |
| [RPD-PocketBase-v0.40.6-Compatibility-Development-Plan.md](RPD-PocketBase-v0.40.6-Compatibility-Development-Plan.md) | **已完成基线 RPD**：官方 v0.40.5 → v0.40.6 差异、缩略图源像素限制、本地存储路径加固、暗色 UI 与 IP 提示、v0.4.6 和本地验收记录。 |
| [RPD-PocketBase-v0.40.5-Compatibility-Development-Plan.md](RPD-PocketBase-v0.40.5-Compatibility-Development-Plan.md) | **已完成基线 RPD**：官方 v0.40.4 → v0.40.5 差异、Java/React 映射、CORS 配置与通配符安全匹配、异步编辑器补全、布局修复、v0.4.5 及实际验证记录。 |
| [RPD-PocketBase-v0.40.4-Compatibility-Development-Plan.md](RPD-PocketBase-v0.40.4-Compatibility-Development-Plan.md) | **已完成基线 RPD**：官方 v0.40.3 → v0.40.4 的迁移日志死锁、Bootstrap 清理生命周期和 JS SDK 0.28.1 差异分析，以及 Java 日志隔离、资源清理、测试矩阵与 v0.4.4 发布收口。 |
| [RPD-PocketBase-v0.40.3-Compatibility-Development-Plan.md](RPD-PocketBase-v0.40.3-Compatibility-Development-Plan.md) | **当前已完成 RPD**：官方 v0.40.2 → v0.40.3 差异分析、索引 WHERE 括号非贪婪匹配、geoDistance 浮点截断保护、自引用级联删除 UI 强制刷新、代理头修复、完整验收与 v0.4.3 版本升级。 |
| [RPD-PocketBase-v0.40.2-Compatibility-Development-Plan.md](RPD-PocketBase-v0.40.2-Compatibility-Development-Plan.md) | **已完成基线 RPD**：官方 v0.40.1 → v0.40.2 的索引名称校验、编辑器前缀补全与防抖、任务分解、验收门禁与执行追踪。 |
| [RPD-PocketBase-v0.40.1-Compatibility-Development-Plan.md](RPD-PocketBase-v0.40.1-Compatibility-Development-Plan.md) | **历史基线 RPD**：官方 v0.40.0 → v0.40.1 的两项 JSON/OAuth2 回归修复、任务分解、验收门禁和执行追踪。 |
| `PocketBase-v0.39.11-to-v0.40.0-Difference-Analysis.md` | **差异分析**：官方 v0.39.11 → v0.40.0 最终 tag 净差异，以及对应的 Java/React/多存储映射结论。 |
| `PocketBase-v0.40.0-Upgrade-Development-Plan.md` | **升级开发计划**：已完成的 v0.40.0 API、日志截断、DELETE logs、安全头、在线备份一致性及 Admin UI 开发任务。 |
| `UI-Parity-Gap-Analysis-v0.39.11.md` | 历史基线：Admin UI 与官方 v0.39.11 的增量差异、Java 映射结论和验收记录。 |
| `UI-Parity-Gap-Analysis-v0.39.10.md` | 历史增量：v0.39.9 → v0.39.10 的日志页加载差异及 Java 映射结论。 |
| `UI-Parity-Gap-Analysis-v0.39.9.md` | 历史基线：v0.39.9 的逐模块交互差异分析与修复记录。 |
