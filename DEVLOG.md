# 开发日志

## 当前进度总览（截至 2026-12-21）

### 开发进度速览

- **阶段完成度**：第一至第三十三阶段全部完成（33/33），原路线图与多协议开放/本地首次配置增强全部完成，项目具备上线候选条件。
- **自动化验证**：353 项测试全部通过，0 失败、0 错误；覆盖多协议转换与本地向导、核心聊天、调度切换、会话归档、多实例协调、配额、小时 token/成本/延迟分位/区间校准、校准实验计划/复盘、治理快照/归档索引/校验/恢复验证、发布运维脚本与备份演练。
- **发布就绪度**：**代码仓库无阻塞发布的必做开发项**；生产放量前需按 [生产上线检查清单](ops/operations/production-readiness.md) 完成目标环境密钥、数据库/容器、TLS、监控、S3 生命周期和恢复演练。
- **当前待开发**：0 项；后续仅保留目标环境上线动作和基于真实生产流量的非阻塞优化。

| 领域 | 状态 | 当前交付摘要 |
|---|---|---|
| 核心聊天与路由 | 已完成 | OpenAI/Anthropic/Gemini/Ollama/Azure 多协议入口、首次运行向导、用户目录配置与数据、统一认证、自动调度、切换、SSE 与会话 |
| 多实例与运行安全 | 已完成 | 数据库租约锁、共享限流/并发/额度、原子记账、分布式任务租约、优雅停机 |
| 流量与容量模型 | 已完成 | 日级与池/请求类型画像、小时 attempts/tokens/成本、延迟直方图分位、峰值、token/成本预测与经验校准区间 |
| 校准与实验 | 已完成 | 生产阈值校准报告、CANARY A/B、OBSERVATION、定时计划与可配置停止条件、Prometheus 指标、历史对比/HTML 复盘、守卫回滚、漂移保护与人工采纳 |
| 治理与报表 | 已完成 | 十类数据保留/清理、趋势/导出、定时/手动快照、差异/可视化、本地/S3 归档、归档对象索引/校验/恢复验证与生命周期策略预览 |
| 发布与运维 | 已完成 | CI、版本化 JAR、OCI/GHCR 发布、审批部署/回滚、巡检、自愈、Webhook、systemd、备份恢复演练 |
| 路线图开发项 | 全部完成 | 32/32；剩余为生产环境上线检查与演练 |

### 后续工作清单

| 状态 | 工作项 | 说明 |
|---|---|---|
| 已完成 | 全部 32 个开发阶段 | 无剩余计划内开发项 |

> 结论：代码、测试和迁移兼容性检查通过，可作为 Release Candidate 进入目标环境上线检查；生产 Go/No-Go 以 [production-readiness.md](ops/operations/production-readiness.md) 为准。

### 已完成能力

- 统一入口、认证、API Key 鉴权、模型注册与自动路由。
- 文本/视觉能力识别、视觉翻译、优先级/权重/健康分/额度调度。
- 429/403/超时自动切换、冷却、切换审计与上游并发控制。
- SQLite 会话、额度、审计持久化，每日模型刷新与健康探测。
- 非流式与流式 SSE 输出、首字节前切换、流式配额统计。
- 会话冷热归档、归档读取与续聊恢复。
- 跨模型会话上下文续接、完整历史去重、统一消息落库、按模型上下文裁剪和同会话串行保护。
- 多实例状态共享：数据库租约锁、共享会话串行、共享上游并发槽位、共享入口滑动窗口限流、原子额度记账和后台任务单实例执行；提供 PostgreSQL Profile。
- 差异化配额与调度：支持 DEFAULT/TENANT/USER/API_KEY 策略继承、管理员策略接口、API Key 合计日额度与请求窗口、自动路由优先级上限及调度权重乘数。
- 监控告警与多实例看板：补齐 Prometheus Registry 与指标埋点，新增滚动窗口阈值评估、管理员告警接口、Prometheus 告警规则和 12 面板 Grafana Dashboard。
- 归档管理增强：提供管理员分页列表、归档详情、统计、租约安全恢复、dry-run 手动清理和实际清理接口。
- 消息级模型溯源：助手消息记录 `model`（中转实际选用模型）与 `upstream_model`（上游返回模型），覆盖非流式、流式、回退、完整历史重发、归档与恢复链路。
- 认证与配额运维增强：API Key 支持列表、过期校验、吊销/启用、单 Key RPM、用户自助吊销；新增统一管理操作审计与过滤分页查询。
- 调度策略扩展：保留原有 `SchedulerStrategy`，新增上下文感知扩展与可插拔评分规则，支持额度、健康、优先级、上下文贴合度、模型成本和请求类型综合调度。
- 部署与容量治理：新增 Dockerfile/Compose、优雅停机、连接池配置、PostgreSQL/SQLite 备份恢复脚本、容量规划、滚动升级与告警处置 Runbook。
- 管理接口：新增管理员模型禁用/启用、优先级调整/手动降级、手动冷却/清除，以及 API Key 额度调整/当日用量重置接口，并接入管理审计。
- 切换审计增强：切换记录新增调用方、上游状态、错误类型/消息、退避与重试字段；新增分页、多条件过滤和聚合统计接口，普通用户仅可查询本人记录。
- 调度规则运维化：评分规则权重与启停可持久化配置，支持基础/灰度权重和确定性流量分桶，新增管理员规则接口与运行时调度解释接口。
- 发布自动化：新增 CI、语义化标签发布、OCI 镜像版本标签、多架构 GHCR 推送、SBOM/Provenance、审批部署/回滚、自动回退与 PostgreSQL/SQLite 定时备份恢复演练。
- 运维自动化：新增生产健康/版本/指标/告警巡检、安全自愈状态机、通用 Webhook 失败通知、systemd service/timer 模板与备份演练失败告警。
- 真实流量调度与容量优化：新增每日模型流量原子统计、`traffic_performance` 自适应评分规则、管理员容量报告与并发/上下文/规则权重建议。
- 长周期数据治理：统一管理审计、切换审计、模型流量、额度、运维事件、运行指标与归档会话保留策略，支持分批清理、dry-run、多实例任务租约、自动调度和管理员统计报表。
- 生产阈值校准：持久化每日运行指标与巡检/自愈/演练事件，结合容量、治理与当前告警输出带证据、置信度和安全约束的阈值建议。
- 细粒度流量与容量预测：按池与请求类型持久化维度画像，上下文感知评分，并预测未来 requests/tokens/并发风险。
- 治理报表增强：新增周期趋势对比、容量预测嵌入、可扩展至十类的数据保留策略建议与 CSV/JSONL 周期导出，并修正稀疏流量预测正小数取整。
- 自动校准实验框架：支持调度权重小流量 CANARY A/B 与不改配置的 OBSERVATION 观察，分组指标原子记账、守卫自动回滚、规则漂移保护、人工显式采纳和管理审计。
- 小时级流量模型：新增小时+模型+池+请求类型原子统计、连续小时序列、24 小时时间段画像、峰值定位、95% 近似预测区间，并将小时表纳入数据治理。
- 治理报表运维化：定时/手动治理快照、快照差异、内置 SVG HTML 可视化、JSON 下载，以及本地目录/S3 兼容 SigV4 归档；归档失败保留 DB 快照并可重试。
- 校准实验计划与复盘：持久化一次性定时计划、按实验覆盖停止条件与守卫、Prometheus 实验尝试/延迟/转换/计划指标、历史实验对比 JSON 与无 JavaScript 的 HTML/SVG 复盘，保持人工采纳边界。
- 小时级 Token/成本与延迟模型：小时表新增真实 usage tokens、usage 样本、按模型价格估算的 USD 成本与 10 桶延迟直方图；小时容量接口扩展 p50/p90/p95/p99、token/成本预测及 LOO 残差校准区间，兼容旧字段和旧构造器。
- 多协议与本地首次配置：支持 OpenAI Chat/Responses/Legacy/Azure、Anthropic Messages、Gemini v1beta、Ollama API；首次交互向导将 OpenRouter Key、端口、数据目录等写入用户目录配置，自动生成本地客户端令牌，后续启动自动加载并将 SQLite/模型快照/归档存入用户目录数据区。
- 归档对象生命周期治理：新增 `governance_archive_objects` 索引、本地/S3 对象读回校验、SHA-256/大小/JSON 恢复验证、定时批量租约校验、生命周期到期状态与 S3 lifecycle 规则预览；数据库快照清理与外部对象生命周期保持独立。

### 本轮工作范围（多协议开放与本地首次配置增强）

- 完成对外开放与初学使用要求：新增 OpenAI Responses/Legacy/Azure、Anthropic Messages、Gemini v1beta、Ollama 兼容协议入口，统一多格式鉴权与未知展示模型自动路由；新增首次运行向导、用户目录配置自动加载、本地兼容身份、用户目录 SQLite/模型快照/归档存储和跨平台启动脚本。
- 项目已达到可多协议开放、可直接接入 Chatbox/Cherry Studio/Cursor/Cline/Continue/Claude Code/Gemini/Ollama 类客户端、可首次对话配置并在后续自动运行的阶段；最终全量测试 **353 项，0 失败，0 错误**。

### 当前验证状态

- 全量自动化测试：**353 项，0 失败，0 错误，`BUILD SUCCESS`**。
- 已完成真实在线验证：跨模型会话续接、流式输出、多实例协调、差异化策略与配额、监控告警、归档运维、消息溯源、API Key 运维与审计、调度扩展、模型与额度管理接口、切换审计增强、调度规则运维化、真实流量容量优化、长周期数据治理、生产阈值校准、细粒度流量与容量预测、治理趋势与周期导出；发布与运维链路已完成版本化实例、脚本模拟、真实巡检、Compose 配置与备份演练验证；自动校准实验完成隔离 Jar 真实 HTTP 启停、规则恢复、权限和审计回归，小时级流量模型完成隔离 Jar 失败流量写入、画像/区间预测、十类治理与导出回归，治理报表运维化完成隔离 Jar 定时快照、HTML 可视化、下载、差异、归档落盘与审计回归；校准实验计划与复盘完成隔离 Jar 真实 OpenRouter 刷新、计划到期自动启动、真实聊天尝试计数、历史对比、HTML/SVG 复盘与 Prometheus 指标回归；小时级 Token/成本模型完成隔离 Jar 非流式与流式真实 usage 归集、延迟分位、token/成本预测与校准字段回归；归档对象生命周期完成隔离 Jar 快照本地归档、索引落库、定时校验/恢复解析、手动 restore 与生命周期策略回归；多协议增强完成隔离 Jar 的 OpenAI Responses、Anthropic、Gemini、Ollama、Azure 真实 HTTP 转换与首次向导重启加载回归。
- 当前定位：**具备 OpenAI/Anthropic/Gemini/Ollama/Azure 多协议兼容、本地用户目录首次向导与自动配置、治理定时快照/可视化/本地与 S3 归档对象索引/校验/恢复验证/生命周期策略、小时级 token/成本/延迟分位画像与校准置信区间预测、细粒度流量画像、容量预测、治理趋势与安全导出、自动校准实验计划/停止条件/历史对比/复盘与自动回滚、自适应调度、容量报告、生产阈值校准、长周期数据治理、标签发布、审批部署/回滚、自动回退、生产巡检、安全自愈、失败通知、容器化、备份恢复、容量治理、模型与额度管理、差异化配额、可插拔调度评分、规则灰度运维、运行时解释、可观测告警、归档运维、消息级溯源、API Key 运维、切换审计与统计的可用版本**；默认 SQLite 面向单实例，多实例使用 PostgreSQL Profile。

### 后续工作优先级

1. **无剩余计划内开发项**——请执行 [生产上线检查清单](ops/operations/production-readiness.md)，完成目标环境部署、备份恢复演练与监控/生命周期落地。

### 已知边界

- 默认 SQLite 面向单实例部署；多实例必须连接共享 PostgreSQL，并使用 `postgres` Profile。首次使用全新 PostgreSQL 库时建议先启动一个实例完成 Hibernate 建表，再扩容。
- 每个实例的 Micrometer/Prometheus 指标需由抓取端按实例标签聚合；会话、额度、冷却、审计、限流和并发名额已共享。
- 策略在每个实例使用 15 秒本地缓存；某实例更新策略后本机立即失效，其他实例最多 15 秒后生效，可用 `relay.policy.cache-seconds` 调整。
- 调度规则覆写同样使用每实例 15 秒本地缓存，可用 `relay.scheduling.rule-cache-seconds` 调整；灰度分桶以 API Key、模型池和请求类型为稳定键，同一键在多实例得到相同结果。
- 应用内 `AlertEvaluator` 按实例统计本地指标并用滚动窗口评估；生产多实例告警以 Prometheus/Alertmanager 聚合规则为准。
- 手动清理仅操作 `archived_sessions` 归档表，必须提供 `archivedBefore` 或 `expiredBefore`；活跃会话过期清理仍由定时维护任务负责。
- 单 Key RPM 为 0 表示不启用该维度限制；过期 Key 在认证阶段返回 401，`last_used_at` 不更新。管理审计当前记录写操作，不记录只读查询，也不包含原始 Key/token。
- 模型成本字段来自 OpenRouter `pricing.prompt/completion`（USD/token）；免费模型通常为 0。评分规则实现仍由代码/Bean 组合，运维接口可运行时配置内置规则的启停、基础权重、灰度权重和灰度比例，但不支持在线替换或新增规则实现。
- 运行时解释接口按提供的 API Key、token 估算、`tools`、`streaming`、`max_tokens` 和请求优先级/权重复算调度；未传 `apiKeyId` 时使用 `preview` 预览身份，不读取真实用量或策略。灰度比例表示稳定灰度键的分桶覆盖比例，不是逐请求独立随机抽样。
- 请求类型目前区分 `TOOL_CALL`、`STREAMING`、`STANDARD`；工具请求会对不支持 `tools` 的模型加惩罚，流式/标准请求主要结合上下文与成本规则综合评分。
- Docker 镜像实际构建需要可用 Docker daemon；PostgreSQL 备份/恢复脚本需要 `pg_dump`/`pg_restore`/`psql` 或容器化 PostgreSQL 客户端，首次上线前应做真实恢复演练。
- 发布/部署/回滚 GitHub Actions 需要仓库 Environments 审批、部署 SSH/路径 Secrets、目标主机 Docker 权限与 GHCR 登录；本机无 Docker daemon 和远端部署主机时，仅验证 Compose 配置、脚本模拟、备份演练和版本化 JAR 实例。
- 发布脚本面向单主机 Docker Compose 服务，自动回退仅切换应用镜像；数据库不兼容升级仍必须先备份并按恢复流程处理。多实例集群需外部编排器或逐节点执行发布。
- 安全自愈只处理基础健康失败后的受控重启，不自动调整上游并发、限流、模型优先级或冷却参数；默认 `HEAL_ENABLE=no`，重复重启达到时间窗上限后升级告警。systemd 模板需在目标 Linux 主机安装并人工验证，当前 Windows 开发环境不执行真实 systemd 调度。
- 通用 Webhook 未配置时安全跳过通知；接收端可用性由生产监控体系保证，通知不会掩盖原任务退出码。
- 流量统计按自然日+模型聚合，流式延迟仅记录首字节时间（TTFB）；`traffic_performance` 无样本为中性 0.5，样本不足时向中性平滑。容量报告的理论 RPM 不含上游模型 RPM、入口限流和宿主机资源上限，建议不会自动应用。
- 数据治理仅清理超过保留期且早于截断时间的数据，`0` 表示永久保留；活跃会话仍由会话保留任务管理，治理只清理归档会话。实际清理不可恢复且受最大批次数限制，启用前应备份并先 dry-run。
- 阈值校准基于按日聚合运行指标和自报运维事件，不保存单请求序列/无法计算p95；当前实例告警状态不代表多实例全局状态。校准只给建议且偏保守：样本不足不调整、观测压力高于阈值时禁止放宽、低比率单次最多收紧50%，所有配置需人工应用。
- 细粒度流量仅区分模型池与 TOOL_CALL/STREAMING/STANDARD；容量预测基于每日回归与日均平滑，缺失日期按0，无法预测日内峰值；预测并发只是趋势参考且不自动应用。维度/全局表分别原子更新，极端写入故障可能只成功一侧。
- 治理趋势按实例本地自然日聚合，上一周期为0时增长率为0（当前也为0）或1；保留建议只读，缩减前需备份并先执行 dry-run；导出仅允许十类白名单数据集与列、最多100000行，CSV 对公式前缀做防护，JSONL 保留原始字段且导出内容可能含敏感业务信息。
- 自动校准实验仅调度规则权重支持 CANARY 在线应用，其他参数仅支持 OBSERVATION 或人工重启；全局同时一个实验，稳定分桶非逐请求随机抽样，守卫按默认60秒评估周期生效，激活告警为实例级；指标按上游尝试统计，采用TTFB语义，不自动推广候选值，实验/指标/计划表暂未纳入十类治理自动清理。
- 实验计划为一次性 `scheduledAt` 调度，不支持 cron 循环；到期遇到运行中实验保持 `PENDING` 等待，其他启动失败进入 `FAILED` 不自动重试。`stopOnActiveAlert=false` 仅关闭实例级应用告警守卫；Prometheus `experiment` 标签随历史增长需控制保留与卡片基数；历史对比不提供显著性检验，可视化只读且不改变规则。
- 小时统计按实例本地小时分桶；当前未完成小时计入序列/总量/实际峰值但不进入跨天时间段画像，单日窗口无法构建跨天画像；小时预测覆盖 attempts/tokens/成本，tokens/成本依赖上游 usage，缺失 usage 的请求只计 attempts/延迟；成本按记录时模型价格估算且不回溯历史。
- 小时延迟分位由固定直方图桶近似，旧数据无桶计数时分位显示 0；流式延迟仍为 TTFB。区间校准仅在活动小时残差样本充足时保守扩宽，样本不足回退 1.96，不构成严格覆盖率或 SLA 保证；小时表默认保留30天。
- 治理快照仅含聚合数据但可能包含模型ID和运维结构，数据库与归档文件需按内部数据保护；`governance_snapshot` 清理不删除本地/S3已归档对象，也不删除归档对象索引；外部生命周期由桶策略/本地运维独立执行。
- 本地用户目录配置文件包含 OpenRouter Key 与本地客户端令牌，需按用户隐私数据保护；除 OpenAI 原生 Chat 外，其余兼容流式采用完整响应后合成事件，首字延迟等同完整响应时间；Ollama 匿名仅限回环直连，反代场景应关闭或确保转发头可信。
- 归档对象索引记录对象 SHA-256、大小、校验/恢复状态与生命周期到期时间；S3 lifecycle 接口只生成规则预览，不调用对象存储修改桶策略。本地校验要求对象仍在当前 `local-directory` 内，恢复验证只校验载荷可解析，不自动写回历史数据库。
- 模型禁用会同时阻止自动路由与显式模型调用；手动冷却仅影响自动路由/回退候选，显式指定模型仍可调用（除非同时禁用）。模型优先级修改影响调度与回退顺序。
- 策略中的优先级上限仅约束自动路由及其回退候选，不阻止显式指定模型；请求自带的 `priority` 只能进一步收窄，不能突破策略上限。
- 日额度和请求窗口在入口调度时按 API Key 跨模型合计检查；已并发进入的在途请求可能产生有限超额，单模型账本写入本身保持原子。
- 新产生的助手消息记录 `model` 与 `upstream_model`；历史旧消息缺少该字段时保持为空，读取兼容。
- 切换审计按成功切换请求记录切换前后模型、分类原因、上游原始 HTTP 状态、错误类型/消息、累计退避与重试次数以及调用方用户/API Key；旧记录新增字段为 `null` 或 `0`。普通用户查询仅返回本人记录，管理员可查看全部；旧 `/v1/switches` 仍返回最近 1000 条列表。
- 自动路由流式在首字节前全部候选失败时，HTTP 已进入流式响应，以 SSE error 事件返回。

