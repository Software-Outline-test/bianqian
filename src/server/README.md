# 便签 AI 网关

本目录位于仓库的 `src/server`，是 Android 客户端的配套服务。以下安装与启动命令在此目录执行。当前客户端使用 `POST /v1/agent/step` 和已鉴权的 `GET /v1/models`；`POST /v1/notes/transform` 保留为服务端兼容接口。支持智能整理、摘要、格式整理、待办提取及 DeepSeek 动态模型列表；没有内置模型密钥或伪装成模型结果的演示接口。

其他成员先完成初始化、填好自己的API Key后，模拟器测试可以双击工程目录 `src` 下的 `启动AI测试.cmd`。该工具创建本机 HTTPS 调试环境并自动配置专用模拟器，无需手动填写手机端设置。操作步骤见 [项目介绍与运行说明](../../README.md)；通用服务器部署继续按下文执行。

## 1. 安装与启动

本轮在 Windows、Python 3.14 上验证。使用 Python 3.12 或更高版本创建隔离环境，安装固定版本依赖：

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install --index-url https://pypi.org/simple -r requirements-dev.txt
```

团队成员首次拉取请先按 [项目介绍与运行说明](../../README.md) 初始化，会创建被Git忽略的各自`src/server/.env`并生成随机网关凭证。在其中填入：

```dotenv
AI_MODEL_API_KEY=你的DeepSeek_API_Key
```

其他 DeepSeek 接口地址已填好；`AI_MODEL_NAME` 留空时，从接口返回的文字模型中自动选择默认项。`AI_GATEWAY_TOKEN` 已为本机随机生成，作为客户端访问网关的个人凭证；它与 DeepSeek API Key 是两个不同的值。不要把任一凭证提交或粘贴到聊天中。

直接启动，网关会定位并读取 `src/server/.env`，不依赖启动目录：

```powershell
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --workers 1 --no-access-log
```

填入或修改密钥后重新启动网关。进程环境变量优先于 `.env`；本地文件不进行 `${...}` 插值。可通过 `AI_ENV_FILE` 指定其他环境文件。

其他机器首次克隆时，复制 `.env.example` 为 `.env`，填写模型密钥并生成自己的网关凭证：

```powershell
.\.venv\Scripts\python.exe -c "import secrets; print(secrets.token_urlsafe(32))"
```

将输出写入自己的 `AI_GATEWAY_TOKEN`，不使用示例共享令牌。多用户部署时，为每位使用者分配独立随机凭证；也支持下面的哈希映射方式。命令只在管理员终端执行，输出不要写进日志或版本库。

```powershell
$taskCredential = .\.venv\Scripts\python.exe -c "import secrets; print(secrets.token_urlsafe(32))"
$taskCredentialHash = $taskCredential | .\.venv\Scripts\python.exe -c "import sys,hashlib; print(hashlib.sha256(sys.stdin.read().strip().encode()).hexdigest())"
$env:AI_ACCESS_TOKEN_HASHES = @{ 'developer' = $taskCredentialHash } | ConvertTo-Json -Compress
Write-Output $taskCredential
```

配置模型服务，变量的意义见 `.env.example`：

```powershell
$env:AI_MODEL_URL = 'https://api.deepseek.com/chat/completions'
$env:AI_MODEL_NAME = '' # 可留空，或填写 /models 实际返回的 ID
$env:AI_MODEL_API_KEY = '<模型 API Key，仅在本机终端设置>'
$env:AI_DAILY_REQUESTS = '100'
$env:AI_CONTEXT_TOKENS = '32768'
$env:AI_OUTPUT_TOKENS = '4096'
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --workers 1 --no-access-log
```

示例文件不包含有效凭证。`AI_MODEL_URL` 是完整 Chat Completions 地址；`AI_MODELS_URL` 是供应商模型列表地址。省略后者时从前者的 `/chat/completions` 路径推导 `/models`，保留 `/v1` 等基础路径。DeepSeek 默认设置 `AI_MODEL_THINKING=disabled`，可改为 `enabled`；其他供应商需核对是否支持该参数。

## 2. 客户端连接

在服务前部署有可信证书的 HTTPS 反向代理，将请求转发至 `127.0.0.1:8000`。代理应保留 `Authorization`，限制请求体不超过 128 KiB，设置略长于 24 秒的上游超时，不记录请求正文或凭证。不要把内部 HTTP 端口直接暴露到公网。

在便签首页点击“⋮ → 设置 → AI 服务设置”：

1. 填写 HTTPS 网关根地址，例如 `https://notes-ai.example.com`，不附加接口路径，不填供应商地址。
2. 填写个人访问凭证并启用 AI。
3. 如需指定模型，在网关的 `.env` 中填写 `AI_MODEL_NAME` 并重启网关。留空时由网关选择可用的默认文字模型。
4. 整理、摘要、润色、待办、导图和问答默认只在对话中回复。明确要求把生成内容保存到便签时，会先出现“写入便签／不写入”确认。替换正文还有参考版确认。图片转便签通过首页菜单进入独立 OCR 页面。

