#!/usr/bin/env node
/**
 * Shared-server Streamable HTTP MCP entrypoint for multi-user / team deployments.
 *
 * Security model:
 *   - Every POST /mcp request MUST supply `Authorization: Bearer <PAT or OIDC JWT>`.
 *   - The server NEVER stores or falls back to any server-wide credential.
 *   - Each request runs on an isolated stateless McpServer + StreamableHTTPServerTransport
 *     bound strictly to that request's Bearer token (zero cross-user leakage).
 *
 * Environment variables / flags:
 *   REPORT_STUDIO_URL  Backend base URL (default: http://localhost:8080)
 *   MCP_PORT / --port  Listen port (default: 3100)
 *   MCP_HOST / --host  Bind address (default: 127.0.0.1)
 *   MCP_TIERS / --tiers Comma-separated tiers (default: read,write)
 */
import http from 'node:http'
import { fileURLToPath } from 'node:url'
import { StreamableHTTPServerTransport } from '@modelcontextprotocol/sdk/server/streamableHttp.js'
import { createReportStudioMcpServer, MCP_SERVER_NAME, MCP_SERVER_VERSION } from './server.mjs'
import { parseCliFlags, parseTiers } from './tiers.mjs'

const MAX_BODY_BYTES = 2 * 1024 * 1024 // 2 MB

function sendJson(res, status, body) {
  const json = JSON.stringify(body)
  res.writeHead(status, {
    'Content-Type': 'application/json',
    'Cache-Control': 'no-store',
  })
  res.end(json)
}

function extractBearerToken(req) {
  const header = req.headers.authorization || req.headers.Authorization
  if (typeof header !== 'string' || !header.startsWith('Bearer ')) return null
  const token = header.slice('Bearer '.length).trim()
  return token || null
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = []
    let bytes = 0
    req.on('data', (chunk) => {
      bytes += chunk.length
      if (bytes > MAX_BODY_BYTES) {
        reject(Object.assign(new Error('Request body too large'), { status: 413 }))
        req.destroy()
        return
      }
      chunks.push(chunk)
    })
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8').trim()
      if (!raw) return resolve(undefined)
      try {
        resolve(JSON.parse(raw))
      } catch {
        reject(Object.assign(new Error('Invalid JSON body'), { status: 400 }))
      }
    })
    req.on('error', reject)
  })
}

export function createMcpHttpHandler({
  baseUrl = process.env.REPORT_STUDIO_URL || 'http://localhost:8080',
  tiers = parseTiers(process.env.MCP_TIERS),
  fetchImpl = globalThis.fetch,
} = {}) {
  const tierSet = tiers instanceof Set ? tiers : parseTiers(tiers)

  return async function handleHttpRequest(req, res) {
    const urlPath = (req.url || '/').split('?')[0]

    if (req.method === 'GET' && urlPath === '/health') {
      return sendJson(res, 200, {
        status: 'ok',
        name: MCP_SERVER_NAME,
        version: MCP_SERVER_VERSION,
        transport: 'streamable-http',
        tiers: [...tierSet],
      })
    }

    if (urlPath !== '/mcp') {
      return sendJson(res, 404, { error: 'Not found' })
    }

    if (req.method !== 'POST') {
      res.writeHead(405, { Allow: 'POST', 'Content-Type': 'application/json' })
      res.end(
        JSON.stringify({
          jsonrpc: '2.0',
          error: { code: -32000, message: 'Method not allowed (stateless Streamable HTTP accepts POST /mcp)' },
          id: null,
        }),
      )
      return
    }

    const token = extractBearerToken(req)
    if (!token) {
      res.writeHead(401, {
        'WWW-Authenticate': 'Bearer realm="report-studio-mcp"',
        'Content-Type': 'application/json',
      })
      res.end(
        JSON.stringify({
          jsonrpc: '2.0',
          error: { code: -32001, message: 'Authorization: Bearer <token> header is required' },
          id: null,
        }),
      )
      return
    }

    let body
    try {
      body = await readJsonBody(req)
    } catch (err) {
      return sendJson(res, err.status || 400, {
        jsonrpc: '2.0',
        error: { code: -32700, message: err.message },
        id: null,
      })
    }

    const server = createReportStudioMcpServer({
      baseUrl,
      token,
      tiers: tierSet,
      fetchImpl,
    })
    const transport = new StreamableHTTPServerTransport({
      sessionIdGenerator: undefined,
    })

    res.on('close', () => {
      void transport.close()
      void server.close()
    })

    try {
      await server.connect(transport)
      await transport.handleRequest(req, res, body)
    } catch (err) {
      if (!res.headersSent) {
        sendJson(res, 500, {
          jsonrpc: '2.0',
          error: { code: -32603, message: err?.message || 'Internal MCP server error' },
          id: null,
        })
      }
    }
  }
}

export function startMcpHttpServer({
  port = Number(process.env.MCP_PORT || 3100),
  host = process.env.MCP_HOST || '127.0.0.1',
  baseUrl = process.env.REPORT_STUDIO_URL || 'http://localhost:8080',
  tiers = parseTiers(process.env.MCP_TIERS),
  fetchImpl = globalThis.fetch,
} = {}) {
  const handler = createMcpHttpHandler({ baseUrl, tiers, fetchImpl })
  const server = http.createServer(handler)
  return new Promise((resolve, reject) => {
    server.once('error', reject)
    server.listen(port, host, () => {
      const addr = server.address()
      resolve({ server, port: typeof addr === 'object' && addr ? addr.port : port, host })
    })
  })
}

const isMain =
  process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]

if (isMain) {
  const flags = parseCliFlags(process.argv.slice(2))
  const port = Number(flags.port || process.env.MCP_PORT || 3100)
  const host = String(flags.host || process.env.MCP_HOST || '127.0.0.1')
  const baseUrl = String(flags.url || process.env.REPORT_STUDIO_URL || 'http://localhost:8080')
  const tiers = parseTiers(typeof flags.tiers === 'string' ? flags.tiers : process.env.MCP_TIERS)

  startMcpHttpServer({ port, host, baseUrl, tiers })
    .then(({ port: boundPort }) => {
      process.stderr.write(
        `[report-studio-mcp] Streamable HTTP listening on http://${host}:${boundPort}/mcp (backend=${baseUrl}, tiers=${[...tiers].join(',')})\n`,
      )
    })
    .catch((err) => {
      process.stderr.write(`[report-studio-mcp] fatal: ${err?.stack || err}\n`)
      process.exit(1)
    })
}
