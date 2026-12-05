// @vitest-environment node
/**
 * Contract and integration tests for @report-studio/mcp (stdio core + Streamable HTTP).
 */
import { describe, it, expect, afterEach } from 'vitest'
import { Client } from '@modelcontextprotocol/sdk/client/index.js'
import { InMemoryTransport } from '@modelcontextprotocol/sdk/inMemory.js'
import { createReportStudioMcpServer } from './server.mjs'
import { startMcpHttpServer } from './http.mjs'
import { parseTiers } from './tiers.mjs'

function mockResponse(status, body, headers = {}) {
  const isBuf = Buffer.isBuffer(body)
  const raw = isBuf ? body : typeof body === 'string' ? body : JSON.stringify(body)
  const h = new Headers({
    'content-type': isBuf ? 'image/jpeg' : 'application/json',
    ...headers,
  })
  return {
    ok: status >= 200 && status < 300,
    status,
    statusText: status === 200 ? 'OK' : 'Error',
    headers: h,
    async text() {
      return isBuf ? raw.toString('utf8') : raw
    },
    async arrayBuffer() {
      const b = isBuf ? raw : Buffer.from(raw, 'utf8')
      return b.buffer.slice(b.byteOffset, b.byteOffset + b.byteLength)
    },
  }
}

async function connectInMemory(options) {
  const server = createReportStudioMcpServer(options)
  const client = new Client({ name: 'test-client', version: '1.0.0' })
  const [clientTransport, serverTransport] = InMemoryTransport.createLinkedPair()
  await Promise.all([server.connect(serverTransport), client.connect(clientTransport)])
  return {
    server,
    client,
    async close() {
      await client.close()
      await server.close()
    },
  }
}

describe('parseTiers', () => {
  it('defaults to read,write and rejects unknown tiers', () => {
    expect([...parseTiers('')]).toEqual(['read', 'write'])
    expect([...parseTiers('read,destructive')]).toEqual(['read', 'destructive'])
    expect(() => parseTiers('admin')).toThrow(/Invalid tier/)
  })
})