个人凭证使用 Android Keystore 加密后保存；关闭 AI 会清除本机配置。更换 `AI_GATEWAY_TOKEN` 或删除对应用户哈希并重启即可撤销凭证。模型密钥始终留在网关。

## 3. 动态模型列表

填好 `.env` 后，也可以先在本机直接检查返回列表，不必先部署手机可访问的网关：

```powershell
.\.venv\Scripts\python.exe list_models.py
```

需要机器可读结果时加 `--json`。该命令只查询模型元数据，不执行便签推理。

- 客户端 `GET /v1/models` 使用个人网关凭证；网关用 `.env` 中的 DeepSeek Key 调用官方 `GET /models`。Key 不返回到手机。
- 展示接口实际返回的 ID 和名称，不维护固定模型名列表。厂商明确声明不支持文字输入／输出的模型仍展示，但不可选用于便签文字处理；省略模态元数据时不自行判定其不支持。
- 请求包含选中的 `model` 字段。网关再次验证该 ID 在当前目录中、且未明确排除文字处理，随后将 ID 写入实际推理载荷。省略 `model` 时使用配置默认项或第一项文字模型。
- 列表最多缓存 30 秒，合并并发刷新；有效空列表显示空状态。认证失败、限流、超时或非法响应明确返回错误，不用写死模型名兜底。
- 目录可见仅表示供应商当前返回该项，不证明余额充足、所有能力已开通或推理必定成功。不会为了验证模型而自动发送付费测试提示词。
- 服务器配置的上下文及输出额度仍是上限；若模型元数据声明更小的限制，使用两者的较小值。
- `/models` 只获取元数据，不调用模型生成接口。配置变更后重启会清空缓存，厂商列表变化在缓存过期后反映。

## 4. 限制与运行方式

- 只运行一个 worker、一个实例。当前配额与去重保存在进程内，多实例部署前必须换成共享存储和原子配额管理。
- 每用户每日请求数按 UTC 日重置；有跨日任务时，待在途任务结束后重置。默认上限仍为100次模型规划请求，并非100轮聊天。
- 已移除本地每日累计 token 总预算、预算预留及 `BUDGET_LIMIT` 拦截。旧配置中的 `AI_GLOBAL_TOKEN_BUDGET` 不再读取，无须修改密钥文件；累计用量不再成为网关拒绝后续请求的条件。
- 同时最多8个在途请求；单次上下文长度、最大输出长度和超时限制保留。`AI_CONTEXT_TOKENS` 约束单次请求，不是每日累计用量额度。
- 同用户、同编号的在途请求共用一次模型调用；同编号不同输入返回 409。任务结束后只保留编号及输入哈希，不缓存正文和结果；重复提交已结束编号返回 `REQUEST_FINISHED`。用户重新生成时使用新编号。
- 网关重启会清空本地请求次数和去重记录，不能保证跨重启去重。
- 旧文字转换接口对429、上游5xx或不合规JSON结果共用最多一次重试机会；结果修正只从原始输入重新生成并再次严格校验，整个调用受24秒截止时间限制。日志保留供应商返回的用量；无用量信息时仅记录估算，不用于累计预算拦截。取消客户端等待不保证取消供应商推理或免除费用。
- 不持久化便签、生成结果及原图；运行日志只含请求编号、提示词版本、模型名、耗时和 token 计数。供应商的留存行为由其政策决定。
- 无个人网关凭证时接口拒绝请求；无模型 API Key 时无法获取模型列表或推理。默认模型名可以留空。没有默认共享令牌、公开模型代理或自动联网工具。
- 待办引用、负责人和时间执行原文包含检查；这不能证明模型理解正确，仍需人工核对。

