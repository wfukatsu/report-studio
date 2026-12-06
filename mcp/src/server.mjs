/**
 * Core MCP Server factory shared by both local stdio and shared Streamable HTTP transports.
 */
import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js'
import { createApiClient } from './client.mjs'
import { parseTiers } from './tiers.mjs'
import { registerResources } from './resources.mjs'
import { registerTemplateTools } from './tools/templates.mjs'
import { registerOperationalTools } from './tools/operations.mjs'

export const MCP_SERVER_NAME = 'report-studio'
export const MCP_SERVER_VERSION = '1.2.0'

export function createReportStudioMcpServer({
  baseUrl = process.env.REPORT_STUDIO_URL || 'http://localhost:8080',
  token,
  tiers = parseTiers(process.env.MCP_TIERS),
  fetchImpl = globalThis.fetch,
} = {}) {
  const tierSet = tiers instanceof Set ? tiers : parseTiers(tiers)
  const api = createApiClient({ baseUrl, token, fetchImpl })
  const handleCache = new Map()

  const server = new McpServer({
    name: MCP_SERVER_NAME,
    version: MCP_SERVER_VERSION,
  })

  registerResources(server, api)
  registerTemplateTools(server, api, { tiers: tierSet, handleCache })
  registerOperationalTools(server, api, { tiers: tierSet })

  return server
}
