/**
 * Per-request HTTP client for the Report Studio REST API used by @report-studio/mcp.
 *
 * Always authenticates via `Authorization: Bearer <token>` so CSRF protection is
 * bypassed cleanly on headless requests and per-user credentials stay isolated
 * in Streamable HTTP deployments.
 */

const RETRYABLE_DELAYS_MS = [300, 800, 1500]

const ERROR_HINTS = {
  NOT_FOUND:
    'Template or resource was not found (the server also returns 404 for non-owners to prevent ID enumeration).',
  VERSION_CONFLICT:
    'The template changed since your last outline. Call template_inspect(action:"outline") and retry with the new updatedAt.',
  INSUFFICIENT_SCOPE:
    'This Personal Access Token lacks the required scope. Issue a token with the needed scope in Settings -> API Tokens.',
  VALIDATION_ERROR:
    'Check authoring rules (report-studio://guide/authoring-rules) and element catalog (report-studio://guide/element-catalog).',
  RATE_LIMITED:
    'Rate limit exceeded; retry shortly.',
  UNAUTHORIZED:
    'Authentication failed. Verify REPORT_STUDIO_TOKEN (stdio) or Authorization: Bearer header (Streamable HTTP).',
}

export class ReportStudioApiError extends Error {
  constructor(status, code, message, correlationId = null) {
    const hint = ERROR_HINTS[code]
    const full = `[HTTP ${status} ${code}] ${message}${hint ? `\nHint: ${hint}` : ''}${correlationId ? `\n(correlationId: ${correlationId})` : ''}`
    super(full)
    this.name = 'ReportStudioApiError'
    this.status = status
    this.code = code
    this.serverMessage = message
    this.correlationId = correlationId
  }
}

export function createApiClient({ baseUrl, token, fetchImpl = globalThis.fetch }) {
  const normalizedBase = String(baseUrl || 'http://localhost:8080').replace(/\/+$/, '')

  async function rawFetch(method, path, { body, headers = {}, retries = 2 } = {}) {
    const url = `${normalizedBase}${path.startsWith('/') ? path : `/${path}`}`
    const reqHeaders = {
      Accept: 'application/json',
      ...headers,
    }
    if (token) {
      reqHeaders.Authorization = `Bearer ${token}`
    }
    let payload
    if (body !== undefined) {
      reqHeaders['Content-Type'] = 'application/json'
      payload = typeof body === 'string' ? body : JSON.stringify(body)
    }

    let lastRes
    for (let attempt = 0; attempt <= retries; attempt++) {
      const res = await fetchImpl(url, { method, headers: reqHeaders, body: payload })
      lastRes = res
      if (res.status === 429 && attempt < retries) {
        const delay = RETRYABLE_DELAYS_MS[attempt] ?? 1000
        await new Promise((r) => setTimeout(r, delay))
        continue
      }
      break
    }

    if (!lastRes.ok) {
      let code = `HTTP_${lastRes.status}`
      let message = lastRes.statusText || 'Request failed'
      let correlationId = null
      try {
        const text = await lastRes.text()
        if (text) {
          const parsed = JSON.parse(text)
          code = parsed.code || code
          message = parsed.error || parsed.message || message
          correlationId = parsed.correlationId || null
        }
      } catch {
        // non-JSON error body
      }
      throw new ReportStudioApiError(lastRes.status, code, message, correlationId)
    }

    return lastRes
  }

  async function requestJson(method, path, options = {}) {
    const res = await rawFetch(method, path, options)
    if (res.status === 204) return null
    const text = await res.text()
    if (!text) return null
    return JSON.parse(text)
  }

  async function requestBinary(method, path, options = {}) {
    const res = await rawFetch(method, path, {
      ...options,
      headers: { Accept: '*/*', ...(options.headers || {}) },
    })
    const buf = Buffer.from(await res.arrayBuffer())
    return {
      buffer: buf,
      contentType: res.headers.get('content-type') || 'application/octet-stream',
      headers: res.headers,
    }
  }

  return {
    baseUrl: normalizedBase,
    requestJson,
    requestBinary,
  }
}
