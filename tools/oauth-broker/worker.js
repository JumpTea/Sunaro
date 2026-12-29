// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
// The device chooses a connector, never an upstream URL, client ID or secret.
const google = ["GOOGLE", "https://oauth2.googleapis.com/token"]
const providers = new Map([
  ["google-gmail", google],
  ["google-calendar", google],
  ["google-drive", google],
  ["feishu", ["FEISHU", "https://accounts.feishu.cn/oauth/v3/token"]],
  ["dingtalk", ["DINGTALK", "https://api.dingtalk.com/v1.0/oauth2/userAccessToken"]],
  ["slack", ["SLACK", "https://slack.com/api/oauth.v2.access"]],
  ["notion", ["NOTION", "https://api.notion.com/v1/oauth/token"]]
])

function reply(status, body) {
  return Response.json(body, {
    status, headers: { "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" }
  })
}

function allowedRedirect(uri) {
  if (uri === "sunaro://oauth/callback") return true
  if (typeof uri !== "string") return false
  const match = /^http:\/\/127\.0\.0\.1:([1-9]\d{3,4})\/oauth\/callback$/.exec(uri)
  return match !== null && Number(match[1]) <= 65535
}

function printable(value, limit) {
  return typeof value === "string" && value.length <= limit && /^[!-~]+$/.test(value)
}

async function readJson(message, limit) {
  const reader = message.body.getReader()
  const decoder = new TextDecoder("utf-8", { fatal: true })
  let text = ""
  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    limit -= value.byteLength
    if (limit < 0) {
      await reader.cancel()
      throw new Error("size")
    }
    text += decoder.decode(value, { stream: true })
  }
  return JSON.parse(text + decoder.decode())
}

function upstream(name, id, secret, input, refresh) {
  const headers = { "Content-Type": "application/json", Accept: "application/json" }
  const fields = refresh ? { refresh_token: input.refresh_token }
    : { code: input.code, redirect_uri: input.redirect_uri }
  fields.grant_type = input.grant_type
  if (name === "DINGTALK") {
    const payload = { clientId: id, clientSecret: secret, grantType: input.grant_type }
    if (refresh) payload.refreshToken = input.refresh_token
    else payload.code = input.code
    return { headers, body: JSON.stringify(payload) }
  }
  if (name === "NOTION") {
    headers.Authorization = "Basic " + btoa(id + ":" + secret)
    return { headers, body: JSON.stringify(fields) }
  }
  fields.client_id = id
  // Slack PKCE uses the verifier for exchange and client ID for rotating user tokens.
  if (name !== "SLACK") fields.client_secret = secret
  if (!refresh) fields.code_verifier = input.code_verifier
  if (name === "FEISHU") return { headers, body: JSON.stringify(fields) }
  headers["Content-Type"] = "application/x-www-form-urlencoded"
  return { headers, body: new URLSearchParams(fields) }
}

function normalize(name, data, refresh) {
  const token = name === "SLACK" ? (data.authed_user ?? (refresh ? data : null)) : data
  const access = token?.access_token ?? token?.accessToken
  if (!printable(access, 8192) || token.token_type === "bot") return null
  const result = { access_token: access, token_type: "Bearer" }
  const rotation = token.refresh_token ?? token.refreshToken
  if (rotation != null) {
    if (!printable(rotation, 8192)) return null
    result.refresh_token = rotation
  }
  const seconds = token.expires_in ?? token.expireIn
  if (seconds != null) {
    if (!Number.isSafeInteger(Number(seconds)) || Number(seconds) <= 0) return null
    result.expires_in = Number(seconds)
  }
  if (typeof token.scope === "string") result.scope = token.scope
  if (Number.isSafeInteger(token.refresh_token_expires_in)) {
    result.refresh_token_expires_in = token.refresh_token_expires_in
  }
  return result
}

export default {
  async fetch(request, env) {
    const { pathname, search } = new URL(request.url)
    const invalid = () => reply(400, { error: "invalid_request" })
    if (search) return invalid()
    if (pathname === "/health" && request.method === "GET") return reply(200, { ok: true })
    const refresh = pathname === "/oauth/refresh"
    if (!refresh && pathname !== "/oauth/token") return reply(404, { error: "not_found" })
    if (request.method !== "POST") return reply(405, { error: "method_not_allowed" })
    if (request.headers.get("Content-Type")?.split(";")[0].trim() !== "application/json") return invalid()
    const input = await readJson(request, 16384).catch(() => null)
    const provider = providers.get(input?.connector_id)
    if (!provider || input.grant_type !== (refresh ? "refresh_token" : "authorization_code")) return invalid()
    const [name, endpoint] = provider
    const pkce = name !== "DINGTALK" && name !== "NOTION"
    const keys = refresh ? ["refresh_token"] : ["code", "redirect_uri", ...(pkce ? ["code_verifier"] : [])]
    if (Object.keys(input).some(k => !["connector_id", "grant_type", ...keys].includes(k))) return invalid()
    if (refresh) {
      if (!printable(input.refresh_token, 8192)) return invalid()
    } else {
      if (!allowedRedirect(input.redirect_uri) || !printable(input.code, 4096)) return invalid()
      if (pkce && (typeof input.code_verifier !== "string" ||
          !/^[A-Za-z0-9._~-]{43,128}$/.test(input.code_verifier))) return invalid()
    }
    const id = env[name + "_CLIENT_ID"]
    const secret = env[name + "_CLIENT_SECRET"]
    if (!id || (name !== "SLACK" && !secret)) return reply(503, { error: "not_configured" })
    try {
      const response = await fetch(endpoint, {
        method: "POST", redirect: "error", signal: AbortSignal.timeout(15000),
        ...upstream(name, id, secret, input, refresh)
      })
      const data = await readJson(response, 65536)
      if (data.error === "invalid_grant" || data.error === "invalid_refresh_token") {
        return reply(400, { error: "invalid_grant" })
      }
      if (response.ok && !data.error && data.ok !== false && !data.code) {
        const tokens = normalize(name, data, refresh)
        if (tokens) return reply(200, tokens)
      }
    } catch {
      // No upstream bodies, URLs, exceptions or credentials in diagnostics.
    }
    return reply(502, { error: "provider_error" })
  }
}
