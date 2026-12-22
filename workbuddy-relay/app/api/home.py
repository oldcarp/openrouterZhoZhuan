from __future__ import annotations

import html

from fastapi import APIRouter
from fastapi.responses import HTMLResponse

from .dependencies import ServicesDep

router = APIRouter()

HOME_CSP = (
    "default-src 'none'; style-src 'unsafe-inline'; img-src data:; "
    "base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
)


def render_home(version: str) -> str:
    safe_version = html.escape(str(version or "0.1.0"))
    endpoints = [
        ("GET", "/docs", "Swagger 交互式 API 文档"),
        ("GET", "/openapi.json", "OpenAPI 3.1 描述文件"),
        ("GET", "/actuator/health", "健康检查（status=UP）"),
        ("GET", "/actuator/info", "版本与运行时信息"),
        ("GET", "/actuator/prometheus", "Prometheus 指标"),
        ("POST", "/v1/auth/register", "注册账号并获取 API Key（公开入口）"),
        ("GET", "/v1/models", "可用模型列表"),
        ("POST", "/v1/chat/completions", "OpenAI Chat 聊天（非流式 / SSE 流式）"),
        ("POST", "/v1/responses", "OpenAI Responses 兼容入口"),
        ("POST", "/v1/messages", "Anthropic Messages 兼容入口"),
        ("POST", "/v1beta/models/{model}:generateContent", "Gemini v1beta 兼容入口"),
        ("GET", "/api/tags", "Ollama 兼容入口"),
        ("GET", "/v1/sessions", "会话列表与历史续接"),
    ]
    rows = "\n".join(
        f'<tr><td><span class="method">{html.escape(method)}</span></td>'
        f"<td><code>{html.escape(path)}</code></td><td>{html.escape(desc)}</td></tr>"
        for method, path, desc in endpoints
    )
    return f"""<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>WorkBuddy Relay · OpenRouter 中转</title>
<style>
:root {{
  --bg: #0f172a;
  --panel: #ffffff;
  --ink: #0f172a;
  --muted: #64748b;
  --line: #e2e8f0;
  --brand: #2563eb;
  --brand-soft: #eff6ff;
  --ok-bg: #dcfce7;
  --ok-ink: #166534;
}}
* {{ box-sizing: border-box; }}
body {{
  margin: 0;
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", "PingFang SC",
    "Microsoft YaHei", sans-serif;
  background: linear-gradient(160deg, #f8fafc 0%, #eef2ff 100%);
  color: var(--ink);
  min-height: 100vh;
}}
header {{
  background: radial-gradient(1200px 380px at 15% -10%, #1d4ed8 0%, #0f172a 60%);
  color: #fff;
  padding: 44px 24px 88px;
}}
header .inner, main {{ max-width: 1080px; margin: 0 auto; }}
.brand {{ display: flex; align-items: center; gap: 14px; }}
.logo {{
  width: 44px; height: 44px; border-radius: 12px;
  background: linear-gradient(135deg, #60a5fa, #2563eb);
  display: grid; place-items: center; font-weight: 800; font-size: 20px;
  box-shadow: 0 8px 24px rgba(37, 99, 235, .35);
}}
h1 {{ font-size: 26px; margin: 0 0 6px; font-weight: 700; }}
.sub {{ color: #cbd5e1; font-size: 14px; margin: 0; }}
.badges {{ display: flex; gap: 10px; flex-wrap: wrap; margin-top: 22px; }}
.badge {{
  font-size: 12px; padding: 6px 11px; border-radius: 999px;
  background: rgba(255,255,255,.12); color: #e2e8f0;
  border: 1px solid rgba(255,255,255,.18);
}}
.badge.ok {{ background: var(--ok-bg); color: var(--ok-ink);
  border-color: transparent; font-weight: 600; }}
main {{ margin-top: -52px; padding: 0 24px 56px; }}
.grid {{ display: grid; grid-template-columns: repeat(auto-fit, minmax(260px, 1fr)); gap: 18px; }}
.card {{
  background: var(--panel); border: 1px solid var(--line); border-radius: 16px;
  padding: 22px; box-shadow: 0 10px 30px rgba(15, 23, 42, .06);
}}
.card h2 {{ font-size: 16px; margin: 0 0 10px; }}
.card p {{ color: var(--muted); font-size: 14px; line-height: 1.7; margin: 0; }}
.actions {{ display: flex; gap: 10px; flex-wrap: wrap; margin-top: 16px; }}
.btn {{
  display: inline-block; text-decoration: none; font-size: 14px; font-weight: 600;
  padding: 10px 14px; border-radius: 10px; border: 1px solid var(--line);
  color: var(--ink); background: #fff;
}}
.btn.primary {{ background: var(--brand); border-color: var(--brand); color: #fff; }}
.section {{ margin-top: 22px; }}
.section h2 {{ font-size: 18px; margin: 0 0 14px; }}
pre {{
  margin: 12px 0 0; padding: 14px 16px; border-radius: 12px; overflow-x: auto;
  background: #0f172a; color: #e2e8f0; font-size: 13px; line-height: 1.65;
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
}}
code {{
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  background: #f1f5f9; padding: 2px 6px; border-radius: 6px; font-size: 13px;
}}
.note {{
  border-left: 4px solid #f59e0b; background: #fffbeb; color: #78350f;
  padding: 12px 14px; border-radius: 10px; font-size: 13px; line-height: 1.7;
}}
table {{ width: 100%; border-collapse: collapse; font-size: 14px; }}
th, td {{ text-align: left; padding: 10px 12px; border-bottom: 1px solid var(--line); }}
th {{ color: var(--muted); font-weight: 600; font-size: 13px; }}
.method {{
  display: inline-block; min-width: 52px; text-align: center; font-size: 12px;
  font-weight: 700; border-radius: 6px; padding: 3px 8px;
  background: var(--brand-soft); color: var(--brand);
}}
footer {{ text-align: center; color: var(--muted); font-size: 12px; padding: 0 24px 36px; }}
@media (max-width: 640px) {{
  header {{ padding: 28px 16px 76px; }}
  main {{ padding: 0 14px 40px; }}
  h1 {{ font-size: 22px; }}
}}
</style>
</head>
<body>
<header>
  <div class="inner">
    <div class="brand">
      <div class="logo">R</div>
      <div>
        <h1>WorkBuddy Relay · OpenRouter 中转</h1>
        <p class="sub">OpenAI / Anthropic / Gemini / Ollama 兼容 API 服务</p>
      </div>
    </div>
    <div class="badges">
      <span class="badge ok">服务运行中</span>
      <span class="badge">版本 {safe_version}</span>
      <span class="badge">协议兼容 · 策略调度 · 流量容量 · 治理归档</span>
    </div>
  </div>
</header>
<main>
  <div class="grid">
    <div class="card">
      <h2>快速开始</h2>
      <p>这是一个 API 服务，根路径展示服务信息。业务接口（<code>/v1/**</code>）需要携带 API Key；
      本页、<code>/docs</code>、<code>/openapi.json</code>、健康与指标端点、注册接口为公开入口。</p>
      <div class="actions">
        <a class="btn primary" href="/docs">打开 Swagger 文档</a>
        <a class="btn" href="/openapi.json">OpenAPI</a>
        <a class="btn" href="/actuator/health">健康状态</a>
      </div>
    </div>
    <div class="card">
      <h2>鉴权方式</h2>
      <p>WorkBuddy 平台域名下请使用 <code>x-relay-api-key</code> 请求头
      （平台网关会处理 Authorization）；无法自定义请求头时可用查询参数
      <code>?key=&lt;Key&gt;</code>（其优先级高于被网关改写的其他头）；
      本地或自托管环境也可使用 <code>Authorization: Bearer &lt;Key&gt;</code>。</p>
      <pre><code>curl -H "x-relay-api-key: &lt;YOUR_API_KEY&gt;" \\
  "https://&lt;当前域名&gt;/v1/models?sharecode=&lt;分享码&gt;"</code></pre>
    </div>
    <div class="card">
      <h2>聊天调用示例</h2>
      <p>支持非流式 JSON 与 SSE 流式输出，自动选择可用模型并记录额度与切换审计。
      API 请求必须带 <code>sharecode</code>。</p>
      <pre><code>curl -H "x-relay-api-key: &lt;YOUR_API_KEY&gt;" \\
  -H "Content-Type: application/json" \\
  -d '{{"model":"auto","messages":[{{"role":"user","content":"你好"}}]}}' \\
  "https://&lt;当前域名&gt;/v1/chat/completions?sharecode=&lt;分享码&gt;"</code></pre>
    </div>
  </div>

  <div class="section card">
    <h2>分享与接入须知（必读）</h2>
    <div class="note">
      分享给他人时请发送带 <code>sharecode</code> 的完整分享链接（形如
      <code>https://&lt;当前域名&gt;/?sharecode=&lt;分享码&gt;</code>），不要只发域名；
      缺少分享码时平台会直接返回 403「链接不完整」，请求不会到达本服务。
      浏览器打开完整链接后可直接访问本页；在 WorkBuddy 平台域名下，<b>curl、SDK、WorkBuddy
      自定义模型等 API 请求</b>必须在每个请求 URL 中带上
      <code>sharecode=&lt;分享码&gt;</code>。
    </div>
    <div class="note" style="margin-top:12px">
      平台边缘 WAF 还可能拦截请求体中带攻击特征的片段（例如原始 HTML 脚本标签、SQL 注入片段等），
      命中时直接返回 403「WAF拦截页面」，请求不会到达本服务且应用侧无法关闭。
      遇到这种情况请清理对话上下文/请求内容后再试，或改用不受该 WAF 限制的部署域名。
    </div>
    <h2>1. 获取 API Key（可选）</h2>
    <p>可向分享者索取中转 Key，或自行注册获取（响应中的
    <code>apiKey</code> 即 Key，请妥善保管）：</p>
    <pre><code>curl -X POST "https://&lt;当前域名&gt;/v1/auth/register?sharecode=&lt;分享码&gt;" \\
  -H "Content-Type: application/json" \\
  -d '{{"username":"your_name","email":"you@example.com","password":"至少8位密码"}}'</code></pre>
    <h2>2. WorkBuddy 客户端自定义模型</h2>
    <p>模型 URL 必须同时包含 <code>key</code> 与 <code>sharecode</code>，
    <code>apiKey</code> 填同一个 Key：</p>
    <pre><code>https://&lt;当前域名&gt;/v1?key=&lt;你的Key&gt;&amp;sharecode=&lt;分享码&gt;</code></pre>
    <p>项目内 <code>scripts/configure_client_model.py</code> 可一键写入
    <code>models.json</code> 并自动备份（不打印密钥）；修改后请完全退出 WorkBuddy
    （含托盘）再重新打开。</p>
    <h2>3. 其他 API 客户端</h2>
    <p>把 <code>?sharecode=&lt;分享码&gt;</code> 加到每个接口 URL 上，并使用
    <code>x-relay-api-key</code> 或 <code>?key=</code> 传入 Key；浏览器已通过分享链接获得平台会话，
    但命令行/脚本每次仍需显式携带 <code>sharecode</code>。</p>
  </div>

  <div class="section card">
    <h2>常用端点</h2>
    <table>
      <thead><tr><th>方法</th><th>路径</th><th>说明</th></tr></thead>
      <tbody>
{rows}
      </tbody>
    </table>
  </div>

  <div class="section card">
    <h2>说明</h2>
    <div class="note">
      管理接口（<code>/v1/admin/**</code>）需要管理员 Key；密钥、口令与分享码不会在此页面展示。
      如需查看所有接口参数与在线调试，请打开 <a href="/docs">Swagger 文档</a>。
    </div>
  </div>
</main>
<footer>WorkBuddy Relay · Python / FastAPI · 本页面仅提供只读服务导航，不包含任何凭据</footer>
</body>
</html>
"""


@router.get("/", response_class=HTMLResponse)
def home(services: ServicesDep) -> HTMLResponse:
    return HTMLResponse(
        content=render_home(services.settings.version),
        headers={
            "Content-Security-Policy": HOME_CSP,
            "X-Content-Type-Options": "nosniff",
        },
    )