---

## 2026-12-21：多协议开放与本地首次配置

### 一、阶段判断

- 生产上线检查完成后，项目需要面向更多主流产品开放，并降低初次使用门槛。
- 原有仅提供 OpenAI Chat Completions；Chatbox/Cherry Studio/Cursor/Cline/Continue 等客户端、Claude Code/Anthropic SDK、Gemini 风格客户端、Ollama 客户端及 Azure 兼容客户端需要不同协议与鉴权方式。
- 初次使用者需要手工设置环境变量和工作目录，缺少对话式配置、用户目录自动加载与本地数据隔离；本轮按“多协议兼容 + 首次向导 + 用户目录存储”完成增强。

### 二、已实现能力

- 新增 `bootstrap`：
  - `LocalConfigStore` 使用 `~/.openrouter-relay/config.properties` 保存配置，默认数据目录 `~/.openrouter-relay/data`；配置文件采用 Unicode 转义、原子写入，POSIX 权限 0600。
  - `SetupWizard` 通过对话收集 OpenRouter Key（隐藏输入）、监听端口、监听地址、管理员用户名、本地数据目录和本机 Ollama 选项，自动生成 `ork_...` 本地客户端令牌并打印协议入口。
  - `LocalBootstrap` 支持首次交互向导、`--setup`、`--setup-only`、`--config=`、`--no-setup`；后续启动通过 `spring.config.additional-location` 自动读取配置。
  - `CompatibilityIdentityBootstrap` 将本地令牌映射为普通 USER API Key；`LocalStartupReporter` 输出入口但不回显令牌。
- 新增跨平台启动脚本 `ops/launchers/openrouter-relay.ps1/.cmd/.sh`，首次无配置时自动进入向导。
- 协议兼容层：
  - OpenAI Chat Completions 保留原生 SSE 与首字节前切换；新增 OpenAI Responses `/v1/responses`、Legacy `/v1/completions` 和 Azure `/openai/deployments/{deployment}/chat/completions|responses|completions`。
  - Anthropic Messages `/v1/messages` 支持 system、文本、图片、tool_use/tool_result、工具声明与事件流。
  - Gemini `/v1beta/models`、`generateContent`、`streamGenerateContent` 支持 systemInstruction、generationConfig、functionDeclarations、inlineData。
  - Ollama `/api/tags|version|ps|show|chat|generate` 支持 images/options/tool_calls 与 NDJSON 流。
  - 未知展示模型名默认映射自动路由，客户端可直接填写 `gpt-*`/`claude-*`/`gemini-*` 等名称。
- 鉴权统一兼容 `Authorization: Bearer`、`x-api-key`、`api-key`、`x-goog-api-key`、`?key=`；本机直连回环 Ollama 可在本地令牌存在时免密钥，检测 `X-Forwarded-For`/`Forwarded` 避免反代外部客户端误用匿名。
- 新增 `relay.storage.data-directory`，模型快照、向导 SQLite、治理归档默认写入用户目录数据区；环境变量仍可覆盖配置。
- 兼容流式边界：OpenAI Chat 为原生流式；Responses/Anthropic/Gemini/Legacy/Ollama 兼容流为完整响应后按目标协议合成，首字延迟等同完整响应时间。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **353 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：本地配置读写/Unicode 路径、向导首次收集与重配保留、鉴权头归一化、本机 Ollama 匿名及转发表防绕过、本地兼容 Key 幂等创建、协议桥模型解析、OpenAI Responses/Legacy/Azure、Anthropic、Gemini、Ollama 请求/响应/流式事件、Spring 随机端口多协议集成。
- 原有 329 项测试全部继续通过，旧 OpenAI 接口与所有历史构造器保持兼容。

### 四、隔离 Jar HTTP 与首次向导回归

- 使用模拟 OpenRouter 上游启动隔离 Jar：OpenAI Responses、Anthropic Messages、Gemini generateContent、Ollama chat、Azure 兼容聊天全部返回 `mock-upstream-ok`；OpenAI 原生 Chat 流式 SSE 返回增量并包含 `[DONE]`。
- 使用中文用户目录执行 `--setup-only`：向导生成 Unicode 转义配置与 `ork_` 本地令牌；后续不带参数重启自动加载保存端口和数据目录并创建 SQLite。
- 重启后 `/api/tags` 本机回环匿名返回 200；`/v1beta/models` 无 Key 返回 401，携带 `x-goog-api-key` 本地令牌返回 200。
- 临时服务、模拟上游、数据库、脚本和用户目录均已清理。

### 五、后续方向

- 当前无剩余计划内开发项；上线前按 [生产上线检查清单](ops/operations/production-readiness.md) 完成目标环境密钥、数据库/容器、TLS、监控和归档生命周期落地。
- 非阻塞优化可基于真实客户端流量继续完善目标协议的原生逐 token 流式转换。

---

## 2026-12-21：归档对象生命周期治理（最终阶段）

### 一、阶段判断

- 上一轮小时级 Token 与成本模型完成后全量测试为 316 项全绿，开发日志仅剩最后一项“归档对象生命周期治理”。
- 现有快照归档只记录当前归档状态和载荷哈希，缺少外部对象索引、读回校验、周期性恢复验证、失败告警及生命周期到期跟踪；数据库快照清理又可能造成外部对象失联。
- 本轮补齐“归档成功自动入索引 → 本地/S3 读回与 SHA-256/大小校验 → JSON 恢复解析 → 定时批量验证与运维事件 → 生命周期到期/规则预览”的闭环。

### 二、已实现能力

- 新增 `governance_archive_objects` 与 `GovernanceArchiveObjectService`：索引 snapshot、target、location/objectKey/bucket、SHA-256、大小、校验/恢复状态与次数、生命周期策略/保留天数/到期时间。
- `GovernanceSnapshotArchiveResult` 增加对象键、桶、SHA-256、大小；`GovernanceSnapshotService` 在成功归档后自动登记索引，同一对象重试复用，校验和变化时重置校验状态。
- `GovernanceSnapshotArchiveService` 支持本地读回和 SigV4 GET：本地读取校验目标仍在 `local-directory` 内；S3 404 标记缺失，非 2xx 标记失败，凭据不进入响应/日志。
- 新增管理员接口 `/v1/admin/governance/archive-objects`：列表/过滤、统计、生命周期策略预览、详情、单对象校验、恢复验证和批量校验；写操作写入管理审计。
- 校验语义：`verify` 比较对象大小与 SHA-256，状态区分 `UNVERIFIED/VERIFIED/MISSING/CORRUPTED/FAILED`；`restore-verify` 再解析 JSON 并确认 `governanceReport/trendReport/hourlyCapacity` 结构，成功更新 `restoreStatus=VERIFIED`。
- 生命周期联动：归档时按 `lifecycle-retention-days` 计算到期时间，派生 `ACTIVE/EXPIRED/FOREVER`；`lifecycle-policy` 输出与 S3 bucket/prefix、规则 ID、保留天数一致的规则预览。应用不自动删除外部对象，也不修改桶 lifecycle。
- 数据分层：`governance_snapshot` 数据库清理只删除数据库快照；归档对象索引独立保留以跟踪外部对象；外部对象生命周期由桶策略或本地运维独立执行，避免互相误删。
- 新增 `GovernanceArchiveVerificationScheduler`：默认每日执行，任务租约 `governance-archive-verification` 保证多实例单实例校验；批量优先未验证对象，再按最近校验时间轮转；批量结果写审计，失败/损坏/缺失/恢复失败写 `governance_archive_verification_failed` 运维事件。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **329 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：归档结果对象键/校验和/大小、本地与 S3 GET 读回、404/路径越界、索引登记与重试去重、校验和变化重置、SHA/大小损坏/缺失/恢复解析、生命周期过滤/统计/S3 规则预览、批量优先级/自动恢复、调度器租约/审计/事件、管理员权限与审计、真实 JPA/SQLite 本地归档恢复链路。
- 原有 316 项测试全部继续通过，已有归档构造器与接口保持兼容。

### 四、隔离 Jar HTTP 与迁移回归

- 使用隔离临时目录、随机端口和本地归档模式启动最新 Jar；手动创建治理快照后归档状态为 `ARCHIVED/LOCAL`，索引记录 1 个对象，SHA-256 与磁盘文件一致，大小 81153 字节。
- 定时校验任务在无人工干预下将对象更新为 `verificationStatus=VERIFIED`、`restoreStatus=VERIFIED`；手动 `restore-verify` 返回恢复解析通过，统计接口返回 verified=1、failed=0，生命周期策略返回 `local-retain-30d` 与 active=1。
- 使用旧 `data/relay.db` 副本启动新 Jar，Hibernate 自动新增 `governance_archive_objects`、计划表、小时 token/成本/直方图列和实验停止条件列；原有 4 个用户数据保留，`/healthz` 与 `/actuator/health` 正常。
- Compose 配置通过 `docker compose config`；本机 Docker daemon 未运行，真实镜像 build/push 需由 CI 或启动 Docker 后完成；临时服务、数据库、脚本和归档文件已清理。

### 五、上线判定

- 代码与自动化验收：**通过，具备上线候选条件**。
- 生产 Go-Live：按 [生产上线检查清单](ops/operations/production-readiness.md) 完成目标环境密钥、PostgreSQL 备份/迁移、归档 S3/本地目录与生命周期、TLS/管理面隔离、监控告警、容器镜像发布和恢复演练后再放量。
- 当前无剩余计划内开发项。

---

## 2026-12-21：小时级 Token 与成本模型

### 一、阶段判断

- 上一轮校准实验计划与复盘完成后全量测试为 304 项全绿，开发日志下一优先级为“小时级 Token 与成本模型”。
- 现有 `model_traffic_hourly` 仅记录 attempts、失败分类与累计/最大延迟，无法回答小时 token、估算成本、延迟分位以及 token/成本未来需求；旧预测区间只有固定正态近似，缺少经验校准。
- 本轮补齐“真实 usage 归集 → 小时 token/成本/直方图存储 → 分位与预测 → 残差校准区间 → 治理导出/快照展示”的闭环，并保持旧容量接口和构造器兼容。

### 二、已实现能力

- `model_traffic_hourly` 新增可空列：`prompt_tokens`、`completion_tokens`、`total_tokens`、`usage_samples`、`total_cost_usd`，以及 10 个延迟直方图桶（`<=100/250/500/1000/2000/5000/10000/30000/60000ms`、`>60000ms`）；Hibernate `update` 可平滑升级旧 SQLite/PostgreSQL 表。
- 新增 `HourlyLatencyHistogram` 与 `ModelUsageCostCalculator`：固定桶近似 p50/p90/p95/p99；按模型 `inputCost/outputCost` 和 prompt/completion tokens 估算 USD 成本，统一处理缺失、负值和非法价格。
- 非流式：`TrafficRecordingProviderAdapter` 在响应含 usage 时通过 `recordAttemptWithUsage` 将 attempts、延迟桶、tokens、成本写入同一条小时原子更新；无 usage 时继续走原 `recordAttempt`。
- 流式：`StreamModelSwitchOrchestrator` 对最终 usage 回调做去重，`ChatController` 按 listener 创建时的小时起点调用 `recordUsage` 补记 tokens/成本，不重复增加 attempts；最终 usage 跨小时仍归属首字节 attempt 所属小时。
- `ModelTrafficStatsService` 的 JDBC 原子更新、仓库回退和聚合查询支持 tokens/usage/cost 及直方图桶；自然键并发插入冲突后二次更新，单表失败仍为旁路不影响聊天。
- `CapacityHourlyReport/Service/Response` 保留旧字段和旧构造器，新增：
  - 顶层/逐小时/24 小时画像的 prompt/completion/total tokens、usage 样本、token 覆盖率、总/均成本与 p50/p90/p95/p99；
  - 预测中的 tokens/成本点值与上下界、`intervalMultiplier`、`intervalMethod`；
  - `intervalCalibrations` 输出 attempts/tokens/cost 的 LOO 残差样本、默认/校准 z、是否扩宽和原因。
- 区间校准：仅使用有非零历史的活动小时组，按 `hourOfDay` 计算 leave-one-out 标准化残差；残差数达到 `hourly-forecast-calibration-min-samples`（默认 12）时取 95% 分位并与 1.96 取大值，受 `hourly-forecast-max-z`（默认 6.0）限制；样本不足则保守回退 1.96。attempts/tokens 保留泊松方差下限，成本使用样本方差。
- `traffic_hourly` 治理导出白名单加入 token、usage、成本和直方图列；治理快照 HTML 增加小时 tokens、成本、P95 延迟与 token/成本预测区间展示。
- 更新 [容量预测与小时级流量画像](ops/operations/capacity-forecasting.md)、数据治理、README 与开发文档。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **316 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：直方图分桶与分位、成本计算、小时 tokens/cost/usage 原子记录与流式补记、非流式 usage、流式重复 usage 去重、24 小时 token/成本/延迟画像、过离散活动历史校准扩宽、残差不足回退 1.96、DTO 新字段映射、真实 SQLite/JPA 落库与 `traffic_hourly` JSONL 导出。
- 原有 304 项测试全部继续通过，旧构造器和旧响应字段保持兼容。

### 四、隔离 Jar HTTP 回归

- 在隔离临时目录启动最新 Jar，使用独立 SQLite、随机端口和进程环境注入 OpenRouter Key；密钥未写入项目配置、数据库或日志，验证后已清理临时目录。
- 真实刷新启用 10 个免费模型；非流式自动路由请求成功，小时接口记录 attempts=1、totalTokens=32（prompt 16 / completion 16）、usageSamples=1。
- 随后流式自动路由请求返回 HTTP 200 且 SSE 含 `[DONE]`，执行完成后小时总计 attempts=2、totalTokens=66、usageSamples=2，证明流式最终 usage 已补记且未重复增加 attempt。
- 小时接口同时返回成本字段、p50/p95、3 项 `intervalCalibrations`、未来 tokens/成本字段与区间方法；免费模型估算成本为 0。
- 临时服务、SQLite、验证脚本和 Jar 副本均已清理。

### 五、后续方向

1. **归档对象生命周期治理**：增加本地/S3 归档索引、校验和、定期恢复验证与对象存储生命周期策略联动。

---

## 2026-12-21：校准实验计划与复盘

### 一、阶段判断

- 上一轮治理报表运维化完成后全量测试为 278 项全绿，开发日志下一优先级为“校准实验计划与复盘”。
- 现有实验只能立即启动，缺少持久化定时计划、按实验覆盖的停止条件、Prometheus 指标、历史实验对比和可视化复盘；运维无法在事后比较多次候选验证结果。
- 本轮补齐“定时计划 → 可配置停止条件 → 指标观测 → 历史对比 → HTML/SVG 复盘”的闭环，保持全局单实验、CANARY/OBSERVATION 和人工显式 `promote` 边界。

### 二、已实现能力

