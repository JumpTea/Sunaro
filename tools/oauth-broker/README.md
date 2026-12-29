<!-- Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b). -->
# Sunaro OAuth broker

## 三步部署

1. 在服务商后台创建允许所选回调的应用，登记 `http://127.0.0.1:43821/oauth/callback` 或 `sunaro://oauth/callback`。在本目录将 `wrangler.toml.example` 复制为 `wrangler.toml`，设置唯一的 Worker 名称，运行 `npx wrangler login` 和 `npx wrangler deploy`。未配置的服务会拒绝请求。
2. 使用 `npx wrangler secret put FEISHU_CLIENT_ID` 和 `npx wrangler secret put FEISHU_CLIENT_SECRET` 逐个交互录入，每个服务按下表替换前缀。在后台按需启用所需读写权限和刷新令牌。钉钉登录只请求 `openid corpid`，业务权限由组织管理员开通。每次外部写入操作仍需在前台单独批准。
3. 检查 `GET /health` 返回 `{"ok":true}`。在 Sunaro 连接详情中填写相同的公开 Client ID 和可信 HTTPS 代理根地址，保存后点「连接」。也可在本机被忽略的 `local.properties` 填写下表公开项和 `OAUTH_BROKER_URL` 后重新构建。公开默认值会包含在 APK 中，密钥只放在 Worker Secrets。

## Deploy in three steps

1. Register a client that permits the selected redirect, either `http://127.0.0.1:43821/oauth/callback` or `sunaro://oauth/callback`. In this directory copy `wrangler.toml.example` to `wrangler.toml`, choose a unique Worker name, then run `npx wrangler login` and `npx wrangler deploy`. Unconfigured providers reject requests.
2. Run `npx wrangler secret put FEISHU_CLIENT_ID` and `npx wrangler secret put FEISHU_CLIENT_SECRET` interactively. Substitute each enabled prefix below. Enable needed read/write scopes and refresh access as needed. DingTalk login requests only `openid corpid`. Tenant administrators provision business permissions. Each external write still requires foreground approval.
3. Check that `GET /health` returns `{"ok":true}`. Save the matching public Client ID and trusted HTTPS broker base URL in the connector details, then tap Connect. For built-in defaults, rebuild using the public fields below and `OAUTH_BROKER_URL` in ignored `local.properties`. Public defaults ship in the APK. Put secrets only in Worker Secrets.

| Connector | Worker prefix | Android public ID |
| --- | --- | --- |
| feishu | FEISHU | OAUTH_FEISHU_CLIENT_ID |
| dingtalk | DINGTALK | OAUTH_DINGTALK_CLIENT_ID |
| google-gmail, google-calendar, google-drive | GOOGLE | OAUTH_GOOGLE_CLIENT_ID |
| slack | SLACK | 应用内填写 / In app |
| notion | NOTION | 应用内填写 / In app |

## 回调与信任边界 / Redirects and trust

- 默认回环端口被占用时会改用临时端口。仅当服务商和客户端类型接受该地址时才能完成授权。要求固定端口时请释放端口后重试。Google 的 Android 类型客户端不支持此回环流程。Slack 需要启用 PKCE 并允许对应回调，仅配置 SLACK_CLIENT_ID。若服务商仅允许 HTTPS 回调，需要独立的 HTTPS 回调服务，本模板只负责令牌交换和刷新。
- An occupied loopback port triggers an ephemeral port. The provider and client type must permit the actual redirect. Free the preferred port and retry for exact matches. Google Android clients disallow loopback. Enable Slack PKCE and verify redirect support. Configure only SLACK_CLIENT_ID for Slack. Providers requiring HTTPS callbacks need a separate HTTPS receiver.
- `POST /oauth/token` takes JSON fields `connector_id`, `grant_type=authorization_code`, `code`, `redirect_uri` and `code_verifier` for PKCE. `POST /oauth/refresh` takes `connector_id`, `grant_type=refresh_token` and `refresh_token`. Responses contain token fields only. Health does not check credentials.
- 代理能看到令牌。请仅使用自己信任的部署，关闭请求记录，在边缘设置限流，并限制非 PKCE 服务的访问。无状态代理无法验证请求是否来自官方应用。不要提交本机配置或凭据。
- The broker sees tokens. Trust its operator, disable request logging, rate limit at the edge and restrict access to non-PKCE providers. This stateless broker cannot authenticate an app installation. Keep local configuration and credentials out of Git.