describe('MCP Server — tier gating, tools, handles & image preview', () => {
  const cleanups = []
  afterEach(async () => {
    while (cleanups.length) await cleanups.pop()()
  })

  it('default tiers (read,write) expose 8 tools, hide template_delete, and never expose admin', async () => {
    const conn = await connectInMemory({
      baseUrl: 'http://rs.test',
      token: 'rpat_test',
      fetchImpl: async () => mockResponse(200, {}),
    })
    cleanups.push(() => conn.close())

    const { tools } = await conn.client.listTools()
    const names = tools.map((t) => t.name).sort()
    expect(names).toEqual([
      'batch_jobs',
      'master_data',
      'responses_manage',
      'scalardb_data',
      'template_diagnose',
      'template_inspect',
      'template_mutate',
      'template_render',
    ])
    expect(names).not.toContain('template_delete')
    expect(names.some((n) => n.includes('admin'))).toBe(false)
  })

  it('destructive tier exposes template_delete and enforces confirmTemplateId match', async () => {
    const calls = []
    const conn = await connectInMemory({
      baseUrl: 'http://rs.test',
      token: 'rpat_test',
      tiers: 'read,write,destructive',
      fetchImpl: async (url, init) => {
        calls.push({ url, method: init.method })
        return mockResponse(204, '')
      },
    })
    cleanups.push(() => conn.close())

    const { tools } = await conn.client.listTools()
    expect(tools.map((t) => t.name)).toContain('template_delete')

    const mismatch = await conn.client.callTool({
      name: 'template_delete',
      arguments: { templateId: 't1', confirmTemplateId: 'wrong' },
    })
    expect(mismatch.isError).toBe(true)
    expect(calls).toHaveLength(0)

    const ok = await conn.client.callTool({
      name: 'template_delete',
      arguments: { templateId: 't1', confirmTemplateId: 't1' },
    })
    expect(ok.isError).toBeFalsy()
    expect(calls).toEqual([{ url: 'http://rs.test/api/v2/templates/t1', method: 'DELETE' }])
  })

  it('resolves cached outline short handles (e1) when calling edit_ops and forwards optimistic lock', async () => {
    const calls = []
    const conn = await connectInMemory({
      baseUrl: 'http://rs.test',
      token: 'rpat_editor',
      fetchImpl: async (url, init) => {
        calls.push({ url, method: init.method, auth: init.headers.Authorization, body: init.body ? JSON.parse(init.body) : null })
        if (url.endsWith('/outline')) {
          return mockResponse(200, {
            id: 't1',
            name: '請求書',
            pageCount: 1,
            updatedAt: '2026-12-05T08:00:00Z',
            elements: { total: 1 },
            handleMap: { e1: 'uuid-elem-1' },
            groups: [
              {
                pageIndex: 0,
                sectionIndex: 0,
                sectionId: 'sec-1',
                sectionType: 'body',
                entries: [
                  { handle: 'e1', id: 'uuid-elem-1', type: 'text', rect: '10,10,50,8', bind: '-', name: 'Title' },
                ],
              },
            ],
          })
        }
        if (url.endsWith('/ops')) {
          return mockResponse(200, {
            id: 't1',
            updatedAt: '2026-12-05T08:05:00Z',
            snapshotVersionId: 'ver-1',
            applied: [{ op: 'moveElement', elementId: 'uuid-elem-1', summary: '~ uuid-ele rect -> 25,30,50,8' }],
            warnings: [],
            dryRun: false,
          })
        }
        return mockResponse(404, { error: 'Not found', code: 'NOT_FOUND' })
      },
    })
    cleanups.push(() => conn.close())

    const outlineRes = await conn.client.callTool({
      name: 'template_inspect',
      arguments: { action: 'outline', templateId: 't1' },
    })
    expect(outlineRes.isError).toBeFalsy()
    expect(outlineRes.content[0].text).toContain('e1\ttext')

    const editRes = await conn.client.callTool({
      name: 'template_mutate',
      arguments: {
        action: 'edit_ops',
        templateId: 't1',
        ops: [{ op: 'moveElement', elementId: 'e1', x: 25, y: 30 }],
      },
    })
    expect(editRes.isError).toBeFalsy()
    expect(calls[1].method).toBe('PATCH')
    expect(calls[1].auth).toBe('Bearer rpat_editor')
    expect(calls[1].body.expectedUpdatedAt).toBe('2026-12-05T08:00:00Z')
    expect(calls[1].body.ops[0].elementId).toBe('uuid-elem-1')
  })

  it('template_render(preview_image) returns native MCP ImageContent plus metadata text', async () => {
    const fakeJpeg = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10])
    const conn = await connectInMemory({
      baseUrl: 'http://rs.test',
      token: 'rpat_reader',
      fetchImpl: async (url, init) => {
        expect(url).toBe('http://rs.test/api/v2/templates/t1/render-preview')
        expect(JSON.parse(init.body)).toEqual({
          data: { customer: { name: 'ACME' } },
          variantId: 'v-mask',
          page: 1,
          dpi: 150,
          format: 'jpeg',
        })
        return mockResponse(200, fakeJpeg, {
          'content-type': 'image/jpeg',
          'x-total-pages': '2',
          'x-page-number': '1',
          'x-pdf-bytes': '12450',
        })
      },
    })
    cleanups.push(() => conn.close())

    const res = await conn.client.callTool({
      name: 'template_render',
      arguments: {
        action: 'preview_image',
        templateId: 't1',
        data: { customer: { name: 'ACME' } },
        variantId: 'v-mask',
      },
    })
    expect(res.isError).toBeFalsy()
    expect(res.content[0]).toEqual({
      type: 'image',
      data: fakeJpeg.toString('base64'),
      mimeType: 'image/jpeg',
    })
    const meta = JSON.parse(res.content[1].text)
    expect(meta.totalPages).toBe(2)
    expect(meta.pdfBytes).toBe(12450)
  })

  it('serves MCP resources (element-catalog, authoring-rules, error-codes, template summary)', async () => {
    const conn = await connectInMemory({
      baseUrl: 'http://rs.test',
      token: 'rpat_reader',
      fetchImpl: async () =>
        mockResponse(200, {
          id: 't1',
          name: '見積書',
          visibility: 'private',
          updatedAt: '2026-12-05T08:00:00Z',
          paper: 'A4P',
          pages: [],
          elements: { total: 0 },
          schema: [],
          rules: { calculation: 0, validation: 0 },
          outputVariants: [],
          strayPageElements: [],
        }),
    })
    cleanups.push(() => conn.close())

    const catalog = await conn.client.readResource({ uri: 'report-studio://guide/element-catalog' })
    const parsedCatalog = JSON.parse(catalog.contents[0].text)
    expect(parsedCatalog.elementCount).toBe(24)

    const summary = await conn.client.readResource({ uri: 'report-studio://templates/t1/summary' })
    expect(JSON.parse(summary.contents[0].text).name).toBe('見積書')
  })

  it('blocks scalardb_data write actions when destructive tier is disabled and surfaces INSUFFICIENT_SCOPE hint', async () => {
    const conn = await connectInMemory({
      baseUrl: 'http://rs.test',
      token: 'rpat_ro',
      tiers: 'read,write',
      fetchImpl: async () =>
        mockResponse(403, { error: 'Token lacks required scope: templates:write', code: 'INSUFFICIENT_SCOPE' }),
    })
    cleanups.push(() => conn.close())

    const blocked = await conn.client.callTool({
      name: 'scalardb_data',
      arguments: { action: 'delete', namespace: 'demo', table: 'items', payload: { id: '1' } },
    })
    expect(blocked.isError).toBe(true)
    expect(blocked.content[0].text).toContain('destructive')

    const scopeErr = await conn.client.callTool({
      name: 'template_mutate',
      arguments: { action: 'create', name: 'Denied' },
    })
    expect(scopeErr.isError).toBe(true)
    expect(scopeErr.content[0].text).toContain('INSUFFICIENT_SCOPE')
    expect(scopeErr.content[0].text).toContain('Hint:')
  })
})