- 新增 `calibration_experiment_plans` 与 `CalibrationExperimentPlanService`：持久化模式、参数、候选值、灰度比例、时长、最小样本、停止条件、守卫覆盖值、`scheduledAt`、状态、关联实验 ID 和最近错误。
- 新增管理员计划接口：列表、创建、详情、更新、删除、取消与提前手动运行；`PUT` 仅允许待运行计划，运行中或已产生实验结果的计划受保护。
- `CalibrationExperimentScheduler` 复用 `calibration-experiment-evaluation` 分布式租约：先评估当前实验并同步计划终态，再扫描到期 `PENDING` 计划；已有运行中实验时计划保持 `PENDING` 下轮重试，其他启动失败写入 `FAILED` 与 `lastError`。
- 实验和计划支持按次停止条件：`stopWhenMinSamplesReached` 达标提前结束、`stopOnActiveAlert` 控制应用内告警回滚、五个可覆盖守卫阈值（失败率相对增幅、429 率相对增幅、失败率绝对值、429 率绝对值、延迟比）；报告与守卫共用同一快照。
- 新增 `CalibrationExperimentReviewService` 与管理员对比接口：输出双方状态/结论、三组 `attempts/successes/failures/rateLimited/rate/successRate/failureRate/rateLimitRate/averageLatency` 差值，以及 CANARY 的 `TREATMENT - CONTROL` 成功率、失败率、429 率差值和延迟比；不同模式/参数标记 `comparable=false`。
- 新增 `CalibrationExperimentVisualizer` 与单实验/双实验复盘接口：输出无 JavaScript、无外部资源的 HTML + 内联 SVG，包含指标表、成功率/失败率/429率图、延迟图、停止条件/守卫判定、历史差异和 CANARY 处置效果；全部动态文本 HTML 转义并设置严格 CSP。
- `RelayMetrics`、`CalibrationExperimentObservationService` 和 `CalibrationExperimentService` 接入 Prometheus：`relay_calibration_experiment_running`、`attempts{experiment,variant,result}`、`rate_limited`、`attempt.latency`、`transitions{experiment,mode,status,outcome,action}`、`plan.events{action,status}`。
- 新增 `max-plan-lead-days`、`default-stop-on-active-alert`、`default-stop-when-min-samples-reached` 配置，以及计划创建/更新/取消/删除/手动运行/自动启动成功与失败管理审计。
- 更新 [自动校准实验框架](ops/operations/calibration-experiments.md)、监控指标文档、README 与开发文档。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **304 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：计划创建/校验/更新/取消/删除、到期启动、运行中冲突延迟、启动失败落态、关联实验终态同步、管理员权限与审计、真实 JPA/SQLite 计划生命周期。
- 新增覆盖：最小样本提前结束、按实验守卫覆盖、告警关闭开关、无效阈值校验、指标启动/转换/尝试/限流/延迟/计划事件、历史对比差值、单/双实验 HTML 转义与 SVG、CSP 与管理员权限。
- 原有 278 项测试全部继续通过。

### 四、隔离 Jar HTTP 回归

- 在隔离临时目录启动最新 Jar，使用独立 SQLite、随机端口和进程环境注入 OpenRouter Key；密钥未写入项目配置、数据库或日志，验证后已清理临时目录。
- 真实模型刷新启用 10 个免费模型；创建 OBSERVATION 定时计划后调度器自动在 `scheduledAt` 后启动，计划与实验均为 `RUNNING`。
- 连续发起 5 次真实自动路由聊天，实验记录 5 次 OBSERVATION 上游尝试；达到最小样本后计划自动完成，计划状态 `COMPLETED`，实验为 `COMPLETED/observation_completed`。
- 再启动第二个 OBSERVATION 实验并执行 1 次真实聊天后人工停止，历史对比返回 `comparable=true`、观察组 attempts 差值 `-4`。
- 双实验可视化与单实验可视化均返回 HTTP 200、HTML 内容包含内联 `<svg>`；对比页包含历史对比标题。
- `/actuator/prometheus` 同时包含运行 Gauge、尝试、转换和计划事件四类实验指标。
- 临时服务、SQLite、验证脚本与 Jar 副本均已清理。

### 五、后续方向

1. **小时级 Token 与成本模型**：增加小时级 token/成本归集、延迟分位画像与预测区间校准。
2. **归档对象生命周期治理**：增加归档索引、校验和、定期恢复验证与对象存储生命周期策略联动。

---

## 2026-12-21：治理报表运维化

### 一、阶段判断

- 上一轮小时级流量模型完成后全量测试为 263 项全绿，开发日志下一优先级为治理报表运维化。
- 现有治理趋势与导出能力为实时查询，缺少周期快照留存、历史对比、可视化查看和对象存储归档；运维需要在事后复盘和审计时保留当时一致的治理视图。
- 本轮补齐“定时/手动快照 → 历史/差异/HTML 可视化/下载 → 本地或 S3 归档 → 失败重试与事件上报”的闭环，并将快照表纳入第十类治理数据。

### 二、已实现能力

- 新增 `governance_report_snapshots`：保存 ID、生成时间、触发类型、窗口配置、数据集摘要、归档状态/目标/位置/错误、SHA-256、载荷大小和完整 JSON。
- 新增 `GovernanceSnapshotPayload`：组合 `GovernanceReport`、`GovernanceTrendReport` 与 `CapacityHourlyReport`，形成十类治理、日趋势、小时画像与容量预测的一致快照。
- 新增管理员接口：
  - `GET/POST /v1/admin/governance/snapshots`；
  - 详情、`diff`、`visualize`、`download`、`POST /{id}/archive`。
- 新增 `GovernanceSnapshotVisualizer`：生成无 JavaScript、无外部资源的 HTML + 内联 SVG 报告，包含摘要卡片、数据集/保留建议、日/小时柱状图、环比表、时间段画像、预测区间、模型 Top 10 与归档信息；动态内容统一 HTML 转义并设置严格 CSP。
- 新增 `GovernanceSnapshotScheduler`：默认每日创建 `SCHEDULED` 快照，任务租约 `governance-report-snapshot` 保证多实例单执行；成功后写 `governance.snapshot.auto_create` 审计，归档失败记录 `degraded` 运维事件。
- 新增 `GovernanceSnapshotArchiveService`：
  - `mode=none` 仅落库；
  - `mode=local` 写入本地目录并校验路径边界；
  - `mode=s3` 使用 OkHttp PUT + AWS Signature Version 4 上传 S3 兼容对象，支持路径/虚拟主机风格、region、prefix、超时与可选 session token；
  - 归档失败不回滚 DB 快照，状态 `FAILED` 并可重试，凭据不写入结果、审计或日志。
- 数据治理扩展为十类：`governance_snapshot` 默认保留 180 天；快照导出白名单只包含元数据，排除 `payload_json`。
- 新增 `snapshot.*`、`archive.*` 配置，新增 [治理报表快照、可视化与归档](ops/operations/governance-snapshots.md) 文档。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **278 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：快照序列化/哈希/摘要/载荷解析、列表限制、快照差异、本地归档、S3 SigV4 PUT（loopback HTTP 服务）、归档失败与重试、HTML/SVG 转义、手工/自动审计、归档失败事件、管理员权限、十类治理清理与导出、真实 JPA/SQLite 快照生成。
- 原有日/小时预测、校准实验、会话、流式、并发、策略、治理、发布与运维测试继续通过。

### 四、隔离 Jar HTTP 回归

- 隔离临时目录启动最新 Jar，启用本地归档与 1 秒初始延迟，定时任务自动生成 `SCHEDULED` 快照。
- 快照状态 `ARCHIVED/LOCAL`，详情载荷包含 10 类治理数据集、14 天趋势、24 小时预测；载荷哈希 64 位。
- HTML 可视化返回 HTTP 200、`text/html;charset=UTF-8` 且包含 `<svg`；JSON 下载返回完整 `governanceReport` 与 `hourlyCapacity`。
- 手动快照返回 `MANUAL/ARCHIVED`，差异接口返回 10 类数据集；`governance.snapshot.auto_create` 审计 1 条；归档目录生成 2 个 JSON 文件；普通用户访问返回 403。
- 临时服务、SQLite、归档目录、用户和脚本均已清理，未写入外部密钥。

### 五、后续方向

1. **校准实验计划与复盘**：增加定时计划实验、Prometheus 指标、历史对比与可视化复盘。
2. **小时级 Token 与成本模型**：增加 token/成本归集、延迟分位画像与预测区间校准。
3. **归档对象生命周期治理**：增加归档索引、校验和恢复验证与生命周期策略联动。

---

## 2026-12-20：小时级流量模型

### 一、阶段判断

- 上一轮自动校准实验完成后全量测试为 256 项全绿，开发日志下一优先级为小时级流量模型。
- 现有 `model_traffic_daily` 和 `model_traffic_breakdown_daily` 只能提供日级汇总，无法定位日内峰值、构建小时时间段画像或给出未来小时置信区间；日级预测也明确不能预测日内瞬时压力。
- 本轮新增独立小时维度存储和只读小时容量接口，同时将小时表纳入数据治理，保持日级预测接口与旧表兼容。

### 二、已实现能力

- 新增 `model_traffic_hourly`：唯一键为 `model_id + pool + request_type + hour_start`，保存 attempts/successes/failures/429/区域限制/超时、累计/最大延迟和更新时间。
- `ModelTrafficStatsService` 在原有日汇总、池/请求类型日维度之外同步原子写入小时维度，保留旧构造函数；新增按小时聚合查询并将同小时不同模型/请求类型合并。
- 新增 `GET /v1/admin/capacity/hourly?days=7&horizonHours=24`：
  - `days` 范围 1–30，默认 7；`horizonHours` 范围 1–168，默认 24；
  - 返回连续小时序列、observedHours、总量/成功率/失败率/429率/平均延迟；
  - 返回实际峰值小时与峰值 attempts，以及 24 小时时间段画像（样本数、平均 attempts、样本标准差、成功率、429率、平均延迟）；
  - 未来小时按同一 `hourOfDay` 历史均值预测，方差下限取样本方差与泊松均值较大值，输出 `mean ± 1.96 * sqrt(variance * (1 + 1/n))` 的 95% 近似区间；
  - 当前未完成小时不进入跨天画像；单日历史提示无法构建跨天画像；小时 tokens 不在预测范围。
- 新增 4 项小时容量配置：`hourly-history-default-days`、`hourly-history-max-days`、`hourly-forecast-default-horizon-hours`、`hourly-forecast-max-horizon-hours`。
- 数据治理扩展到九类：新增 `traffic_hourly` 数据集，默认保留 30 天，支持报表、dry-run、分批清理、趋势保留建议及 CSV/JSONL 导出白名单。
- 更新容量预测、数据治理、治理趋势/导出、运维入口、README 与开发文档。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **263 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：小时维度原子记录与跨维度聚合、连续小时补零、24 小时画像与峰值、同小时均值/方差 95% 区间、单日/无数据/参数边界、控制器权限、九类治理清理与真实 SQLite/JPA 小时写入及导出。
- 原有日级预测、校准实验、会话、流式、并发、策略、治理、发布与运维测试继续通过。

### 四、隔离 Jar HTTP 回归

- 隔离临时目录启动最新 Jar，将上游指向本机不可达端口并执行 2 次显式模型聊天，应用通过真实适配器记录 2 次失败的小时尝试。
- `GET /v1/admin/capacity/hourly?days=1&horizonHours=3` 返回 1 个小时序列、24 小时画像、3 小时预测，预测区间满足 `lower <= projected <= upper`。
- `GET /v1/admin/governance/report` 返回 9 类数据集且 `traffic_hourly` 有记录；`traffic_hourly` JSONL 导出返回 HTTP 200 且 1 行。
- 普通用户访问小时接口返回 403；临时服务、SQLite、用户和脚本均已清理，未写入外部密钥。

### 五、后续方向

1. **治理报表运维化**：增加定时快照、报表可视化与对象存储归档联动。
2. **校准实验计划与复盘**：增加定时计划实验、Prometheus 指标、历史对比与可视化复盘。
3. **小时级 Token 与成本模型**：增加小时级 token/成本归集、延迟分位画像与预测区间校准。

---

## 2026-12-20：自动校准实验框架

### 一、阶段判断

- 上一轮治理报表增强完成后全量测试为 232 项全绿，开发日志下一优先级为自动校准实验框架。
- 校准报告已有 10 类参数建议，但应用仍依赖人工：调度规则虽有手工灰度接口，缺少实验状态机、A/B 独立指标、自动回滚、规则漂移保护和统一审计；需要重启的参数也没有上线前观察窗口。
- 本轮实现“建议 → 管理员启动 → 小流量/观察 → 守卫自动回滚或到期恢复 → 人工显式采纳”的闭环，坚持告警期间禁止启动/采纳、全局单实验和规则快照可恢复。

### 二、已实现能力

- 新增 `calibration_experiments` 与 `calibration_experiment_metrics_daily`，以唯一 `active_slot` 保证多实例下同时只有一个 `RUNNING` 实验。
- `CANARY` 模式：
  - 仅支持 `scheduling.<内置规则>.weight`，启动前拒绝激活告警、停用规则、已有灰度或与基础权重相同的候选值；
  - 保存实验前规则完整快照，写入基础权重、候选灰度权重和 1–25% 比例；
  - 自动路由复用既有稳定分桶，并以规则解析的 `canaryApplied` 判定 `CONTROL`/`TREATMENT`；分组字段通过内部 `@JsonIgnore` 字段经上下文裁剪和回退复制传到上游适配器；
  - 上游适配器按尝试原子累加 attempts/successes/failures/429/总延迟，回退链多次尝试均计入本组。
- `OBSERVATION` 模式：不修改配置，支持校准报告中的已知参数；所有自动路由上游尝试记入 `OBSERVATION`，用于候选值上线前观察环境稳定性。
- 自动评估与回滚：
  - 默认每 60 秒评估一次，使用 `calibration-experiment-evaluation` 任务租约保证单实例执行；
  - 激活告警立即终止；达到守卫样本后，按失败率、429 率和平均延迟的相对/绝对阈值判定；
  - 到期且样本充足时 `CANARY` 标记 `candidate_eligible_for_review` 并恢复实验前规则，`OBSERVATION` 标记 `observation_completed`；样本不足标记 `inconclusive_insufficient_samples`；
  - 恢复前校验基础权重、灰度权重/比例、启停和描述，检测外部改动时标记 `FAILED/rule_drift_detected` 且不覆盖人工变更。
- 新增接口：`GET/POST /v1/admin/calibration/experiments`、详情、`evaluate`、`stop`、`promote`；`promote` 仅允许已安全完成的 CANARY 实验，显式把候选值写入基础权重并清除灰度。
- 新增 `calibration_experiment.start/stop/evaluate_transition/promote` 与 `auto_complete/auto_rollback/auto_drift_detected` 管理审计，以及 14 项 `relay.calibration.experiment.*` 配置。
- 新增 [自动校准实验框架](ops/operations/calibration-experiments.md) 文档，并更新阈值校准、运维入口、README、开发文档与发布 CI 说明。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **256 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：CANARY 快照与规则应用、启动安全闸门、守卫自动回滚、到期完成与基线恢复、样本不足结论、规则漂移保护、人工停止、显式采纳、OBSERVATION 守卫、稳定分组解析、分组指标原子聚合、自动任务审计、管理员权限、请求链路分组传递，以及真实 JPA/SQLite 生命周期。
- 原有会话、流式、并发、策略、治理、校准、发布与运维测试继续通过。

### 四、隔离 Jar HTTP 回归

- 隔离临时目录启动最新 Jar 与独立 SQLite，不调用上游、不注入外部密钥；关闭刷新与后台初始化延迟。
- 管理员启动 `scheduling.traffic_performance.weight` 的 CANARY 后，规则实际应用候选灰度 `1.25`、比例 `10%`；列表 1 条、详情 `RUNNING`，未到期手动评估保持 `RUNNING`。
- 手动停止返回 `CANCELLED/manual_cancelled`，调度规则恢复 `canaryPercent=0`、`overridden=false`；普通用户启动返回 403。
- OBSERVATION 可正常启动并停止为 `CANCELLED`；`calibration_experiment.start` 管理审计记录 2 条。
- 临时服务、SQLite、用户与脚本均已清理，上游密钥未落盘。

### 五、后续方向

1. **小时级流量模型**：在真实样本基础上增加小时级峰值、时间段画像与置信区间预测。
2. **治理报表运维化**：增加定时快照、报表可视化与对象存储归档联动。
3. **校准实验计划与复盘**：增加定时计划实验、Prometheus 指标、历史对比与可视化复盘，保持人工采纳边界。

---

## 2026-12-20：治理报表增强

### 一、阶段判断

- 上一轮细粒度流量画像与容量预测完成后全量测试为 224 项全绿，开发日志下一优先级为治理报表增强。
- 现有治理报表可查看单周期快照与清理积压，但缺少长期趋势对比、容量预测联动、周期导出和保留期建议；稀疏流量下容量预测的正小数还会被四舍五入为 0。
- 本轮补齐趋势、保留建议和 CSV/JSONL 导出能力，并修正预测取整；所有治理分析能力保持只读、仅管理员访问，不自动修改配置。

### 二、已实现能力