常见状态：401 凭证无效，409 请求编号已结束或冲突，413 请求体超限，422 输入或上下文超限，429 配额／并发限制，502 模型结果无效，503 配置缺失或服务忙，504 超时。错误体只返回 `code`，不回显笔记和供应商错误消息。

### 对话智能体接口

`POST /v1/agent/step` 使用相同个人凭证、动态模型选择、每日请求数与并发控制，不设累计token预算。请求包含 `request_id`、可选 `model` 和 `messages`；仅接受 user / assistant / tool 角色，必须具有完整匹配的工具调用和结果序列。响应包含 `message` 和规范化 `tool_calls`。

服务器注入当前白名单工具定义，覆盖查询、文字／导图、参考方案、属性、待办单项、附件解除关联、可恢复删除与恢复、文件夹列表及分步选项。实际读写和原文修改授权由 Android 的受限工具控制；服务器无设备数据库访问权。提问必须独占一次回复，暂停后等待真实用户选择，不能模拟答案。每个步骤最多调用供应商一次，不自动重试。普通工具任务每次自动推进至多执行8步，因此每日请求限制按规划步骤计数，不能当作对话轮数。回退重选会产生新的规划请求。

原 `/v1/notes/transform` 的最多一次重试保持原规则，两条接口均已删除累计token预算。工具参数按Schema校验，笔记内容视为数据；功能边界和设备端版本冲突保护见 `README.md`。模型目录没有工具能力声明时不会虚构支持保证；实际不支持工具协议的模型返回失败。

## 5. 自动化验证与真实效果评测

全库只读分析通过原 `/v1/agent/step` 路由的可选 `analysis_mode` 字段实现，取值为 `extract`、`merge` 或 `final`。该模式只接受一条不超过10000字符的用户资料消息，使用独立短提示词，不向模型提供工具；响应中出现工具调用、截断或超长结果会被拒绝。Android负责遍历全部有效便签、正文分段和分层归并，服务端不访问设备数据库。普通工具调用行为保持原规则。

每批提取、归并及最终回答分别计入现有请求次数，不累计本地token预算。更改本协议后需要重新启动网关进程，再运行新版客户端。真实模型分析会按用户配置产生相应调用用量，自动化测试使用模拟响应。

```powershell
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe evaluate.py
```

自动测试使用模拟供应商和内存 ASGI 请求，不会发起付费推理。`evaluate.py` 默认只校验 40 条合成样例的结构和分类，且不联网。

需要真实评测时，配置 `AI_EVAL_GATEWAY` 为 HTTPS 网关根地址、`AI_EVAL_TOKEN` 为个人凭证，然后显式加上 `--live --limit 40`。这会真实调用模型并可能产生费用。报告包含合成样例、输出、耗时和人工评审字段；不能把结构检查通过视为事实准确率达标。

```powershell
.\.venv\Scripts\python.exe evaluate.py --live --limit 40 --output evaluation-report.json
```

评审者逐条核对 `expected_facts`、`expected_tasks` 与实际输出，记录事实保留、任务准确率／召回率和可用性。发布前仍需完成真实模型评测与实际 HTTPS 部署联调。

协议参考：[DeepSeek 模型列表](https://api-docs.deepseek.com/api/list-models/)、[DeepSeek JSON Output](https://api-docs.deepseek.com/guides/json_mode/)、[DeepSeek 思考参数](https://api-docs.deepseek.com/guides/thinking_mode/)、[FastAPI 测试说明](https://fastapi.tiangolo.com/tutorial/testing/)。