describe('Streamable HTTP transport — per-request Bearer isolation', () => {
  let httpServer = null

  afterEach(async () => {
    if (httpServer) {
      await new Promise((resolve) => httpServer.close(resolve))
      httpServer = null
    }
  })

  it('enforces Bearer auth, serves /health, rejects GET /mcp, and isolates tokens per request', async () => {
    const seenAuth = []
    const started = await startMcpHttpServer({
      port: 0,
      host: '127.0.0.1',
      baseUrl: 'http://rs.internal',
      tiers: 'read,write',
      fetchImpl: async (_url, init) => {
        seenAuth.push(init.headers.Authorization)
        return mockResponse(200, { items: [{ id: 't1', name: 'Test' }], total: 1 })
      },
    })
    httpServer = started.server
    const endpoint = `http://127.0.0.1:${started.port}`

    // 1. Health endpoint
    const health = await fetch(`${endpoint}/health`)
    expect(health.status).toBe(200)
    expect((await health.json()).transport).toBe('streamable-http')

    // 2. Missing Authorization rejected with 401
    const unauth = await fetch(`${endpoint}/mcp`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Accept: 'application/json, text/event-stream' },
      body: JSON.stringify({ jsonrpc: '2.0', id: 1, method: 'tools/list', params: {} }),
    })
    expect(unauth.status).toBe(401)

    // 3. GET /mcp rejected with 405
    const wrongMethod = await fetch(`${endpoint}/mcp`, { method: 'GET' })
    expect(wrongMethod.status).toBe(405)

    // 4. Two distinct Bearer tokens invoke tools/call concurrently without leaking credentials
    const callAs = (token, id) =>
      fetch(`${endpoint}/mcp`, {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${token}`,
          'Content-Type': 'application/json',
          Accept: 'application/json, text/event-stream',
        },
        body: JSON.stringify({
          jsonrpc: '2.0',
          id,
          method: 'tools/call',
          params: { name: 'template_inspect', arguments: { action: 'list' } },
        }),
      })

    const [resA, resB] = await Promise.all([callAs('rpat_user_A', 10), callAs('rpat_user_B', 11)])
    expect(resA.status).toBe(200)
    expect(resB.status).toBe(200)
    expect(seenAuth.sort()).toEqual(['Bearer rpat_user_A', 'Bearer rpat_user_B'])
  })
})