- 新增 `GET /v1/admin/governance/trends?days=14&horizonDays=7`：
  - 当前周期与上一等长周期按自然日补齐，每日返回 14 项计数指标；
  - 固定输出审计、切换、流量 attempts/tokens、运行请求/失败、运维事件、归档会话共 8 项环比，包含 `change_rate` 与 `direction`；
  - 嵌入容量预测，复用未来请求/token、并发风险和池/请求类型画像；
  - 为八类治理数据集生成保留建议：永久保留/无超期行保持，总行数 ≥ 1000 且超期占比 ≥ 25% 时建议缩短 25%（最低 30 天），其余存在超期行建议 `cleanup_now`。
- 新增 `GET /v1/admin/governance/export`：
  - 支持八类数据集、ISO 日期范围、`csv`/`jsonl` 与 1–100000 的 `limit`，默认最近 30 天、10000 行；
  - 按数据集时间列与 `id` 升序导出；CSV 带 UTF-8 BOM、固定表头、转义和 `= + - @` 公式前缀防护，JSONL 每行一个 JSON 对象；
  - 导出列由固定白名单控制；成功后写入 `governance.export` 管理审计，普通用户返回 403，非法参数返回 400。
- 容量预测 `nonNegativeRound` 改用向上取整，避免正小数趋势被舍入为 0。
- 新增 [治理趋势与周期导出](ops/operations/governance-analytics.md) 文档，并更新数据治理、容量预测、发布自动化与运维入口。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **232 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：趋势当前/上一周期聚合、8 项环比、容量预测嵌入、保留建议规则、CSV/JSONL 输出、日期范围/limit/格式校验、CSV 公式注入防护、导出审计、管理员权限与预测向上取整。
- 原有会话、流式、并发、策略、治理、校准、发布与运维测试继续通过。

### 四、真实在线回归

- 隔离临时目录启动最新 Jar，刷新 12 个免费模型并完成一次真实聊天，模型为 `~z-ai/glm-latest:free`。
- `GET /v1/admin/governance/trends?days=7&horizonDays=3` 返回当前/上一周期各 7 天、8 项环比、8 项保留建议和 3 天容量预测；今日 `traffic_attempts=1`，环比 current=1、previous=0、change_rate=1.0。
- 导出 `traffic_breakdown` JSONL 返回 HTTP 200、`application/x-ndjson;charset=UTF-8` 且 1 行数据；管理审计存在 `governance.export` 记录；普通用户访问趋势接口返回 403。
- 在线回归后修正了稀疏预测正小数取整，修正已由容量预测与治理趋势自动化测试验证。
- 临时服务、SQLite、用户和脚本已清理，上游密钥未落盘。

### 五、后续方向

1. **自动校准实验框架**：在严格灰度与回滚保护下开展小流量参数 A/B/观察实验。
2. **小时级流量模型**：在真实样本基础上增加小时级峰值、时间段画像与置信区间预测。
3. **治理报表运维化**：增加定时快照、报表可视化与对象存储归档联动。

---

## 2026-12-20：细粒度流量画像与容量预测

### 一、阶段判断

- 上一轮生产阈值校准完成后全量测试为 219 项全绿，开发日志下一优先级为流量模型深化。
- 原有 `model_traffic_daily` 只按日期+模型聚合，无法区分工具调用、流式与普通请求，也无法提供未来请求/token趋势预测。
- 本轮新增池/请求类型维度画像、上下文感知流量评分和容量预测接口，同时保留全局汇总与旧数据兼容。

### 二、已实现能力

- 新增 `model_traffic_breakdown_daily`，按日期+模型+池+请求类型原子记录 attempts/success/failure/429/区域/超时/延迟。
- `TrafficRecordingProviderAdapter` 根据模型 `modality`、tools 与 stream 写入 `text/vision`、`TOOL_CALL/STREAMING/STANDARD` 维度。
- `traffic_performance` 规则评分升级：
  - 同模型/池/请求类型样本充足时使用维度评分；
  - 样本不足时按 `specificAttempts / minSamples` 与全局评分平滑；
  - 无维度样本回退全局，无全局样本保持0.5。
- 新增 `GET /v1/admin/capacity/forecast?days=14&horizonDays=7`：
  - 按连续自然日补齐0序列，对 attempts/tokens 做线性回归与历史日均50/50平滑；
  - 输出逐日预测、累计 requests/tokens、增长率、当前/建议/预测并发与风险；
  - 返回 `pool/request_type` 维度 attempts、成功率、429率、平均延迟和占比。
- 新增配置 `forecast-default-horizon-days`、`forecast-max-horizon-days` 和 `traffic-breakdown-retention-days`；数据治理扩展到8类数据。
- 新增 [容量预测与细粒度流量](ops/operations/capacity-forecasting.md) 文档。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **224 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：池/请求类型维度写入与聚合、TOOL_CALL 与 STANDARD 评分差异、容量回归/平滑/预测并发风险、非法窗口、控制器权限，以及8类治理表真实集成。
- 原有会话、流式、并发、策略、治理、校准、发布与运维测试继续通过。

### 四、真实在线回归

- 隔离临时目录启动最新 Jar，刷新12个免费模型；标准请求成功，模型 `~z-ai/glm-latest:free`，工具请求产生 `text/TOOL_CALL` 上游尝试。
- 容量预测历史 `attempts=2`、`tokens=65`，未来3天预计 `attempts=3`、`tokens=80`，预计增长率2.5。
- 预测结果识别 `text/STANDARD:1`、`text/TOOL_CALL:1` 两个维度，返回推荐/预测并发和 `scale_up_recommended` 风险。
- 治理报表返回8类数据集；普通用户访问预测接口返回403。
- 临时服务、SQLite、用户和脚本已清理，上游密钥未落盘。

### 五、后续方向

1. **治理报表增强**：趋势对比、容量增长可视化、周期导出与保留策略建议。
2. **自动校准实验框架**：灰度/回滚保护下的小流量参数观察实验。
3. **小时级流量模型**：在真实样本基础上增加小时级峰值、时间段画像与置信区间预测。

---

## 2026-12-20：生产阈值校准

### 一、阶段判断

- 上一轮长周期数据治理完成后全量测试为 206 项全绿，开发日志下一优先级为生产阈值校准。
- 现有告警阈值、并发、上下文和流量规则权重配置依赖人工经验，缺少按日运行指标与巡检/自愈/演练事件的可查询历史，也没有统一校准证据。
- 本轮实现“运行指标/事件持久化 → 综合证据校准报告 → 人工安全应用”的闭环，禁止因观测压力自动放宽告警阈值。

### 二、已实现能力

- 新增 `operational_metrics_daily`：按日原子记录入口请求/限流、队列拒绝、聊天请求/失败、上游尝试/失败、切换、429 冷却和退避。
- `RelayMetrics` 通过可选 `OperationalMetricsRecorder` 透明持久化，原有构造器保持兼容；共享并发闸门拒绝事件也接入持久化。
- 新增 `operational_events` 与管理员接口：
  - `POST /v1/admin/operations/events`
  - `GET /v1/admin/operations/events/summary?days=7`
  - 支持 eventType/status/source/occurredAt/details，校验状态、时间和16KB详情上限。
- 新增 `report-event.sh` 并在 `run-with-alert.sh` 接入可选事件上报：退出0→success、1→degraded、其他→failed；上报失败不掩盖原退出码。systemd 环境示例与 GitHub 备份演练成功/失败步骤已支持 `OPS_EVENT_URL` / `RELAY_ADMIN_API_KEY` Secrets。
- 新增 `ThresholdCalibrationService` 与 `GET /v1/admin/calibration/report?days=7`：
  - 聚合运行指标、运维事件、容量报告、治理积压和当前实例告警；
  - 输出并发、上下文、`traffic_performance` 权重、五类告警阈值、最小样本、流量保留期共10类建议；
  - 每条建议包含当前/建议值、置信度、原因、证据、应用方式和安全说明；
  - 样本不足不调整；观测压力高于阈值时保持严格；低比率时单次最多收紧50%；全部为人工建议。
- 运维事件与运行指标纳入治理范围，数据集扩展到7类；新增 `relay.governance.operation-event-retention-days` 与 `operation-metrics-retention-days`。
- 新增 [生产阈值校准](ops/operations/threshold-calibration.md) 文档。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **219 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：每日运行指标记录/汇总、RelayMetrics 持久化转发、运维事件校验/汇总/API、校准报告高流量收紧建议、告警压力下禁止放宽、最小样本/保留期/治理警告、管理员权限与真实 SQLite 集成。
- 数据治理测试扩展到7类表，分批删除/截断/0保留/租约冲突继续通过。

### 四、真实在线回归

- 隔离临时目录启动最新 Jar 与独立 SQLite，OpenRouter Key 仅通过环境注入。
- 刷新12个免费模型并完成1次真实自动路由聊天，模型为 `~z-ai/glm-latest:free`。
- 运行指标记录：入口请求8、上游尝试1、聊天请求1；通过管理员接口写入巡检 success 与备份演练 failed 两个事件。
- 事件汇总返回 total=2、failed=1；治理报表返回7类数据集、共6行数据。
- 校准报告返回10条建议，识别1个失败运维事件且当前激活告警0；入口限流告警阈值建议由 `0.1000` 收紧为 `0.0500`（`tighten_based_on_low_observed_rate`），并发建议4→5。
- 普通用户访问校准报告返回403；临时服务、SQLite、用户和脚本已清理，密钥未落盘。

### 五、后续方向

1. **流量模型深化**：按请求类型/模型池增加细粒度画像与容量预测。
2. **治理报表增强**：增加趋势对比、容量增长预测与周期归档导出。
3. **自动校准实验框架**：在灰度和回滚保护下开展小流量参数观察实验。

---

## 2026-12-20：长周期数据治理

### 一、阶段判断

- 上一轮真实流量容量优化完成后全量测试为 199 项全绿，开发日志下一优先级为长周期数据治理。
- 管理审计、切换审计、流量、额度和归档会话持续增长，缺少统一保留策略、安全批量清理、自动调度和跨表统计视图。
- 本轮坚持“默认安全”：dry-run 默认开启、固定表白名单、按批删除、最大批次数保护、多实例租约、实际清理写入管理审计。

### 二、已实现能力

- 统一治理五类数据：
  - `management_audit` 默认保留365天；
  - `model_switches` 180天；
  - `model_traffic_daily` 90天；
  - `api_key_quotas` 180天；
  - `archived_sessions` 按 `archived_at` 90天；
  - `0` 表示永久保留、禁用该数据集清理。
- 新增 `DataGovernanceService`：
  - 生成数据集总量/超期量/截止时间/最早最新时间，以及审计动作、切换原因/状态、逐模型流量、额度 token/请求、归档会话模型/消息报表。
  - 清理按 `relay.governance.batch-size` 分批，单次最多 `max-batches`；若达到上限后仍有符合条件数据，标记 `truncated`。
  - dry-run 只统计不删除；实际删除不触碰新数据。
  - 实际/自动清理使用 `data-governance-cleanup` 分布式任务租约；手动实际清理遇到占用返回 409。
- 新增管理员接口：
  - `GET /v1/admin/governance/report`
  - `POST /v1/admin/governance/cleanup?dryRun=true|false`，默认 `true`；实际清理写入 `governance.cleanup` 管理审计。
- 新增 `DataGovernanceScheduler`，默认每日执行；活跃会话仍由 `SessionRetentionScheduler` 管理，治理只清理归档冷数据。
- 新增 `relay.governance.*` 配置与 [长周期数据治理](ops/operations/data-governance.md) 文档。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **206 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增真实 SQLite 临时库测试：五类表报表明细、分组与聚合、dry-run、分批删除、最大批次截断、0 保留、租约冲突 409 和管理员权限/清理审计。
- 新增真实应用上下文测试：Hibernate 创建的 `management_audit/model_switches/model_traffic_daily/api_key_quotas/archived_sessions` 表可正确生成治理报表并执行 dry-run。

### 四、真实在线回归

- 隔离临时目录启动最新 Jar 与独立 SQLite，配置短保留期并关闭治理初始延迟，避免后台任务干扰。
- 完成管理员调度规则更新生成管理审计后查询 `GET /v1/admin/governance/report`，返回 5 类数据集且审计表有数据。
- 调用 `cleanup?dryRun=true` 返回 5 个数据集、删除 0；调用 `cleanup?dryRun=false` 返回全部 `completed`。
- 实际清理后查询管理审计，存在 `governance.cleanup` 记录；普通用户访问治理报表返回 403。
- 验证用临时服务、SQLite、用户和脚本均已清理，无密钥落盘。

### 五、后续方向

1. **生产阈值校准**：结合巡检、自愈、容量报告、备份演练和治理数据调整生产参数。
2. **流量模型深化**：按请求类型/模型池增加细粒度画像与容量预测。
3. **治理报表增强**：增加趋势对比、容量增长预测与周期归档导出。

---

## 2026-12-20：真实流量调度与容量优化

### 一、阶段判断

- 上一轮运维自动化增强完成后全量测试为 183 项全绿，开发日志下一优先级为调度与容量优化。
- 现有调度评分依赖静态规则/模型元数据，没有持久化每个模型的真实成功率、429、超时和延迟；容量配置调整也缺少基于实际流量的量化依据。
- 本轮实现“流量采集 → 自适应评分 → 容量建议”闭环，同时保持无流量时默认调度行为不变、建议不自动修改生产配置。

### 二、已实现能力

- 新增 `model_traffic_daily` 表：按日期+模型原子记录 attempts、successes、failures、429、区域限制、超时、累计/最大延迟与更新时间；SQLite/PostgreSQL 均使用数据库原子增量。
- 新增 `TrafficRecordingProviderAdapter`：透明包装 `ProviderAdapter`，覆盖自动路由、指定模型、回退与视觉翻译的 chat/stream 调用；模型列表与探针不计入用户流量。流式延迟记录首字节时间。
- 新增 `ModelTrafficStatsService`：
  - 写入失败只记录告警，不阻断聊天请求；
  - 最近 N 天画像使用 Caffeine 缓存，本实例写入后立即失效，多实例最多延迟缓存周期；
  - 无样本返回中性 0.5，样本不足时按置信度平滑；综合失败率、429、区域限制、超时和平均延迟计算流量性能分。
- 新增第七条默认评分规则 `traffic_performance`（默认权重 1.0），可通过既有规则 CRUD/灰度接口调整并出现在运行时解释中；无流量时所有模型分数相同，不改变默认排序。
- 新增管理员容量报告 `GET /v1/admin/capacity/report?days=7`：
  - 聚合最近 N 天流量画像与 `api_key_quotas` token/请求数据；
  - 返回整体成功率、失败率、429 率、平均延迟、理论 RPM、token、逐模型 attempts/延迟/流量分/token；
  - 给出并发、`recentMessages`、`traffic_performance` 权重建议及原因；
  - 建议仅输出，不自动修改配置。
- 新增配置 `relay.traffic.window-days/cache-seconds/min-samples/latency-target-millis` 与 `relay.capacity.target-tokens-per-request/max-recommended-concurrency`。
- 容量规划 Runbook、README、开发文档同步更新。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **199 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：流量装饰器成功/429/流式 IO 失败记录；每日统计聚合与缓存失效；健康/失败流量评分差异。
- 新增覆盖：`traffic_performance` 改变候选选择并进入解释；容量顾问健康扩容、上游压力降并发/上下文、权重提升、样本不足与非法窗口。
- 新增覆盖：管理员容量接口权限与响应映射；真实 SQLite 集成验证流量行原子累计、额度 token 关联及容量报告模型画像。
- 原会话、流式、多实例协调、策略、归档、发布与运维脚本测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新 Jar 与独立 SQLite，OpenRouter Key 仅通过进程环境注入，未写入项目配置。
- 刷新启用 12 个免费模型；调度规则返回 7 条，`traffic_performance` 默认权重 1.0。
- 使用管理员 Key 完成 2 次真实自动路由聊天，首轮模型 `~z-ai/glm-latest:free`。
- 容量报告记录：`attempts=2`、`successes=2`、`failures=0`、`rate_limited=0`、`tokens=146`、`quotaRequests=2`；观察模型流量评分 `0.1211`。
- 报告建议并发 `4→5`（`capacity_headroom`）、`recentMessages 10→12`（`increase_context_capacity`）、流量规则权重保持 1.0（`stable`）。
- 调度解释中 `traffic_performance` 贡献值 `0.12112`，证明解释与真实流量评分一致。
- 普通用户访问容量接口返回 403；强制重启服务后再次查询，`attempts=2` 仍持久化。
- 在线验证使用的临时服务、SQLite、用户与临时脚本均已清理，上游密钥未落盘。

### 五、后续方向

1. **长周期数据治理**：为管理审计、切换审计、流量统计和归档数据提供保留策略与统计报表。
2. **生产阈值校准**：基于真实容量报告、巡检与自愈数据继续校准并发/上下文/告警参数。
3. **流量模型深化**：增加按请求类型/模型池的细粒度画像与容量预测。

---

## 2026-12-20：运维自动化增强

### 一、阶段判断

- 上一轮发布自动化完成后全量测试保持 183 项全绿，开发日志下一优先级为运维自动化增强。
- 已有健康端点、Prometheus 指标、应用内告警、备份与恢复演练脚本，但缺少统一生产巡检、可控故障重启、定时任务模板和失败通知闭环。
- 本轮坚持“安全自愈而非自动调参”：只允许在连续健康失败、阈值、冷却和重启上限约束下重启实例；上游 429、队列饱和、限流和切换率等业务告警继续按 Runbook 人工处理。

### 二、已实现能力

