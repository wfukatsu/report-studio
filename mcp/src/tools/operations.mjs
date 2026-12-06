/**
 * Operational MCP tools: batch jobs, form responses/documents, master data,
 * and ScalarDB inspection/manipulation.
 *
 * Tools registered here (gated by permission tiers):
 *   6. batch_jobs       (write)
 *   7. responses_manage (write)
 *   8. master_data      (read + write actions gated individually)
 *   9. scalardb_data    (read for tables/rows; destructive for insert/update/delete)
 *
 * Security invariant: `/api/v1/admin/*` endpoints are NEVER exposed here.
 */
import { z } from 'zod'

function okText(data) {
  return { content: [{ type: 'text', text: typeof data === 'string' ? data : JSON.stringify(data, null, 2) }] }
}

function errResult(err) {
  return { isError: true, content: [{ type: 'text', text: err?.message || String(err) }] }
}

export function registerOperationalTools(server, api, { tiers }) {
  // ── 6. batch_jobs (write) ─────────────────────────────────────────────────
  if (tiers.has('write')) {
    server.tool(
      'batch_jobs',
      'Manage asynchronous PDF and batch PDF jobs: submit_batch, list, status, or cancel.',
      {
        action: z.enum(['submit_batch', 'list', 'status', 'cancel']),
        templateId: z.string().optional().describe('Template ID for submit_batch'),
        responseIds: z.array(z.string()).optional().describe('Response IDs for submit_batch'),
        variantId: z.string().optional().describe('Optional output variant ID for submit_batch'),
        jobId: z.string().optional().describe('Job ID for status/cancel'),
      },
      async ({ action, templateId, responseIds, variantId, jobId }) => {
        try {
          if (action === 'list') {
            return okText(await api.requestJson('GET', '/api/v2/pdf-jobs'))
          }
          if (action === 'submit_batch') {
            if (!templateId) return errResult(new Error('templateId is required'))
            const res = await api.requestJson('POST', '/api/v2/pdf-jobs/batch', {
              body: {
                templateId,
                responseIds: responseIds ?? [],
                ...(variantId ? { variantId } : {}),
              },
            })
            return okText(res)
          }
          if (!jobId) return errResult(new Error('jobId is required'))
          if (action === 'status') {
            return okText(await api.requestJson('GET', `/api/v2/pdf-jobs/${encodeURIComponent(jobId)}`))
          }
          if (action === 'cancel') {
            return okText(await api.requestJson('DELETE', `/api/v2/pdf-jobs/${encodeURIComponent(jobId)}`))
          }
          return errResult(new Error(`Unsupported action: ${action}`))
        } catch (err) {
          return errResult(err)
        }
      },
    )
  }

  // ── 7. responses_manage (write) ───────────────────────────────────────────
  if (tiers.has('write')) {
    server.tool(
      'responses_manage',
      'Manage form responses & issued documents: list, get, submit, update_status, audit, export, or cross-template documents_list.',
      {
        action: z.enum(['list', 'get', 'submit', 'update_status', 'audit', 'export', 'documents_list']),
        templateId: z.string().optional().describe('Template ID (required except for documents_list)'),
        responseId: z.string().optional().describe('Response ID (for get, update_status, audit)'),
        status: z.enum(['draft', 'issued', 'sent', 'void']).optional().describe('Lifecycle status'),
        data: z.record(z.string(), z.unknown()).optional().describe('Response data payload for submit'),
      },
      async ({ action, templateId, responseId, status, data }) => {
        try {
          if (action === 'documents_list') {
            const q = status ? `?status=${encodeURIComponent(status)}` : ''
            return okText(await api.requestJson('GET', `/api/v2/documents${q}`))
          }
          if (!templateId) return errResult(new Error('templateId is required'))
          const tid = encodeURIComponent(templateId)

          if (action === 'list') {
            const q = status ? `?status=${encodeURIComponent(status)}` : ''
            return okText(await api.requestJson('GET', `/api/v2/templates/${tid}/responses${q}`))
          }
          if (action === 'submit') {
            return okText(await api.requestJson('POST', `/api/v2/templates/${tid}/responses`, { body: data || {} }))
          }
          if (action === 'export') {
            const bin = await api.requestBinary('GET', `/api/v2/templates/${tid}/responses/export`)
            return okText(bin.buffer.toString('utf8'))
          }
          if (!responseId) return errResult(new Error('responseId is required'))
          const rid = encodeURIComponent(responseId)

          if (action === 'get') {
            return okText(await api.requestJson('GET', `/api/v2/templates/${tid}/responses/${rid}`))
          }
          if (action === 'update_status') {
            if (!status) return errResult(new Error('status is required'))
            return okText(
              await api.requestJson('PATCH', `/api/v2/templates/${tid}/responses/${rid}/status`, {
                body: { status },
              }),
            )
          }
          if (action === 'audit') {
            return okText(await api.requestJson('GET', `/api/v2/templates/${tid}/responses/${rid}/audit`))
          }
          return errResult(new Error(`Unsupported action: ${action}`))
        } catch (err) {
          return errResult(err)
        }
      },
    )
  }

  // ── 8. master_data (read / write per action) ──────────────────────────────
  if (tiers.has('read') || tiers.has('write')) {
    const WRITE_ACTIONS = new Set([
      'schemas_create',
      'schemas_update',
      'products_create',
      'products_update',
      'sequences_update',
    ])
    server.tool(
      'master_data',
      'Access shared schemas, product master catalog, tenant info, and auto-numbering sequences.',
      {
        action: z.enum([
          'schemas_list',
          'schemas_get',
          'schemas_create',
          'schemas_update',
          'products_list',
          'products_get',
          'products_create',
          'products_update',
          'tenant_get',
          'sequences_get',
          'sequences_update',
        ]),
        id: z.string().optional().describe('Schema ID, product ID, or template ID (for sequences)'),
        payload: z.record(z.string(), z.unknown()).optional().describe('Request body for create/update actions'),
      },
      async ({ action, id, payload }) => {
        try {
          if (WRITE_ACTIONS.has(action) && !tiers.has('write')) {
            return errResult(new Error(`Action "${action}" requires the "write" tier`))
          }
          switch (action) {
            case 'schemas_list':
              return okText(await api.requestJson('GET', '/api/v2/schemas'))
            case 'schemas_get':
              if (!id) return errResult(new Error('id is required'))
              return okText(await api.requestJson('GET', `/api/v2/schemas/${encodeURIComponent(id)}`))
            case 'schemas_create':
              return okText(await api.requestJson('POST', '/api/v2/schemas', { body: payload || {} }))
            case 'schemas_update':
              if (!id) return errResult(new Error('id is required'))
              return okText(await api.requestJson('PUT', `/api/v2/schemas/${encodeURIComponent(id)}`, { body: payload || {} }))
            case 'products_list':
              return okText(await api.requestJson('GET', '/api/v1/products'))
            case 'products_get':
              if (!id) return errResult(new Error('id is required'))
              return okText(await api.requestJson('GET', `/api/v1/products/${encodeURIComponent(id)}`))
            case 'products_create':
              return okText(await api.requestJson('POST', '/api/v1/products', { body: payload || {} }))
            case 'products_update':
              if (!id) return errResult(new Error('id is required'))
              return okText(await api.requestJson('PUT', `/api/v1/products/${encodeURIComponent(id)}`, { body: payload || {} }))
            case 'tenant_get':
              return okText(await api.requestJson('GET', '/api/v2/tenant'))
            case 'sequences_get':
              if (!id) return errResult(new Error('id (templateId) is required'))
              return okText(await api.requestJson('GET', `/api/v1/sequences/${encodeURIComponent(id)}`))
            case 'sequences_update':
              if (!id) return errResult(new Error('id (templateId) is required'))
              return okText(await api.requestJson('PUT', `/api/v1/sequences/${encodeURIComponent(id)}`, { body: payload || {} }))
            default:
              return errResult(new Error(`Unsupported action: ${action}`))
          }
        } catch (err) {
          return errResult(err)
        }
      },
    )
  }

  // ── 9. scalardb_data (read + destructive for row mutations) ───────────────
  if (tiers.has('read') || tiers.has('destructive')) {
    const DESTRUCTIVE_ACTIONS = new Set(['insert', 'update', 'delete'])
    server.tool(
      'scalardb_data',
      'Inspect ScalarDB catalog/rows (read tier) or mutate user-namespace rows (destructive tier only; system namespaces are blocked server-side).',
      {
        action: z.enum(['tables', 'rows', 'insert', 'update', 'delete']),
        namespace: z.string().optional().describe('ScalarDB namespace'),
        table: z.string().optional().describe('ScalarDB table name'),
        payload: z.record(z.string(), z.unknown()).optional().describe('Row payload for insert/update/delete'),
      },
      async ({ action, namespace, table, payload }) => {
        try {
          if (DESTRUCTIVE_ACTIONS.has(action) && !tiers.has('destructive')) {
            return errResult(new Error(`Action "${action}" requires the "destructive" tier (opt-in via --tiers=read,write,destructive)`))
          }
          if (action === 'tables') {
            return okText(await api.requestJson('GET', '/api/v2/scalardb/catalog'))
          }
          if (!namespace || !table) {
            return errResult(new Error('namespace and table are required'))
          }
          const path = `/api/v2/scalardb/tables/${encodeURIComponent(namespace)}/${encodeURIComponent(table)}/rows`
          if (action === 'rows') {
            return okText(await api.requestJson('GET', path))
          }
          if (action === 'insert') {
            return okText(await api.requestJson('POST', path, { body: payload || {} }))
          }
          if (action === 'update') {
            return okText(await api.requestJson('PUT', path, { body: payload || {} }))
          }
          if (action === 'delete') {
            return okText(await api.requestJson('DELETE', path, { body: payload || {} }))
          }
          return errResult(new Error(`Unsupported action: ${action}`))
        } catch (err) {
          return errResult(err)
        }
      },
    )
  }
}
