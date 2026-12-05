/**
 * MCP Resources — on-demand documentation and compact template summaries
 * served at zero standing token cost.
 */
import { readFileSync, existsSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { ResourceTemplate } from '@modelcontextprotocol/sdk/server/mcp.js'

function findRepoRoot() {
  const starts = []
  if (import.meta.url?.startsWith('file:')) {
    starts.push(dirname(fileURLToPath(import.meta.url)))
  }
  starts.push(process.cwd())
  for (const start of starts) {
    let dir = start
    for (let i = 0; i < 8; i++) {
      if (existsSync(join(dir, 'schemas', 'element-catalog.json'))) return dir
      const parent = dirname(dir)
      if (parent === dir) break
      dir = parent
    }
  }
  return process.cwd()
}

const REPO_ROOT = findRepoRoot()

const ERROR_CODES_GUIDE = `# Report Studio API Error Codes & Recovery Guide

| Code | HTTP | Meaning & Recovery |
|---|---|---|
| \`UNAUTHORIZED\` | 401 | Missing/invalid Bearer PAT or OIDC token. Verify \`REPORT_STUDIO_TOKEN\` or \`Authorization: Bearer\` header. |
| \`INSUFFICIENT_SCOPE\` | 403 | PAT lacks the required scope (\`templates:read\`, \`templates:write\`, \`templates:delete\`, \`render:execute\`, \`responses:write\`, \`db:read\`, \`db:write\`). Admin routes (\`/api/v1/admin/*\`) are never accessible via PAT. |
| \`NOT_FOUND\` | 404 | Resource not found OR owned by another user (404 prevents template ID enumeration). Check template visibility/ownership. |
| \`VERSION_CONFLICT\` | 409 | Optimistic lock mismatch (\`expectedUpdatedAt\` / \`If-Match\`). Re-run \`template_inspect(action:"outline")\` and retry with the latest \`updatedAt\`. |
| \`VALIDATION_ERROR\` | 400 | Op, invariant, or schema validation failed. Check \`report-studio://guide/authoring-rules\` and \`report-studio://guide/element-catalog\`. |
| \`RATE_LIMITED\` | 429 | Request throttled (e.g. render-preview 10 req/10s, evaluate 10 req/10s, bindings 3 req/10s). Wait briefly and retry. |
| \`TIMEOUT\` | 504 | PDF or preview generation exceeded the 30s limit. Simplify template or reduce data size. |
`

function readRepoFileSafe(relativePath, fallback) {
  try {
    return readFileSync(join(REPO_ROOT, relativePath), 'utf8')
  } catch {
    return fallback
  }
}

export function registerResources(server, api) {
  server.resource(
    'authoring-rules',
    'report-studio://guide/authoring-rules',
    {
      description: 'Report Studio template authoring invariants and best practices',
      mimeType: 'text/markdown',
    },
    async (uri) => ({
      contents: [
        {
          uri: uri.href,
          mimeType: 'text/markdown',
          text: readRepoFileSafe(
            '.claude/skills/report-studio/references/authoring-rules.md',
            '1. Place elements in page.sections[].elements (never page.elements).\n' +
              '2. Schema paths must be <= 2 levels (dataKey.fieldKey).\n' +
              '3. Use only the 24 element types in schemas/element-catalog.json.\n' +
              '4. Avoid unknown keys on schema groups/fields.\n',
          ),
        },
      ],
    }),
  )

  server.resource(
    'element-catalog',
    'report-studio://guide/element-catalog',
    {
      description: 'Machine-readable catalog of all 24 Report Studio element types, required fields, enums, and minimal examples',
      mimeType: 'application/json',
    },
    async (uri) => ({
      contents: [
        {
          uri: uri.href,
          mimeType: 'application/json',
          text: readRepoFileSafe('schemas/element-catalog.json', '{"elements":[]}'),
        },
      ],
    }),
  )

  server.resource(
    'error-codes',
    'report-studio://guide/error-codes',
    {
      description: 'Server error codes and deterministic recovery steps',
      mimeType: 'text/markdown',
    },
    async (uri) => ({
      contents: [
        {
          uri: uri.href,
          mimeType: 'text/markdown',
          text: ERROR_CODES_GUIDE,
        },
      ],
    }),
  )

  server.resource(
    'template-summary',
    new ResourceTemplate('report-studio://templates/{id}/summary', { list: undefined }),
    {
      description: 'Low-token structural summary for a specific Report Studio template',
      mimeType: 'application/json',
    },
    async (uri, { id }) => {
      const outline = await api.requestJson(
        'GET',
        `/api/v2/templates/${encodeURIComponent(String(id))}/outline`,
      )
      const summary = {
        id: outline.id,
        name: outline.name,
        visibility: outline.visibility,
        updatedAt: outline.updatedAt,
        paper: outline.paper,
        pages: outline.pages,
        elements: outline.elements,
        schema: outline.schema,
        rules: outline.rules,
        outputVariants: outline.outputVariants,
        strayPageElements: outline.strayPageElements,
      }
      return {
        contents: [
          {
            uri: uri.href,
            mimeType: 'application/json',
            text: JSON.stringify(summary, null, 2),
          },
        ],
      }
    },
  )
}