- 新增 `inspect-production.sh`：
  - 校验 `/healthz`、`/actuator/health`、`/actuator/info` 版本、Prometheus 基础指标和 `relay_alert_active`。
  - 可选使用管理员 Key 校验 `/v1/admin/alerts`，并支持磁盘阈值与 Compose 服务运行状态检查。
  - 输出结构化 `check.*` 与汇总；退出码 `0=healthy`、`1=degraded`、`2=failed`。
- 新增 `self-heal.sh`：
  - 连续健康失败达到阈值后才执行运维配置的 `RESTART_COMMAND`。
  - 支持 `HEAL_ENABLE` 安全开关、冷却时间、时间窗最大重启次数、命令超时、健康等待、文件锁和状态文件。
  - 状态输出包括 `noop/recovered/wait/disabled/cooldown/escalate/restarting/restarted/config_error`；恢复失败或达到上限退出 2 触发告警。
  - 仅管理实例重启，不自动修改上游并发、模型权重、限流或冷却参数。
- 新增 `notify.sh`：通用 Webhook JSON（同时含 `text`/`content`/`message`），支持可选 Bearer Token、`NOTIFY_DRY_RUN`，未配置 URL 时安全跳过且不输出敏感信息。
- 新增 `run-with-alert.sh`：包装巡检、自愈、备份和演练命令，失败时发送通知并保留原始退出码。
- 新增 `ops/systemd/`：
  - 巡检每 5 分钟、自愈检查每 1 分钟、PostgreSQL 备份每日 03:15、恢复演练每周日 04:30。
  - 提供 `relay-ops` 用户、环境文件权限、先验证重启命令再启用自愈的安装说明。
- `.github/workflows/backup-drill.yml` 失败步骤接入 `notify.sh`，通过 `OPS_ALERT_WEBHOOK_URL` / `OPS_ALERT_WEBHOOK_TOKEN` Secrets 发送演练失败告警。
- `.github/workflows/ci.yml` 增加 `ops/tests/ops-automation-sim.sh`。
- 新增 [运维自动化与自愈](ops/operations/ops-automation.md) 文档，并更新部署、发布自动化和运维入口文档。

### 三、自动化验证

- 全量 Maven 测试保持 **183 项，失败 0，错误 0，`BUILD SUCCESS`**。
- `ops/tests/ops-automation-sim.sh` 通过：
  - 健康巡检 6 项通过；
  - 管理员告警激活时巡检退出 2；
  - 自愈第 1 次失败等待、第 2 次失败重启并恢复；
  - 冷却期不重复重启；
  - 时间窗重启达到上限退出 2；
  - `HEAL_ENABLE=no` 时禁止重启并退出 2；
  - 通知 JSON 正确转义；`run-with-alert.sh` 失败时透传退出码 7 并输出失败事件。
- 真实运行 Jar 巡检通过：`/healthz`、`/actuator/health`、`/actuator/info` 版本、Prometheus、告警指标和管理员告警接口共 6 项全部 `ok`，`inspection_status=healthy`、退出码 0。
- 全部 Shell/PowerShell 语法、GitHub Actions YAML 与内嵌 Bash、Compose 配置、systemd 单元结构检查通过。
- `release-scripts-sim.sh` 与 SQLite 备份演练继续通过；备份演练失败通知通过 dry-run 与模拟验证。
- 当前开发环境无 systemd 调度器与真实 Webhook 接收端，未执行 systemd 实际计时触发与公网 Webhook 投递；模板和通知协议已完成本地校验，需在目标 Linux 主机安装后验证。

### 四、后续方向

1. **调度与容量优化**：结合真实流量数据继续优化模型权重、并发与上下文成本。
2. **长周期数据治理**：为管理审计、切换审计和归档数据提供保留策略与统计报表。
3. **生产阈值校准**：根据巡检、自愈和备份演练数据校准磁盘、告警与重启窗口。

---

## 2026-12-20：发布自动化

### 一、阶段判断

- 上一轮调度规则运维化完成后全量测试为 182 项全绿，开发日志下一优先级为发布自动化。
- 原项目只能本地手工构建 `openrouter-relay:local`，Maven 版本固定为 `1.0.0-SNAPSHOT`，缺少语义化镜像标签、审批部署、失败回滚和可执行的备份恢复演练。
- 本轮以 GitHub Actions + 本地 Bash/PowerShell 控制脚本实现发布闭环，不依赖特定云厂商或集群平台；目标主机采用 Docker Compose，多实例集群由外部编排器逐节点调用。

### 二、已实现能力

- Maven 使用 CI-friendly `revision`，本地默认 `1.0.0-SNAPSHOT`，发布标签 `v1.2.3` 注入 `-Drevision=1.2.3`；新增 Spring Boot `build-info`，`/actuator/info` 暴露实际构建版本。
- Dockerfile 将 `VERSION`、`VCS_REF`、`BUILD_DATE`、`SOURCE_URL` 写入 OCI 标签，并把 `VERSION` 传入 Maven 构建阶段，保证镜像标签、JAR 文件、`build-info` 与运行版本一致。
- Compose 支持 `RELAY_IMAGE` 覆盖完整镜像引用，本地构建支持版本/提交/时间构建参数。
- 修复 Maven Wrapper 在干净 Linux 克隆中缺少 wrapper JAR 的问题：提交 `.mvn/wrapper/maven-wrapper.jar`，`mvnw`/`mvnw.cmd` 使用该路径；Windows 仍优先 IntelliJ JDK 21，Linux/CI 遵循 `JAVA_HOME`。
- `.github/workflows/ci.yml`：全量 Maven 测试、发布/回滚脚本模拟、无推送 Docker 镜像构建与 OCI 标签校验、真实 PostgreSQL/SQLite 备份恢复演练。
- `.github/workflows/release.yml`：校验 `vX.Y.Z` 标签、测试并打包版本化 JAR、发布 `linux/amd64`/`linux/arm64` GHCR 镜像，生成 `X.Y.Z`、`X.Y`、`X`、`sha-*` 标签、SBOM、Provenance、镜像摘要、JAR `SHA256SUMS` 和 GitHub Release。
- `.github/workflows/deploy.yml`：`production` Environment 审批后通过 SSH 执行远端发布；按 `v<version>` 标签推导并校验镜像 revision、version，部署后校验健康、版本与 Prometheus。
- `.github/workflows/rollback.yml`：`production` Environment 审批后回退到 `previous.env` 或指定版本/摘要；按目标标签校验 revision/version。
- `.github/workflows/backup-drill.yml`：每周自动执行 PostgreSQL 临时库恢复与逐表行数比对、SQLite 哈希/完整性及快照校验。
- 新增 `release-common.sh`、`deploy-release.sh`、`rollback-release.sh`：
  - 文件锁防止并发发布，状态文件以临时文件原子替换，权限为运维账号私有。
  - 支持预发布备份命令、镜像拉取/标签校验、Compose 启动、健康/版本/指标验证。
  - 发布失败自动恢复上一成功镜像；回滚缺少 `--yes`/`ROLLBACK_CONFIRM=yes` 时拒绝执行。
  - 状态仅记录镜像、版本、revision 和时间，不保存密钥。
- 新增 `drill-backup-postgres.sh` 与 `drill-backup-sqlite.ps1`，真实调用既有备份/恢复脚本并验证结果。
- 新增 `ops/tests/release-scripts-sim.sh`，以伪 `docker`/`curl` 覆盖首次发布、升级、升级失败自动回退、回退上一版本、显式回滚与确认保护。
- 新增 [发布自动化与回滚](ops/operations/release-automation.md) 运维文档，并更新部署、容量和 README 文档。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`，全量 **183 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：`/actuator/info` 暴露 `build.artifact=openrouter-relay` 与实际版本。
- Maven 以 `-Drevision=2.4.0` 打包成功，生成 `openrouter-relay-2.4.0.jar`。
- Shell/PowerShell 语法检查：全部既有与新增脚本通过；5 个 GitHub Actions YAML、Compose、Prometheus/Alert 配置通过 YAML 解析。
- `docker compose --env-file ops/docker/.env.example config --quiet` 通过。
- 发布/回滚端到端模拟通过：首次发布 1.0.0、升级 2.0.0、部署 3.0.0 健康失败后自动回退 2.0.0、回退上一版本 1.0.0、显式回滚 2.5.0、无确认退出码 2。
- PostgreSQL 备份演练脚本通过桩命令验证 dump→checksum→临时库恢复→逐表行数比对→临时库清理全链路；CI 使用真实 `postgres:16-alpine` 服务执行。
- SQLite 备份演练真实执行成功：备份 86,016 字节、恢复文件 SHA-256 一致、模型快照校验通过，临时目录已清理。

### 四、真实版本与运行验证

- 启动 `openrouter-relay-2.4.0.jar` 隔离实例，使用独立 SQLite 与随机端口，上游密钥未注入。
- `/healthz` 返回 200，`/actuator/health` 返回 `UP`，`/actuator/prometheus` 返回 200。
- `/actuator/info` 返回 `build.artifact=openrouter-relay`、`build.version=2.4.0`，与 JAR 文件名一致。
- 验证用临时进程与目录已清理。
- 当前环境 Docker daemon 未运行，未执行真实镜像 build/push；GitHub Actions 的 GHCR 推送、Environment 审批和 SSH 部署需在配置仓库 Secrets 与目标主机后启用。

### 五、后续方向

1. **运维自动化增强**：生产巡检脚本、告警自愈流程、定时任务模板与演练失败告警。
2. **调度与容量优化**：结合真实流量数据优化模型权重、并发与上下文成本。
3. **长周期数据治理**：为管理审计、切换审计和归档数据提供保留策略与统计报表。

---

## 2026-12-20：调度规则运维化

### 一、阶段判断

- 上一轮切换审计增强完成后全量测试为 170 项全绿，后续优先级最高项为调度规则运维化。
- 现有六条评分规则权重硬编码在代码中，无法按实例运维；缺少灰度发布能力，也无法解释同一请求为何选中某个模型。
- 本轮在不改变默认调度结果、不引入额外中间件的前提下，将内置规则配置持久化到数据库，并让真实调度与解释接口共用同一过滤、评分和排序逻辑。

### 二、已实现能力

- 新增 `relay_scheduling_rules` 表与 `SchedulingRuleEntity`，持久化 `base_weight`、`canary_weight`、`canary_percent`、`enabled`、描述与创建/更新时间。
- 新增 `SchedulingRuleService`：未配置规则继续使用代码默认权重；管理员更新立即失效本实例缓存，多实例最多延迟 15 秒；删除覆写即恢复代码默认值。
- 权重范围校验为 `0` 到 `100`；`enabled=false` 时该规则有效权重为 `0`；`canaryWeight` 为空时灰度阶段沿用基础权重。
- 灰度分流使用 SHA-256 将“API Key + 模型池 + 请求类型”稳定映射到 `0..9999` 桶；`canaryPercent` 为 `0` 时全部走基础权重，`100` 时全部走灰度权重，多实例结果一致。
- `QuotaHealthSchedulerStrategy` 新增 `ExplainableSchedulerStrategy` 实现；`choose` 与 `explain` 共用同一资格过滤（健康、冷却、优先级、额度）与评分排序，避免解释结果漂移。
- 解释结果包含：请求上下文与有效策略、灰度桶、选中模型、候选数与可用数、每个候选的排除原因/当日用量/总分，以及每条规则的原始分、裁剪分、基础权重、灰度权重、有效权重、是否命中灰度和贡献值。
- 管理员接口：
  - `GET /v1/admin/scheduling/rules`：列出六条内置规则与当前覆写状态。
  - `GET /v1/admin/scheduling/rules/{name}`：查询单条规则有效配置。
  - `PUT /v1/admin/scheduling/rules/{name}`：设置基础权重、灰度权重、灰度比例、启停和描述。
  - `DELETE /v1/admin/scheduling/rules/{name}`：删除覆写并恢复默认配置。
  - `GET /v1/admin/scheduling/explain`：按 `pool`、`apiKeyId`、`tokenEstimate`、`requestedPriority`、`requestedWeight`、`tools`、`streaming`、`maxOutputTokens` 返回运行时调度解释。
- 规则更新与重置写入统一管理审计，动作分别为 `scheduling_rule.upsert`、`scheduling_rule.reset`，目标类型 `SCHEDULING_RULE`。
- 新增配置 `relay.scheduling.rule-cache-seconds`，默认 `15`；既有 `SchedulerStrategy`、`ModelScoringRule` 和自定义规则构造路径保持兼容。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **182 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：默认规则列表、配置更新与缓存失效、重置恢复默认、0%/100%/边界灰度分流、稳定分桶、禁用规则零权重、非法规则与参数校验。
- 新增覆盖：规则权重改变模型选择、调度选择与解释结果一致、规则分项贡献与排除原因。
- 新增覆盖：管理员权限隔离、规则更新参数映射、管理审计、解释响应映射与 tokenEstimate 校验。
- 新增真实 SQLite 集成覆盖：规则覆写落库、灰度解析、恢复基础权重及重置清理。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar 与独立 SQLite 数据库，OpenRouter Key 仅通过进程环境注入，未写入项目配置或日志。
- 管理员注册后可访问规则接口；真实刷新启用 12 个免费文本模型，规则列表返回 6 条内置规则，`model_cost` 默认权重为 1.5。
- 将 `model_cost` 更新为基础权重 `0`、灰度权重 `10`、灰度比例 `100%`；解释接口返回灰度桶 `1254`、`canaryApplied=true`、有效权重 `10`，选中 `~z-ai/glm-latest:free`。
- 使用同一管理员 Key 发起真实自动路由聊天，实际返回模型与解释选择一致，`x_relay.switched=false`、`quota_used=85`。
- 普通用户访问调度规则接口返回 `403`。
- 强制停止并重启服务后重新读取规则，`model_cost` 仍保持 `overridden=true`、基础权重 `0`、灰度权重 `10`，证明 SQLite 持久化有效。
- 将灰度比例调整为 `0%` 后解释返回 `canaryApplied=false`、有效权重 `0`；删除覆写后恢复默认权重 `1.5` 且不再命中灰度。
- 管理审计查询同时包含 `scheduling_rule.upsert` 与 `scheduling_rule.reset`。
- 在线验证使用的临时服务、SQLite、模型快照、用户数据和临时脚本均已清理，上游密钥未落盘。

### 五、后续方向

1. **发布自动化**：补充镜像版本标签、发布回滚流水线和自动备份演练。
2. **运维自动化**：补充自动备份、恢复演练、告警自愈和巡检脚本。
3. **调度与容量优化**：结合真实流量数据继续优化模型权重、并发与上下文成本。
4. **长周期数据治理**：为管理审计、切换审计和归档数据提供保留策略与统计报表。

---

## 2026-12-20：切换审计增强

### 一、阶段判断

- 上一轮管理接口完成后测试为 157 项全绿。
- 开发日志下一项为切换审计增强：原切换记录仅保存时间、会话、前后模型、固定原因和状态，无法查询调用方、上游错误、退避重试细节，也缺少多条件过滤、分页与统计能力。
- 本轮在保持旧 `GET /v1/switches` 列表契约和旧记录写入方法兼容的前提下，补齐切换上下文与审计查询分析能力。

### 二、已实现能力

- `SwitchRecord` / `model_switches` 新增字段：
  - `userId`、`apiKeyId`：调用方用户与 API Key（兼容历史空值）。
  - `upstreamStatus`：上游原始 HTTP 状态；`ApiException` 新增可选上游状态并保留 504 等原始值。
  - `errorType`、`errorMessage`：异常编码与截断后的错误消息（最多 500 字符）。
  - `backoffMillis`、`retryCount`：本次切换累计退避时长与限流重试次数。
  - `id`：数据库主键，便于追踪记录。
- 切换原因细分：429 记录 `rate_limit`，区域 403 记录 `region_blocked`，超时记录 `timeout`，其余保持 `upstream_failure`；非流式区域 403 同样进入同池回退。
- 非流式与流式执行器均记录调用方信息、最后失败异常、原始上游状态、累计退避与重试；旧 4 参数 `SwitchRecorder.record(...)` 与 6 参数 `SwitchRecord` 构造器继续兼容。
- 新增 `SwitchAuditService`：
  - 支持 `sessionId`、`fromModel`、`toModel`、`reason`、`status`、`userId`、`apiKeyId`、`upstreamStatus`、`from`、`to` 多条件组合过滤。
  - 分页默认按 `switchTime DESC, id DESC` 排序，`page` 默认 0、`size` 默认 20 且上限 100。
  - 统计返回总数、累计重试、累计/平均退避、首末切换时间，以及按原因、状态、源模型、目标模型、上游状态分组的计数。
- 查询接口：
  - `GET /v1/switches`：保留旧列表返回结构，最多 1000 条；普通用户只看本人记录，管理员可看全部。
  - `GET /v1/switches/page?...`：分页与多条件过滤。
  - `GET /v1/switches/stats?...`：与分页接口相同的过滤条件下返回聚合统计。
  - `from`/`to` 使用 ISO-8601 本地日期时间；格式错误或 `from > to` 返回 400。
- 普通用户即使传入其他 `userId` 也会被强制收窄到本人，管理员可查看全量并按任意用户/API Key 过滤。
- 数据库新增可空列和 `user_id`、`api_key_id`、`reason` 索引，Hibernate `update` 可直接升级旧 SQLite 库；旧记录缺失字段读取为 `null` 或 `0`。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **170 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：切换记录调用方/错误/退避字段落库与截断、失败原因分类与原始上游状态保留、非流式 429 重试与区域 403 回退、流式首数据切换与流式 429 记录。
- 新增覆盖：旧 `/v1/switches` 兼容、普通用户用户范围强制隔离、管理员全量/用户过滤、分页上限、非法时间与倒置时间范围 400。
- 新增真实 SQLite 集成测试：多种切换记录写入后按模型/状态/时间过滤分页，并聚合统计原因、状态、模型与上游状态分布；原有 157 项链路全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar 与模拟 OpenRouter 上游，使用独立 SQLite 和随机端口；不写入上游密钥。
- 通过真实 HTTP `POST /v1/chat/completions` 自动路由触发三种切换：
  - 限流：`z-ai/glm-5.3:free` → `~z-ai/glm-latest:free`，记录 `reason=rate_limit`、`upstreamStatus=429`、`errorType=rate_limited`、`retryCount=1`、`backoffMillis=1000`。
  - 区域限制：`recursive/~flint-latest:free` → `z-ai/glm-5.3:free`，记录 `reason=region_blocked`、`upstreamStatus=403`。
  - 超时：`scaledown/toolcall:free` → `z-ai/glm-5.3:free`，记录 `reason=timeout`、`upstreamStatus=504`、`errorType=upstream_error`。
- 管理员另触发一条限流切换后，在线核对：
  - 管理员分页总数 4，普通用户分页总数 3；普通用户传入管理员 `userId` 仍仅返回 3 条，管理员按普通用户过滤返回 3 条。
  - 按 `reason`、`upstreamStatus` 过滤命中正确；`page=1&size=1` 返回第 2 页 1 条，`size=500` 被限制为 100。
  - 旧 `GET /v1/switches` 返回普通用户 3 条列表；`/v1/switches/stats` 返回总数 3、累计重试 1、累计退避 1000ms、平均 333.33ms，原因分布为 `rate_limit/region_blocked/timeout` 各 1，上游状态为 `429/403/504` 各 1。
  - 非法时间格式和 `from > to` 均返回 400。
- 在线验证使用的临时服务、SQLite 数据库、模拟上游和状态文件均已清理，临时端口已释放。

### 五、后续方向

1. **调度规则运维化**：支持规则权重配置、灰度与运行时调度解释。
2. **发布自动化**：补充镜像版本标签、发布回滚流水线和自动备份演练。
3. **持续优化**：结合真实流量数据继续优化模型权重、并发与上下文成本。
4. **长周期数据治理**：为管理审计、切换审计和归档数据提供保留策略与统计报表。

---

## 2026-12-20：管理接口

### 一、阶段判断

- 上一轮部署与容量治理完成后测试为 145 项全绿。
- 开发日志下一项为管理接口：此前模型只能由每日刷新维护，管理员无法即时禁用、降级或冷却；额度只能通过通用策略接口修改，缺少当日用量查看与重置能力。
- 本轮补齐模型控制与额度运维接口，并统一写入管理审计。

### 二、已实现能力

- 模型管理接口（`ADMIN`）：
  - `GET /v1/admin/models`：返回全部模型，包含禁用模型。
  - `GET /v1/admin/models/detail?modelId=...`
  - `POST /v1/admin/models/disable?modelId=...`、`enable`
  - `PUT /v1/admin/models/priority?modelId=...`：设置 0–99 优先级数值。
  - `POST /v1/admin/models/downgrade?modelId=...`：支持指定目标优先级或默认增加 delta（默认 1）实现手动降级。
  - `POST /v1/admin/models/cooldown?modelId=...`：支持 `until` 或 `durationSeconds`（默认 1800 秒）。
  - `DELETE /v1/admin/models/cooldown?modelId=...`
- 模型管理语义：
  - 禁用模型从 `listEnabled` 排除，自动路由和显式指定模型均拒绝。
  - 手动优先级修改持久化到模型表，参与自动评分与回退候选顺序。
  - 手动冷却设置 `rateLimitedUntil`，自动路由和回退跳过；显式指定模型仍可绕过冷却。
- 额度管理接口（`ADMIN`）：
  - `GET /v1/admin/quotas/{apiKeyId}`：返回有效额度策略、当日总 token/请求数及各模型明细。
  - `PUT /v1/admin/quotas/{apiKeyId}`：调整 API Key 日 token 额度、请求窗口，支持 `resetToday=true` 删除当日额度与请求计数。
- `PolicyService.updateQuotaLimits` 仅更新额度字段，保留调度优先级、调度权重与启用状态，避免覆盖已有调度策略。
- 管理审计新增动作：`model.disable`、`model.enable`、`model.priority.update`、`model.cooldown.set`、`model.cooldown.clear`、`quota.adjust`、`quota.adjust.reset`。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **157 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：模型启用/禁用、优先级上限钳制、全部模型列表、手动降级、冷却设置/清除与审计。
- 新增覆盖：额度快照聚合、额度策略更新保留调度字段、当日用量重置、管理员权限与审计。
- 新增真实 JPA 集成测试：模型禁用/恢复、优先级修改/恢复、冷却设置/清除，以及 API Key 额度调整、记录用量后重置为 0。
- 原有调度、认证、归档、告警、部署和会话测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置管理员用户名；无需上游模型即可验证管理链路。
- 管理员模型列表返回 10 个默认模型。
- 禁用 `z-ai/glm-5.3:free` 后公共 `/v1/models` 不再包含该模型，重新启用后恢复。
- 手动降级 delta=2 后优先级由 0 变为 2，再通过优先级接口恢复为 0。
- 手动冷却 60 秒后返回 `rateLimitedUntil`，清除后字段为空。
- 额度调整后有效日额度 12345、请求窗口 7；重置后当日用量为 0，再次读取策略保持一致。
- 普通用户访问管理员模型接口返回 403。
- 管理审计记录 8 条操作，覆盖模型禁用、启用、优先级、冷却设置/清除和额度调整/重置。
- 在线验证使用的临时服务、隔离数据库和用户数据均已清理。

### 五、后续方向

1. **切换审计增强**：为切换审计增加多条件过滤、分页和统计能力。
2. **调度规则运维化**：支持规则权重配置、灰度与运行时查看调度解释。
3. **发布自动化**：补充镜像版本标签、发布回滚流水线和自动备份演练。
4. **持续优化**：结合真实流量数据优化模型权重、并发与上下文成本。

---
## 2026-12-20：部署与容量治理

### 一、阶段判断

- 上一轮调度策略扩展完成后测试为 145 项全绿。
- 开发日志下一项为部署与容量治理：项目已有监控告警，但缺少标准容器镜像、生产 Compose、优雅停机、备份恢复脚本、容量模型与告警处置手册。
- 本轮以“可部署、可备份、可恢复、可扩容、可处置告警”为目标补齐运维交付物。

### 二、已实现能力

- 容器化：
  - `ops/docker/Dockerfile` 多阶段构建，Maven + JDK 21 编译，JRE 21 运行，非 root 用户 `relay`，内置 curl 健康检查。
  - `.dockerignore` 排除 Git、IDE、构建产物、本地数据库与临时文件。
  - `ops/docker/docker-compose.yml` 启动 Relay + PostgreSQL 16，包含健康检查、持久化卷、环境变量注入和 45 秒停止宽限。
  - `ops/docker/.env.example` 提供本地启动模板，`.env`、`ops/docker/.env` 与 `backups/` 已加入 `.gitignore`。
- 运行时支持：
  - `server.shutdown=graceful`、`spring.lifecycle.timeout-per-shutdown-phase=30s`，支持滚动升级优雅摘流。
  - PostgreSQL Profile 支持 `RELAY_DB_POOL_SIZE` 配置 Hikari 最大连接数。
- 备份恢复：
  - `ops/scripts/backup-postgres.sh`：自定义格式 `pg_dump`、`pg_restore --list` 校验、SHA-256、可选模型快照备份和保留天数清理。
  - `ops/scripts/restore-postgres.sh`：要求停止实例并显式确认，支持校验文件和 `--single-transaction --clean --if-exists` 恢复及快照恢复。
  - `ops/scripts/backup-sqlite.ps1`、`restore-sqlite.ps1`：优先使用 `sqlite3 .backup`，无 sqlite3 时要求停机确认后复制；包含 SHA-256 校验、模型快照和 WAL 安全处理。
- 运维文档：
  - `ops/operations/deployment.md`：单机/多实例、环境变量、首次建表、滚动升级、回滚、备份恢复和安全基线。
  - `ops/operations/capacity-planning.md`：上游 RPM/共享并发/数据库连接公式、实例与连接预算、存储增长、扩容触发条件和压测清单。
  - `ops/operations/alert-runbook.md`：覆盖 8 条 Prometheus 告警及 `relay_alert_active` 的排查、缓解和恢复确认。
  - `ops/operations/README.md` 汇总运维入口。

### 三、验证结果

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd test`。
- Java 自动化测试保持 **145 项，失败 0，错误 0，`BUILD SUCCESS`**（本轮未新增 Java 单元测试）。
- `docker compose -f ops/docker/docker-compose.yml config` 校验通过，Compose 变量、服务依赖、环境变量与卷映射正确。
- `backup-sqlite.ps1`、`restore-sqlite.ps1` 通过 PowerShell 语法解析。
- 使用隔离目录实际执行 SQLite 备份与恢复：备份文件、SHA-256、模型快照均生成；恢复数据库哈希与原始库完全一致，快照恢复成功。
- 当前环境 Docker daemon 与 WSL 未运行，因此未实际执行镜像 build、Compose 启动和 PostgreSQL 备份脚本真实数据库恢复；文档已明确上线前需在目标环境完成恢复演练。

