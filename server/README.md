# 便签 AI 网关

本目录是 Android 客户端的配套服务，提供 `POST /v1/agent/step`、`POST /v1/notes/transform` 和已鉴权的 `GET /v1/models`。支持智能体工具规划、文字处理及动态模型列表。

`app/`存放网关运行源码，`tests/`存放自动化测试，`tools/`存放开发用模型查询、评测命令及合成样例。下文命令均在`server`目录执行；工具用`python -m tools.模块名`启动，与运行服务分开。

其他成员先完成初始化、填好自己的API Key后，模拟器测试可以双击项目根目录 `启动AI测试.cmd`。该工具创建本机 HTTPS 调试环境并自动配置专用模拟器，无需手动填写手机端设置。操作步骤见 [AI 功能测试指南](../doc/AI功能测试指南.md)；通用服务器部署继续按下文执行。

## 1. 安装与启动

本轮在 Windows、Python 3.14 上验证。使用 Python 3.12 或更高版本创建隔离环境，安装固定版本依赖：

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install --index-url https://pypi.org/simple -r requirements-dev.txt
```

团队成员首次拉取请先按 [团队开发与首次运行](../doc/团队开发与首次运行.md) 初始化，会创建被Git忽略的各自`server/.env`并生成随机网关凭证。在其中填入：

```dotenv
AI_MODEL_API_KEY=你的DeepSeek_API_Key
```

其他 DeepSeek 接口地址已填好；`AI_MODEL_NAME` 留空时，从接口返回的文字模型中自动选择默认项。`AI_GATEWAY_TOKEN` 已为本机随机生成，作为客户端访问网关的个人凭证；它与 DeepSeek API Key 是两个不同的值。不要把任一凭证提交或粘贴到聊天中。

直接启动，网关会定位并读取 `server/.env`，不依赖启动目录：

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
$env:AI_GLOBAL_TOKEN_BUDGET = '200000'
$env:AI_CONTEXT_TOKENS = '32768'
$env:AI_OUTPUT_TOKENS = '4096'
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --workers 1 --no-access-log
```

示例文件不包含有效凭证。`AI_MODEL_URL` 是完整 Chat Completions 地址；`AI_MODELS_URL` 是供应商模型列表地址。省略后者时从前者的 `/chat/completions` 路径推导 `/models`，保留 `/v1` 等基础路径。DeepSeek 默认设置 `AI_MODEL_THINKING=disabled`，可改为 `enabled`；其他供应商需核对是否支持该参数。

## 2. 客户端连接

在服务前部署有可信证书的 HTTPS 反向代理，将请求转发至 `127.0.0.1:8000`。代理应保留 `Authorization`，限制请求体不超过 128 KiB，设置略长于 24 秒的上游超时，不记录请求正文或凭证。不要把内部 HTTP 端口直接暴露到公网。

客户端点击“小笺 → ⋯ → 服务设置”配置：

1. 填写 HTTPS 网关根地址，例如 `https://notes-ai.example.com`，不附加接口路径，不填供应商地址。
2. 填写个人访问凭证并启用 AI。
3. 在小笺窗口刷新模型目录，选择接口返回的文字模型。
4. 使用功能按钮或自然语言处理便签，遇到选项选择后继续；图片先本地识别并确认文字，导图在便签内显示和编辑。编辑页和首页指定单篇的导图均通过 `set_note_mind_map` 更新原便签，正文保持不变；摘要／待办默认追加，整理／润色确认后替换正文，独立文字和多篇汇总另存。写入位置由设备端约束；导图任务不能退化为新建文字副本，单来源新建请求会按当前策略路由回原便签；当前编辑页会保存草稿、检查版本并刷新，无需退出。

个人凭证使用 Android Keystore 加密后保存；关闭 AI 会清除本机配置。更换 `AI_GATEWAY_TOKEN` 或删除对应用户哈希并重启即可撤销凭证。模型密钥始终留在网关。

## 3. 动态模型列表

填好 `.env` 后，也可以先在本机直接检查返回列表，不必先部署手机可访问的网关：

