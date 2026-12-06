#!/usr/bin/env node
/**
 * Local stdio MCP server entrypoint for Claude Desktop, Cursor, and Claude Code.
 *
 * Environment variables:
 *   REPORT_STUDIO_URL    Backend base URL (default: http://localhost:8080)
 *   REPORT_STUDIO_TOKEN  Personal Access Token (fallback: ~/.report-studio/token)
 *   MCP_TIERS            Comma-separated permission tiers (default: read,write)
 *
 * CLI flags:
 *   --url <baseUrl>
 *   --tiers <read,write[,destructive]>
 */
import { readFileSync, existsSync } from 'node:fs'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { StdioServerTransport } from '@modelcontextprotocol/sdk/server/stdio.js'
import { createReportStudioMcpServer } from './server.mjs'
import { parseCliFlags, parseTiers } from './tiers.mjs'

function resolveLocalToken() {
  if (process.env.REPORT_STUDIO_TOKEN) return process.env.REPORT_STUDIO_TOKEN.trim()
  const home = process.env.REPORT_STUDIO_HOME || join(homedir(), '.report-studio')
  const tokenFile = join(home, 'token')
  if (existsSync(tokenFile)) {
    const t = readFileSync(tokenFile, 'utf8').trim()
    if (t) return t
  }
  return ''
}

async function main() {
  const flags = parseCliFlags(process.argv.slice(2))
  const baseUrl = String(flags.url || process.env.REPORT_STUDIO_URL || 'http://localhost:8080')
  const tiers = parseTiers(typeof flags.tiers === 'string' ? flags.tiers : process.env.MCP_TIERS)
  const token = resolveLocalToken()

  if (!token) {
    process.stderr.write(
      '[report-studio-mcp] Warning: REPORT_STUDIO_TOKEN is not set and ~/.report-studio/token was not found. Authenticated requests will fail with 401.\n',
    )
  }

  const server = createReportStudioMcpServer({ baseUrl, token, tiers })
  const transport = new StdioServerTransport()
  await server.connect(transport)
  process.stderr.write(
    `[report-studio-mcp] stdio transport ready (backend=${baseUrl}, tiers=${[...tiers].join(',')})\n`,
  )
}

main().catch((err) => {
  process.stderr.write(`[report-studio-mcp] fatal: ${err?.stack || err}\n`)
  process.exit(1)
})