### 四、真实运行说明

- 本轮未发起新的上游聊天请求；验证聚焦部署配置和本地备份恢复脚本。
- 生产上线前建议按 `deployment.md` 执行：Compose 构建、首次建表、双实例并发会话验证、PostgreSQL 备份恢复演练和 Prometheus 告警演练。

### 五、后续方向

1. **管理接口**：提供模型禁用、手动降级、手动冷却和额度调整等管理接口。
2. **切换审计增强**：为切换审计增加多条件过滤、分页和统计能力。
3. **调度规则运维化**：支持规则权重配置、灰度与运行时查看调度解释。
4. **持续优化**：结合真实流量数据继续优化模型权重、并发与上下文成本。

---
## 2026-12-20：调度策略扩展

### 一、阶段判断

- 上一轮认证与配额运维完成后测试为 139 项全绿。
- 开发日志下一项为调度策略扩展：原 `QuotaHealthSchedulerStrategy` 仅按已用额度、健康分和优先级排序，无法感知请求上下文需求、工具请求类型与模型成本。
- 本轮保持 `SchedulerStrategy` 原接口不变，新增上下文感知扩展和可插拔评分规则组合。

### 二、已实现能力

- 新增 `ContextAwareSchedulerStrategy extends SchedulerStrategy`，在不破坏既有调度接口和调用方的情况下接收 `SchedulingContext`。
- 新增 `SchedulingHints`、`RequestType`：
  - `TOOL_CALL`：请求带 `tools`
  - `STREAMING`：`stream=true`
  - `STANDARD`：普通请求
- `SchedulingContext` 携带池、API Key、token 估算、策略优先级、请求权重、所需上下文 token 和请求类型；所需上下文为输入估算与 `max_tokens` 之和。
- 新增 `ModelScoringRule` 可插拔评分接口，返回 0–1 分项得分（越低越优），由权重聚合；`QuotaHealthSchedulerStrategy` 支持传入自定义规则列表。
- 默认 `DefaultSchedulingRules` 包含：
  - `QuotaUsageScoreRule`：已用额度 × 请求权重
  - `HealthScoreRule`：模型健康分
  - `PriorityScoreRule`：模型优先级
  - `ContextFitScoreRule`：优先足够且不过度超配的上下文，上下文不足时施加惩罚
  - `ModelCostScoreRule`：优先低成本模型
  - `RequestTypeScoreRule`：工具请求优先支持 `tools` 的模型
- 模型数据增加 `inputCost`、`outputCost`（USD/token）：
  - 每日快照从 OpenRouter `pricing.prompt`、`pricing.completion` 解析。
  - `models` 表、`ModelInfo`、默认目录和 `/v1/models` 响应均包含成本字段。
- `ModelScheduler` 对上下文感知策略传递请求 hints；对旧 `SchedulerStrategy` 实现保持原有调用路径，兼容现有测试与扩展。
- ChatController 自动路由非流式与流式请求均传入 tools、stream、max_tokens 信息；显式指定模型仍跳过调度评分。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **145 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：低成本模型优先、上下文贴合优先、工具请求优先 tools 模型、自定义规则替换默认规则。
- 新增覆盖：请求类型和 `tokenEstimate + max_tokens` 上下文需求传入上下文策略、OpenRouter pricing 成本解析。
- 原有额度/健康/优先级/冷却调度测试、会话入口测试、模型溯源与多实例测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置默认调度优先级 9 以允许全部免费模型参与评分；上游 OpenRouter Key 仅通过进程环境注入。
- 刷新启用 12 个免费模型；`GET /v1/models` 中 12 个模型均包含 `inputCost` 与 `outputCost`，本次免费模型成本均为 `0.0`。
- 发送带 `tools` 和 `max_tokens=64` 的自动路由请求：选中 `~z-ai/glm-latest:free`，该模型 `tools=true`、`contextLength=1048576`，请求正常返回。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **部署与容量治理**：补充容器化、备份恢复、容量规划和告警处置手册。
2. **管理接口**：提供模型禁用、手动降级、手动冷却和额度调整等管理接口。
3. **切换审计增强**：为切换审计增加多条件过滤、分页和统计能力。
4. **持续优化**：结合真实流量数据继续优化模型权重、并发与上下文成本。

---
## 2026-12-20：认证与配额运维增强

### 一、阶段判断

- 上一轮消息级模型溯源完成后测试为 123 项全绿。
- 开发日志下一项为认证与配额运维：此前 API Key 只能创建和鉴权，缺少列表、吊销、过期校验、单 Key 限流、管理员运维与统一管理审计。
- 本轮在保持现有 `ork_` 鉴权协议兼容的前提下补齐完整 Key 生命周期与管理操作追踪。

### 二、已实现能力

- `ApiKeyEntity` 新增 `rate_limit_rpm`（可空兼容旧库，缺省按 0 处理）；认证阶段校验 `expires_at`，过期 Key 返回 401 且不更新 `last_used_at`。
- 创建 Key 请求支持可选 `expiresAt` 与 `rateLimitRpm`；创建时校验过期时间必须晚于当前时间，RPM 范围 0–100000。
- 用户自助接口：
  - `GET /v1/auth/keys`：分页查看自己的 Key（不返回 token/key hash）。
  - `POST /v1/auth/keys`：创建 Key，返回一次性 token 与新字段。
  - `DELETE /v1/auth/keys/{keyId}`：吊销自己的 Key。
- 管理员 Key 运维接口：
  - `GET /v1/admin/keys`、`GET /v1/admin/keys/{keyId}`
  - `POST /v1/admin/keys/{keyId}/revoke`、`POST /v1/admin/keys/{keyId}/enable`
  - `PUT /v1/admin/keys/{keyId}/expiry`（`null` 或 `{}` 清除过期时间）
  - `PUT /v1/admin/keys/{keyId}/rate-limit`
- 单 Key 限流接入共享 `JdbcSlidingWindowRateLimitStrategy`：入口先执行 IP 限流，再按 `relay.apiKey` 执行 Key 维度一分钟滑动窗口，两个维度共享租约与事件表，触发均统计为入口 429。
- 新增 `management_audit` 表与管理操作审计：
  - 字段：操作者用户/Key、动作、目标类型/ID、JSON 详情、时间。
  - `GET /v1/admin/audit` 支持按 `actorUserId`、`action`、`targetType` 分页过滤。
  - 已接入 Key 创建/吊销/启用/过期/限流修改、策略新增/删除、用户租户调整、归档恢复/清理、手动模型刷新。
  - 审计详情不记录原始 API Key、token 或 key hash。
- 所有管理员接口要求 `ADMIN`，普通用户返回 403。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **139 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：Key 列表分页上限、所有权隔离、吊销/启用、过期设置/清除、RPM 校验、过期认证拒绝、创建带过期/RPM Key。
- 新增覆盖：IP + 单 Key 双层限流、跨实例 Key 限流、限流拦截器调用顺序、管理员 Key 权限与审计写入。
- 新增覆盖：审计记录 actor/target/JSON 详情、分页过滤、管理员审计查询权限，以及真实 JPA API Key 生命周期与审计落库。
- 原有会话、归档、策略、监控告警、模型溯源与多实例测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置管理员用户名；无需访问上游模型即可完成运维链路验证。
- 普通用户创建 Key：返回 `rateLimitRpm=1`、未来过期时间；用户 Key 列表返回 2 个 Key 且不暴露 token。
- 使用受限 Key 首次访问 `GET /v1/models` 返回 200，同一分钟第二次返回 429（单 Key RPM=1）。
- 管理员将 RPM 调整为 100 后，同一 Key 立即恢复 200。
- 管理员设置过去过期时间后：Key 列表 `expired=true`，认证返回 401；清空过期时间后恢复 200。
- 管理员吊销后认证返回 401，重新启用后恢复 200；普通用户也成功吊销自己的第二个 Key，后续认证返回 401。
- 普通用户访问管理员 Key 列表返回 403。
- 管理员查询审计：记录 5 条 Key 运维审计，动作包含 `api_key.rate_limit.update`、`api_key.expiry.update`、`api_key.revoke`、`api_key.enable`。
- 在线验证使用的临时服务、隔离数据库和用户数据均已清理。