```powershell
.\.venv\Scripts\python.exe -m tools.list_models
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
- 每用户每日请求数、全局 token 预算按 UTC 日重置；有跨日任务时，待在途任务结束后重置。
- 全局预算是网关的保守 token 计数，不能代替供应商账单或供应商侧消费上限。每个新调用先预留两倍配置上下文，覆盖一次潜在重试；失败或超时按预留量计入，成功按实际用量及必要的重试预留量计入。
- 默认预算需能容纳预留量。例如上下文为 32768 时，至少需要 65536 的可用预算才能开始一个新调用。生产上线前结合样例调整额度。
- 同用户、同编号的在途请求共用一次模型调用；同编号不同输入返回 409。任务结束后只保留编号及输入哈希，不缓存正文和结果；重复提交已结束编号返回 `REQUEST_FINISHED`。用户重新生成时使用新编号。
- 网关重启会清空本地配额和去重记录，不能保证跨重启去重。对外长期运行前应接入供应商预算限制或持久化配额，不能依靠频繁重启获得连续预算保证。
- 429、上游 5xx 或不合规 JSON 结果共用最多一次重试机会；结果修正只从原始输入重新生成并再次严格校验，整个调用受 24 秒截止时间限制，不会连续自动重复调用。返回可用 token 用量时，格式失败也按真实返回用量记账；没有用量信息的失败保守计数。取消客户端等待不保证取消供应商推理或免除费用。
- 不持久化便签、生成结果及原图；运行日志只含请求编号、提示词版本、模型名、耗时和 token 计数。供应商的留存行为由其政策决定。
- 无个人网关凭证时接口拒绝请求；无模型 API Key 时无法获取模型列表或推理。默认模型名可以留空。没有默认共享令牌、公开模型代理或自动联网工具。
- 待办引用、负责人和时间执行原文包含检查；这不能证明模型理解正确，仍需人工核对。

常见状态：401 凭证无效，409 请求编号已结束或冲突，413 请求体超限，422 输入或上下文超限，429 配额／并发限制，502 模型结果无效，503 配置缺失或服务忙，504 超时。错误体只返回 `code`，不回显笔记和供应商错误消息。

### 对话智能体接口

`POST /v1/agent/step` 使用相同个人凭证、动态模型选择、每日请求数与全局 token 预算。请求包含 `request_id`、可选 `model` 和 `messages`；仅接受 user / assistant / tool 角色，必须具有完整匹配的工具调用和结果序列。响应包含 `message` 和规范化 `tool_calls`。

服务器注入当前白名单工具定义，覆盖查询、文字／导图、参考方案、属性、待办单项、附件解除关联、可恢复删除与恢复、文件夹列表及分步选项。实际读写和原文修改授权由 Android 的受限工具控制；服务器无设备数据库访问权。提问必须独占一次回复，暂停后等待真实用户选择，不能模拟答案。每个步骤最多调用供应商一次，不自动重试；预留一倍上下文额度。Android 每次自动推进至多执行 8 步，因此每日请求限制按规划步骤计数，不能当作对话轮数。回退重选会产生新的规划请求。

原 `/v1/notes/transform` 的两倍预留和最多一次重试保持原规则。工具参数按 Schema 校验，笔记内容视为数据；功能边界和设备端版本冲突保护见 [新增功能6](../新增功能6_小笺智能体与LLM便签管家功能.md) 第2、5节。模型目录没有工具能力声明时不会虚构支持保证；实际不支持工具协议的模型返回失败。

## 5. 自动化验证与真实效果评测

```powershell
.\.venv\Scripts\python.exe -m pytest -q
.\.venv\Scripts\python.exe -m tools.evaluate
```

自动测试使用模拟供应商和内存 ASGI 请求，不会发起付费推理。`tools.evaluate` 默认只校验40条合成样例的结构和分类，且不联网。

需要真实评测时，配置 `AI_EVAL_GATEWAY` 为 HTTPS 网关根地址、`AI_EVAL_TOKEN` 为个人凭证，然后显式加上 `--live --limit 40`。这会真实调用模型并可能产生费用。报告包含合成样例、输出、耗时和人工评审字段；不能把结构检查通过视为事实准确率达标。

```powershell
.\.venv\Scripts\python.exe -m tools.evaluate --live --limit 40 --output evaluation-report.json
```

评审者逐条核对 `expected_facts`、`expected_tasks` 与实际输出，记录事实保留、任务准确率／召回率和可用性。发布前仍需完成真实模型评测与实际 HTTPS 部署联调。

协议参考：[DeepSeek 模型列表](https://api-docs.deepseek.com/api/list-models/)、[DeepSeek JSON Output](https://api-docs.deepseek.com/guides/json_mode/)、[DeepSeek 思考参数](https://api-docs.deepseek.com/guides/thinking_mode/)、[FastAPI 测试说明](https://fastapi.tiangolo.com/tutorial/testing/)。