### 五、后续方向

1. **调度策略扩展**：增加基于模型成本、上下文长度、请求类型等可插拔策略。
2. **部署与容量治理**：补充容器化、备份恢复、容量规划和告警处置手册。
3. **管理接口**：提供模型禁用、手动降级、手动冷却和额度调整等管理接口。
4. **持续优化**：结合真实流量数据继续优化模型权重、并发与上下文成本。

---
## 2026-12-20：消息级模型溯源

### 一、阶段判断

- 上一轮归档管理完成后测试为 118 项全绿。
- 开发日志下一项为消息级模型溯源：此前仅在会话级 `current_model` 和切换审计记录模型，无法直接判断某一条助手消息由哪个模型生成。
- 本轮在 `Message` 上记录中转实际模型与上游返回模型，并兼容无溯源字段的客户端历史重发。

### 二、已实现能力

- `Message` 新增：
  - `model`：中转实际选用并落库的模型 ID，对应 `x_relay.model_used`。
  - `upstream_model`：上游响应返回的真实模型 ID，对应 `x_relay.upstream_model`。
- `model` 与 `upstream_model` 使用 `@EqualsAndHashCode.Exclude` 不参与消息相等判断，保证客户端重发不含溯源字段的完整历史时仍可识别公共前缀。
- `SessionConversationManager` 合并完整历史时保留服务端已存储的前缀对象和模型溯源，只追加客户端新增消息，避免客户端重发历史覆盖旧溯源。
- 非流式入口在返回响应前为 `choices[0].message` 填充 `model/upstream_model`，并同步落库；自动路由回退记录最终成功模型。
- 流式编排器的完成回调新增 `upstreamModel` 参数，流式会话结束时把实际中转模型和上游模型写入助手消息。
- 指定模型、自动路由、回退、视觉翻译最终回答均统一使用最终响应的 `x_relay` 模型信息。
- 归档会话通过原消息 JSON 完整保留溯源字段，恢复后不丢失。
- `OpenRouterAdapter` 序列化请求时仍只发送标准 `role/content/tool_calls/tool_call_id` 字段，不把溯源字段回传给上游模型。
- `Message` 自定义 Jackson 构造器支持读取新旧两种 JSON；旧会话中无 `model/upstream_model` 的消息保持 `null`。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **123 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：`model`/`upstream_model` 序列化与反序列化、模型字段不参与相等与哈希、完整历史重发保留旧溯源、非流式响应与落库、中转模型与上游模型不同值的独立记录、流式会话落库、自动路由回退实际模型。
- 新增适配器协议测试，确认溯源字段不会进入上游请求体。
- 原有会话、归档、策略、监控告警与多实例测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar；上游 OpenRouter Key 仅通过进程环境注入。
- 刷新启用 12 个免费模型。
- 非流式自动路由返回 `~z-ai/glm-latest:free`，上游实际模型为 `z-ai/glm-5.3:free`；响应消息和会话助手消息均记录 `model=~z-ai/glm-latest:free`、`upstream_model=z-ai/glm-5.3:free`。
- 客户端重发不含溯源字段的完整历史并追加新问题：会话消息数由 2 增至 4，旧助手消息的 `model/upstream_model` 完整保留，新助手消息记录最新模型。
- 自动路由流式请求返回 `HTTP 200` 和 `[DONE]`；流式会话助手消息记录 `model=~z-ai/glm-latest:free`、`upstream_model=z-ai/glm-5.3:free`。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **认证与配额运维增强**：补充 API Key 列表、吊销、过期、单 Key 限流和管理操作审计。
2. **部署与容量治理**：补充容器化、备份恢复、容量规划和告警处置手册。
3. **审计查询增强**：为切换审计增加多条件过滤、分页和统计能力。
4. **调度与容量优化**：结合真实流量数据优化模型权重、并发与上下文成本。

---

## 2026-12-20：归档管理增强

### 一、阶段判断

- 上一轮监控告警完成后测试为 108 项全绿。
- 开发日志下一优先项为归档管理：此前冷表只能由定时任务迁移和通过 `GET /v1/sessions/{id}` 透明读取，缺少管理员分页查询、详情、统计、手动恢复和安全清理。
- 本轮复用共享 `session:<id>` 租约，保证管理员恢复/清理与会话续聊、其他实例操作互斥。

### 二、已实现能力

- `archived_sessions` 增加 `archived_at` 索引，提升按归档时间查询和清理效率。
- `ArchivedSessionRepository` 增加分页查询、按用户过滤、清理候选查询、过期计数、消息总数和归档/过期时间范围统计查询。
- 新增 `SessionArchiveService`：
  - 分页列表：默认按 `archived_at` 倒序，支持 `userId` 过滤，页大小限制 1–100。
  - 归档详情：返回完整消息列表和归档元数据。
  - 手动恢复：先获取 `session:<id>` 共享租约，再在独立事务中迁回 `sessions` 主表、删除冷表记录、刷新 `updated_at` 与 `expires_at`；若主表已存在同 ID 会话返回 409。
  - 手动清理：必须指定 `archivedBefore` 或 `expiredBefore` 至少一个；支持 `limit`（默认归档批大小，最大 1000）与 `dryRun`；每条候选都先获取会话租约，锁不可用或数据已变化则跳过，删除前在事务内重新校验条件。
  - 统计：返回活跃会话数、活跃过期数、归档数、归档过期数、归档消息总数、归档/过期时间范围和当前归档/保留天数配置。
- 新增管理员接口：
  - `GET /v1/admin/sessions/archived?userId=&page=0&size=20`
  - `GET /v1/admin/sessions/archived/stats`
  - `GET /v1/admin/sessions/archived/{sessionId}`
  - `POST /v1/admin/sessions/archived/{sessionId}/restore`
  - `POST /v1/admin/sessions/archived/cleanup`
- 所有归档管理接口校验 `ADMIN` 角色，普通用户返回 403。
- 清理与恢复与在线续聊共用同一会话锁，避免跨实例覆盖；手动恢复不会修改既有消息内容和 `created_at`。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **118 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：分页与页大小上限、用户过滤、归档详情消息、恢复后主表/冷表变化与过期刷新、dry-run 不删除、锁占用跳过、实际删除、清理条件校验和统计聚合。
- 新增管理员控制器测试：非管理员 403、列表映射、恢复响应和 dry-run 清理响应。
- 新增真实 SQLite 集成测试：会话归档 → 管理员列表/详情/统计 → 手动恢复 → 再次归档 → 手动清理，全链路通过。
- 原有归档续聊透明恢复、会话续接、策略、监控告警与多实例测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置管理员用户名与 3 秒会话维护周期；上游 OpenRouter Key 仅通过进程环境注入。
- 刷新启用 12 个免费模型，自动路由聊天成功返回 `~z-ai/glm-latest:free`，生成含 2 条消息的指定会话。
- 将隔离库中的会话更新时间老化到 10 天前，定时维护任务自动归档该会话。
- 普通用户访问归档管理接口返回 403。
- 管理员归档列表成功找到该会话；详情返回 `status=archived`、`messageCount=2`；统计返回归档会话 1、归档消息 2。
- 手动恢复成功：返回 `status=active`、`messageCount=2`，主表恢复且冷表记录删除；再次老化后重新归档。
- 手动清理 `dryRun=true` 命中 1 条但删除 0 条；`dryRun=false` 实际删除 1 条，归档列表随后为 0。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **消息级模型溯源**：在助手消息中保存实际响应模型，与切换审计形成完整追溯。
2. **认证与配额运维增强**：补充 API Key 列表、吊销、过期、单 Key 限流和管理操作审计。
3. **部署与容量治理**：补充容器化、备份恢复、容量规划和告警处置手册。
4. **审计查询增强**：为切换审计增加多条件过滤、分页和统计能力。

---

## 2026-12-20：监控告警与多实例看板

### 一、阶段判断

- 上一轮差异化配额与调度完成后测试为 102 项全绿。
- 开发日志下一优先项为监控告警：已有基础计数器，但缺少 Prometheus Registry 依赖、完整失败分母、统一阈值评估和多实例聚合看板。
- 本轮同时补齐应用内自检告警与生产级 Prometheus/Alertmanager/Grafana 资产。

### 二、已实现能力

- 新增 `micrometer-registry-prometheus` 依赖，真实进程 `/actuator/prometheus` 正常暴露 4 个 Actuator 端点。
- 补齐指标埋点：
  - `relay.entry.requests`：所有入口请求计数，作为入口 429 与队列拒绝率分母。
  - `relay.upstream.attempts{model,result}`：每次上游尝试的成功/失败计数，作为上游错误率与 429 冷却率分母。
  - `relay.chat.requests{result}`：补齐非流式/流式同步失败与流式兜底失败计数。
  - `relay.upstream.queue.active`：当前实例占用的共享上游并发槽位。
- 新增 `AlertEvaluator`：
  - 默认每 60 秒评估、5 分钟滚动窗口、最少 5 个样本。
  - 监控 5 个阈值：队列拒绝率 5%、入口 429 率 10%、上游 429 冷却率 5%、模型切换率 50%、上游错误率 5%。
  - 输出 `relay.alert.rate{alert}` 与 `relay.alert.active{alert}` 指标，仅在状态切换时输出告警/恢复日志。
  - 窗口按时间裁剪历史样本，避免单个采样周期无新事件时告警瞬间消失。
- 新增管理员接口 `GET /v1/admin/alerts`，返回最近评估时间及每个告警的速率、阈值、分子、分母、样本数和激活状态。
- 新增 `ops/monitoring` 运维资产：
  - `prometheus.yml`：多实例 `/actuator/prometheus` 抓取配置。
  - `alerts.yml`：5 个比率告警、队列饱和、实例不可抓取、应用内告警激活，共 8 条规则。
  - `grafana-dashboard.json`：12 个面板，按 `instance`、`model`、`reason` 等维度聚合多实例指标。
  - `README.md`：指标口径、启动步骤与应用内阈值配置说明。
- 新增配置：`relay.alert.enabled`、`evaluation-interval-millis`、`window-millis`、`initial-delay-millis`、`minimum-samples` 及 5 个阈值。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **108 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：5 类阈值同时触发、流量恢复后自动解除、滚动窗口过期解除、最小样本抑制、管理员告警权限与响应。
- 新增真实随机端口集成测试，确认 `/actuator/prometheus` 返回 `HTTP 200` 且包含入口指标、上游尝试指标和应用内告警指标。
- 监控 YAML 使用 PyYAML 解析校验，Grafana Dashboard 使用 JSON 解析校验，共 12 个面板；所有告警表达式指标名与实现一致。
- 原有会话、流式、多实例协调、策略调度与并发额度测试全部继续通过。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置入口限流 4 RPM、告警评估周期 3 秒、60 秒窗口、最小样本 1；上游 OpenRouter Key 仅通过进程环境注入。
- 刷新启用 12 个免费模型，自动路由聊天成功返回 `~z-ai/glm-latest:free`。
- 同一出口 IP 在窗口内第 5 个入口请求返回 `HTTP 429`。
- 告警评估器输出：`entry_rate_limit_rate` 速率 `0.2000`、阈值 `0.1000`、样本 `5`，状态激活。
- `GET /v1/admin/alerts` 返回 `active=true`、`rate=0.2`、`samples=5`。
- `/actuator/prometheus` 返回入口请求、入口 429、上游尝试、聊天结果等指标；`relay_alert_active{alert="entry_rate_limit_rate"}` 为 `1.0`。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **归档管理增强**：提供归档列表、手动恢复、手动清理和统计接口。
2. **消息级模型溯源**：在助手消息中保存实际响应模型，与切换审计形成完整追溯。
3. **认证与配额运维增强**：补充 API Key 列表、吊销、过期、单 Key 限流和管理操作审计。
4. **部署与容量治理**：补充容器化、备份恢复、容量规划和告警处置手册。

---

## 2026-12-20：差异化配额与调度

### 一、阶段判断

- 上一轮多实例状态共享完成后测试为 92 项全绿。
- 开发日志下一高优先级为差异化配额与调度：所有 API Key 原先共用同一日额度、请求窗口和调度参数，无法区分租户、用户或单个 Key。
- 本轮采用 `DEFAULT → TENANT → USER → API_KEY` 四层策略继承，窄范围覆盖宽范围；未配置字段继续继承，禁用策略自动忽略。

### 二、已实现能力

- 新增 `relay_policies` 表与 `RelayPolicyEntity`，支持 `DEFAULT`、`TENANT`、`USER`、`API_KEY` 四类作用域，`(scope_type, scope_id)` 唯一。
- 策略字段包括：`daily_token_limit`、`request_window_limit`、`scheduling_priority_limit`、`scheduling_weight` 与 `enabled`；数值字段为空表示继承，限额为 0 表示不限制。
- 新增 `PolicyService`：按 DEFAULT → TENANT → USER → API_KEY 顺序解析有效策略；使用 15 秒 Caffeine 缓存，策略写入、删除或用户租户变更时立即清空本实例缓存。
- `UserEntity` 增加 `tenant_id`（默认 `default`）；为兼容旧 SQLite 库，数据库列允许为空，服务层统一回退到 `default`。
- 新增管理员引导：配置 `RELAY_ADMIN_USERNAME` 后，使用该用户名注册的首个用户获得 `ADMIN` 角色。
- 新增管理员接口：
  - `GET /v1/admin/policies`、`GET /v1/admin/policies/{scopeType}/{scopeId}`
  - `PUT /v1/admin/policies/{scopeType}/{scopeId}`、`DELETE /v1/admin/policies/{scopeType}/{scopeId}`
  - `GET /v1/admin/policies/effective/{apiKeyId}`
  - `PUT /v1/admin/users/{userId}/tenant`
- 所有管理员接口校验 `ADMIN` 角色；普通用户访问返回 403。
- 注册响应新增 `apiKeyId`；`POST /v1/auth/keys` 修正为返回真实 key ID 与新密钥 token。
- 额度账本接入有效策略：日额度与请求窗口按 **API Key 跨模型合计**检查，避免切换模型绕过限制；原子更新同步写入策略限额。
- `x_relay.quota_used` 改为该 API Key 当日跨模型合计用量，`x_relay.quota_limit` 返回有效策略日额度；单模型用量仍用于调度器负载均衡排序。
- `ModelScheduler` 接入策略：请求自带 `priority` 只能收窄策略上限，不能突破；`scheduling_weight` 作为请求权重乘数；自动路由回退候选同样遵守优先级上限。
- 显式指定模型的调用不受自动路由优先级上限影响，但仍受策略额度与请求窗口约束。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **102 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：四层策略继承与禁用策略忽略、策略缓存失效、租户迁移后策略切换、管理员/普通用户权限隔离、策略 CRUD 参数映射。
- 新增覆盖：策略优先级只能被请求收窄、调度权重乘数、策略化日额度与请求窗口、跨模型合计额度检查、管理员引导角色与默认租户。
- 原有会话、流式、多实例协调、共享限流和额度并发测试全部继续通过。
- 使用工作区现有 4 用户旧版 SQLite 数据库副本启动新 Jar，Hibernate 自动增加 `users.tenant_id` 与 `relay_policies` 表，既有用户数据完整保留。

### 四、真实在线回归

- 在隔离临时目录启动最新打包 Jar，配置 `RELAY_ADMIN_USERNAME=policyadmin`；上游 OpenRouter Key 仅通过进程环境注入。
- 管理员注册成功并获得可用 `apiKeyId`；普通用户尝试调用策略管理接口返回 `403`。
- 管理员将普通用户分配到 `tenant-gold-*` 租户，并配置租户策略：日额度 `500000`、请求窗口 `2`、优先级上限 `1`、权重 `1.5`。
- 再配置 API Key 策略：请求窗口 `1`、优先级上限 `2`，其余字段留空继承租户。
- 查询有效策略得到：日额度 `500000`、请求窗口 `1`、优先级上限 `2`、权重 `1.5`，证明 API Key → 用户 → 租户继承正确。
- 刷新启用 12 个免费模型后，普通用户第一轮自动路由成功，返回 `~z-ai/glm-latest:free`，`quota_used=97`、`quota_limit=500000`。
- 同一普通用户第二轮请求被请求窗口拦截，返回 `HTTP 503`。
- 管理员将 API Key 请求窗口动态放宽到 `2` 后，第三轮恢复成功并切换到 `z-ai/glm-5.3:free`。
- 隔离库核对：租户策略与 API Key 策略均正确落库；额度记录显示 `~z-ai/glm-latest:free` 使用 97、`z-ai/glm-5.3:free` 使用 256，合计 353；用户角色与租户分配正确。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **监控告警**：为队列拒绝率、入口 429、上游 429、切换率和错误率增加阈值告警与多实例看板。
2. **归档管理增强**：提供归档列表、手动恢复、手动清理和统计接口。
3. **消息级模型溯源**：在助手消息中保存实际响应模型，与切换审计形成完整追溯。
4. **认证与配额运维增强**：补充 API Key 列表、吊销、过期、单 Key 限流和管理操作审计。

---

## 2026-12-20：多实例状态共享

### 一、阶段判断

- 上一轮已完成跨模型会话上下文续接并保持 82 项测试全绿。
- 开发日志最高优先级为多实例状态共享：会话串行、额度记账、上游并发和入口限流原先依赖 JVM 内状态，多实例会放大上游 RPM、出现同会话消息覆盖和额度丢更新。
- 本轮选择“共享数据库 + 租约锁”方案，不引入 Redis；默认 SQLite 单机模式保持兼容，多实例使用 PostgreSQL Profile。

### 二、已实现能力

- 新增 `LeaseLockManager`、`AbstractLeaseLockManager`、`JdbcLeaseLockManager` 与 `InMemoryLeaseLockManager`，统一提供租约获取、心跳续期、失锁检测、幂等释放和过期接管。
- 新增协调表 `relay_locks`；超长 key 使用 SHA-256 摘要，避免自定义会话 ID 超出数据库列长度。
- `SessionConversationManager` 去除 128 条带哈希信号量，改用 `session:<session_id>` 租约锁；同一会话跨实例严格串行，输出过程中持续续租并在落库前检查租约仍有效。
- `UpstreamRequestGate` 改为共享槽位 `upstream:slot:*`，所有实例共享 `relay.upstream-concurrency.max-requests` 总并发预算。
- 入口限流新增 `JdbcSlidingWindowRateLimitStrategy`：基于 `relay_rate_limit_events` 表实现精确一分钟滑动窗口，同 IP 检查通过短租约串行；IP 以 SHA-256 摘要存储，不落原始地址。
- 额度账本新增数据库原子增量路径：使用确定性主键和 `(api_key_id, model_id, date)` 唯一约束防重复行，更新语句原子累加 token 并封顶日额度，避免多实例读改写丢账。
- 模型刷新、健康探测和会话归档统一使用 `DistributedJobGuard` 任务租约；同一维护任务在多实例中仅由一个实例执行。手动刷新遇到正在执行的刷新返回 409。
- 会话归档任务将任务租约放在数据库事务之外，避免锁记录随事务未提交而不可见。
- 修复健康探测线程池首次执行后永久关闭的问题，改为每次探测创建并回收独立线程池。
- 新增 `CoordinationCleanupScheduler`，定时清理过期租约与过期限流事件。
- 新增 PostgreSQL 运行时驱动与 `application-postgres.properties`，通过 `RELAY_DATABASE_URL`、`RELAY_DATABASE_USERNAME`、`RELAY_DATABASE_PASSWORD` 配置共享数据库。
- 新增协调配置：`relay.coordination.lease-millis`、`session-wait-millis`、`rate-limit-wait-millis`、`upstream-wait-millis`。

### 三、自动化验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **92 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增覆盖：两个独立 JDBC 锁管理器互斥与释放接管、租约心跳续期、崩溃实例过期租约接管、超长 key 摘要、任务租约互斥、过期锁清理。
- 新增覆盖：两个应用实例共享数据库时同会话并发串行、上游全局并发上限、入口滑动窗口限流、24 并发额度记账无丢失且只生成一行。
- 全量启动测试确认新增协调表、限流事件表和额度唯一约束在 SQLite `create-drop` 库上正常创建。

### 四、真实在线回归

- 在系统临时目录使用打包 Jar、隔离 SQLite 数据库和隔离模型快照启动服务，OpenRouter Key 仅通过进程环境注入，未写入项目配置。
- `POST /v1/models/refresh` 成功拉取并启用 12 个免费模型。
- 自动路由非流式两轮会话续接：第一轮 `~z-ai/glm-latest:free`，第二轮切换为 `z-ai/glm-5.3:free`，第二轮仅发送新问题仍正确回答第一轮代号 `ORBIT-4821`，会话共 4 条消息且最终模型为 `z-ai/glm-5.3:free`。
- 自动路由流式请求返回 `HTTP 200`、`text/event-stream`，包含 `[DONE]` 与 `quota_used/quota_limit`，流式会话共 2 条消息且最终模型正确落库。
- 非流式首轮返回 `quota_used=132`、`quota_limit=1000000000`。
- 在线结束后检查隔离库：`relay_locks` 为 0，说明租约均已正常释放；`relay_rate_limit_events` 与 `api_key_quotas` 均正常写入。
- 在线验证使用的临时服务、隔离数据库、模型快照和用户数据均已清理，上游密钥未落盘。

### 五、后续方向

1. **差异配额与调度**：按用户、租户或 API Key 配置差异化日额度、请求窗口、权重和优先级。
2. **监控告警**：为队列拒绝率、入口 429、上游 429、切换率和错误率增加阈值告警与多实例看板。
3. **归档管理增强**：提供归档列表、手动恢复、手动清理和统计接口。
4. **消息级模型溯源**：在助手消息中保存实际响应模型，与切换审计形成完整追溯。

---

## 2026-12-20：跨模型会话上下文续接

### 一、阶段判断

- 在线诊断确认：此前只有客户端重发完整历史时才能跨模型续接；仅传 `session_id` 时服务端不会把历史送入模型。
- 指定模型非流式不落消息，自动路由非流式不落助手正文，非流式回退后的 `current_model` 也可能停留在调度模型。
- 本轮统一改造会话上下文加载、合并去重、落库、模型切换元数据和上下文裁剪。

### 二、已实现修复

- 新增 `SessionConversationManager`：按 `session_id` 加载主表或归档表历史，将服务端历史与本次 `messages` 合并后交给模型。
- 兼容两种调用方式：客户端只发本轮新消息时自动拼接历史；客户端重发完整历史时识别公共前缀，不重复落库。
- 拒绝访问其他用户的同名会话，避免自定义 `session_id` 覆盖他人会话。
- 采用 128 条带公平信号量做会话级串行保护，同一会话的并发或长流式请求不会互相覆盖消息。
- 自动路由非流式、指定模型非流式、自动路由流式和指定模型流式统一落库用户消息、助手正文和最终实际模型。
- 自动路由先尝试调度器选中的模型，再按顺序回退同池模型；回退后 `x_relay.model_used`、`current_model` 和会话正文均记录实际模型。
- 流式请求在开始前保存用户历史，完成时保存助手正文；失败、超时或客户端断开时释放会话锁和上游并发许可。
- `ContextTrimmer` 将 `max_messages` 作为包含摘要在内的硬上限，摘要覆盖全部被裁剪历史并受总字符预算限制。
- 非流式与流式切换编排器均按当前尝试模型的 `context_length` 分别裁剪请求副本，避免回退到较小上下文模型时超限。

### 三、自动化验证

- 新增会话管理器测试：服务端历史追加、完整历史去重、跨用户隔离、同会话并发串行化。
- 新增控制器测试：非流式 A→B、完整历史去重、流式 A→B、自动路由回退后实际模型与助手正文落库。
- 新增归档续接集成测试：归档会话携带原历史恢复到主表并由模型 B 继续。
- 新增上下文裁剪测试：硬上限、摘要覆盖范围、单条消息上限及非流式/流式按模型裁剪。
- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **82 项，失败 0，错误 0，`BUILD SUCCESS`**。

### 四、真实在线回归

- 指定模型非流式 `recursive/flint-v1.1:free` → `nvidia/nemotron-3.5-lightning:free`：第二轮只发送新问题，模型 B 正确回答第一轮代号 `PINE-7391`，会话共 4 条消息且最终模型为 B。
- 客户端重发完整历史：模型 B 正确回答 `MAPLE-4421`，会话仍为 4 条消息，没有重复保存历史。
- 自动路由非流式：第一轮使用 `~z-ai/glm-latest:free`，第二轮调度到 `z-ai/glm-5.3:free`，模型 B 正确回答 `CEDAR-4826`，会话共 4 条消息。
- 指定模型流式 A→B：模型 B 收到服务端补全的历史并正确回答 `ELM-9137`，SSE 正常结束，会话共 4 条消息且 `current_model` 为模型 B。
- 在线回归使用的临时中转 Key、隔离数据库、日志和快照备份均已清理，原模型快照已恢复。

### 五、后续方向

1. **多实例状态共享**：会话串行锁、会话、额度、切换审计迁移到 Redis 或独立数据库。
2. **差异配额与调度**：支持按用户、租户或 API Key 配置差异化权重与额度。
3. **队列监控告警**：对上游并发队列拒绝率、429 冷却比例和模型切换率接入告警阈值。
4. **归档管理增强**：提供归档列表查询、恢复与手动清理接口。
5. **消息级模型溯源**：在助手消息中记录实际模型，与切换审计形成完整追溯链路。

---

## 2026-12-20：会话归档策略

### 一、阶段判断

- 上一轮已完成流式输出、会话透传、优先级/权重调度与 SQLite 持久化。
- 本轮按后续方向优先补齐会话归档：将长期未活跃但尚未到期的会话迁入冷表，降低 `sessions` 主表扫描与索引体积。
- 改动限定在会话生命周期和持久化层，不改变聊天、调度与上游请求协议。

### 二、归档链路实现

- 新增 `archived_sessions` 表与 `ArchivedSessionEntity`，保留会话正文、模型、消息数、创建/更新/过期时间，并记录 `archived_at`。
- `sessions` 主表增加用户+更新时间、状态+更新时间、过期时间索引；归档表增加用户+更新时间和过期时间索引。
- 新增配置 `relay.session.archive-after-days`（默认 7 天，设为 0 可关闭）与 `relay.session.archive-batch-size`（默认 200）。
- `SessionRetentionScheduler` 改为维护任务：先清理主表和归档表中的过期会话，再按批将超过归档天数且未过期的活跃会话迁入归档表；单批处理避免长时间占用 SQLite 写锁。
- `SqliteSessionStore.find` 支持回退读取归档会话，返回 `status=archived`；`GET /v1/sessions` 仍只扫描活跃主表。
- 归档删除前校验会话状态与 `updated_at` 未变化；若会话刚刚续聊更新，则跳过该条，避免归档任务覆盖新消息。
- 归档会话继续聊天时会自动恢复到主表、追加新消息并刷新过期时间；归档记录同时删除，避免重复数据。
- `SessionController` 返回真实会话状态与 `expires_at`，不再将状态硬编码为 `active`。

### 三、验证结果

- 新增单元测试覆盖：过期主表/归档表清理、批量归档复制、关闭归档开关、归档会话读取与续聊恢复。
- 新增真实 SQLite 集成测试覆盖：JPA 归档查询、迁出主表、冷表读取、续聊恢复及归档记录删除。
- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **69 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 在线回归：使用有效 OpenRouter Key 自动路由聊天成功，返回模型 `z-ai/glm-5.3:free`，会话消息与额度正常落库。
- 在隔离 SQLite 测试库中将会话更新时间和过期时间调整到归档区间并重启服务，归档任务成功迁移会话；`GET /v1/sessions/{session_id}` 返回 `status=archived`，活跃列表不再包含该会话。
- 使用同一 `session_id` 发起 `stream=true` 续聊后会话自动恢复为 `active`，消息数由 1 增至 3，SSE 返回 17 个数据分片并以 `[DONE]` 正常结束。
- 在线回归使用的临时中转 Key、隔离数据库与日志文件均已清理，未写入项目配置。

### 四、后续方向

1. **差异配额与调度**：支持按用户、租户或 API Key 配置差异化权重与额度。
2. **队列监控告警**：对上游并发队列拒绝率、429 冷却比例和模型切换率接入告警阈值。
3. **多实例状态共享**：将会话、额度、切换审计迁移到 Redis 或独立数据库。
4. **归档管理增强**：提供归档列表查询、恢复与手动清理接口。

---

## 2026-12-20：流式输出完整支持

### 一、阶段判断

- 上一轮已完成会话透传、优先级/权重调度、SQLite 持久化与在线回归。
- 本轮补齐此前最高优先级缺口：OpenRouter `stream=true` 的 SSE 增量透传、首字节前切换、流式配额统计与会话落库。
- 非流式链路保持不变，流式链路使用独立编排器，避免影响现有调用方。

### 二、流式链路实现

- `POST /v1/chat/completions` 在 `stream=true` 时返回 `text/event-stream`。
- 新增 `StreamModelSwitchOrchestrator`，自动路由流式请求在首字节前失败时可切换同池备选模型；首字节已提交后不再切换，避免客户端收到混合模型输出。
- 上游响应先同步读取首个 `data:` 事件，确保上游 429/403/超时等错误可进入切换路径；拿到首个增量后转后台持续读取并即时透传。
- SSE 的 `: OPENROUTER PROCESSING` 等注释按标准 SSE 注释转发，不再伪造成 `data:` JSON。
- 每个模型增量附带 `x_relay`：`session_id`、`model_pool`、`model_used`、`upstream_model`、`switched`、`translated`。
- 解析最终 usage 分片时记录额度，并把 `quota_used`、`quota_limit` 写入该分片的 `x_relay`。
- 流式结束时会话落库同时记录用户消息和实际助手正文；仅输出 reasoning 时以 reasoning 文本兜底。
- 指定模型流式入口支持自定义 `session_id`，与自动路由流式共享额度、会话、指标与切换审计。

### 三、流式稳定性修复

- 上游并发闸门句柄改为幂等关闭，避免流式完成回调与客户端断开回调重复释放许可。
- 认证与入口限流拦截器跳过 ASYNC 二次分派，避免流式结束后重复认证、重复计数和 SQLite 写入冲突。
- SQLite 启用 `WAL` 与 `busy_timeout=5000`，关闭 JPA Open-Session-In-View，消除流式完成时的 `SQLITE_BUSY`。
- 异常处理器显式返回 `application/json`，避免流式响应预设 `text/event-stream` 时 JSON 错误无法写出。
- 适配器后台读取失败时返回标准 SSE error 事件并完成流，避免连接悬空。

### 四、在线回归验证

- 指定模型流式请求 `stream=true` 返回 `HTTP 200`、`text/event-stream`，curl 正常退出 0。
- SSE 包含多个模型 JSON 增量分片、`data:[DONE]`，无伪装的 `data:OPENROUTER PROCESSING`。
- 最终分片 `x_relay` 返回 `model_used`、`upstream_model`、`quota_used`、`quota_limit`。
- 自动路由流式请求返回 14 个 JSON 增量分片，`model_used=~z-ai/glm-latest:free`、`upstream_model=z-ai/glm-5.3:free`，`quota_used=54`。
- 指定会话与自动路由会话均可通过 `GET /v1/sessions/{session_id}` 读取到用户消息和实际助手内容。
- 流式完成后服务日志无 `SQLITE_BUSY`、无重复认证异常、无连接提前关闭错误。

### 五、构建与验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 **65 项，失败 0，错误 0，`BUILD SUCCESS`**。
- 新增测试覆盖：流式首字节前切换与审计、首字节提交后不切换、并发许可幂等释放、ASYNC 分派跳过认证与限流、流式编排器基本路径。

### 六、后续方向

1. **会话归档策略**：将长期未活跃但未到期的会话转入归档表，降低主表扫描压力。
2. **差异配额与调度**：支持按用户、租户或 API Key 配置差异化权重与额度。
3. **队列监控告警**：对上游并发队列拒绝率、429 冷却比例和模型切换率接入告警阈值。
4. **多实例状态共享**：将会话、额度、切换审计迁移到 Redis 或独立数据库。

---

## 2026-12-19：会话透传、权重调度与在线回归收尾

### 一、阶段判断

- 上游并发控制、SQLite 会话与额度持久化、可观测性已完成并提交。
- 本轮补齐调度权重、会话保留清理、会话透传修复与有效 OpenRouter Key 在线回归。
- 当前目标仍是免费额度精打细算：优先复用已有会话，按请求权重分配模型额度，避免上游 RPM 被无效请求打满。

### 二、调度策略扩展

- `SchedulerStrategy` 增加优先级与请求权重参数，默认值保持原有行为。
- `ModelScheduler` 支持模型优先级过滤，并按 `used * weight` 排序候选模型。
- `ChatRequest` 支持 `priority`、`weight`，聊天入口按请求参数参与调度，不改变未传参请求的默认排序。

### 三、会话生命周期

- `SqliteSessionStore` 创建和追加消息时写入过期时间，默认保留 30 天。
- 新增 `SessionRetentionScheduler`，按小时清理超过保留天数的会话。
- `SessionStore` 新增 `save` 方法，支持按调用方指定会话 ID 创建或恢复会话。
- 修复 `ChatRequest.session_id` JSON 映射，聊天请求可显式沿用指定会话。

### 四、在线回归验证

- 使用有效 OpenRouter Key，指定自定义会话 ID 发起真实聊天。
- 响应 `HTTP 200`，`x_relay.session_id` 与请求中的 `session_id` 一致。
- `GET /v1/sessions/{session_id}` 能读取到会话消息、消息数量和当前模型。
- `usage`、`x_relay.model_used`、`x_relay.quota_used/quota_limit` 按实际模型返回。
- 请求携带 `priority=1`、`weight=2.0`，调度链路正常选择免费文本模型。

### 五、构建与验证

- 使用 Maven Wrapper 与 IntelliJ 捆绑 JDK 21 运行 `mvnw.cmd clean test`。
- 全量测试 59 项，失败 0，错误 0，`BUILD SUCCESS`。
- 新增测试覆盖会话 ID 反序列化、指定模型会话透传、优先级与权重调度。

### 六、后续方向

1. **会话归档策略**：将长期未活跃但未到期的会话转入归档表，降低主表扫描压力。
2. **调度策略扩展**：支持按用户、租户或 API Key 配置差异化权重与额度。
3. **队列监控告警**：对上游并发队列拒绝率、429 冷却比例和模型切换率接入告警阈值。
