/**
 * Template inspection, mutation, deletion, rendering, and diagnostic MCP tools.
 *
 * Tools registered here (gated by permission tiers):
 *   1. template_inspect  (read)
 *   2. template_mutate   (write)
 *   3. template_delete   (destructive)
 *   4. template_render   (read)
 *   5. template_diagnose (read)
 */
import { writeFileSync, mkdirSync, existsSync } from 'node:fs'
import { dirname } from 'node:path'
import { z } from 'zod'
import { formatOutline, unwrapEnvelope, walkElements } from '../../../scripts/cli/lib/projection.mjs'

const HANDLE_RE = /^e\d+$/

function okText(text) {
  return { content: [{ type: 'text', text: typeof text === 'string' ? text : JSON.stringify(text, null, 2) }] }
}

function errResult(err) {
  return { isError: true, content: [{ type: 'text', text: err?.message || String(err) }] }
}

function resolveHandleInCache(handleCache, templateId, ref) {
  if (typeof ref !== 'string' || !HANDLE_RE.test(ref)) return { ok: true, id: ref }
  const cached = handleCache.get(templateId)
  if (!cached) {
    return {
      ok: false,
      reason: `Handle "${ref}" has no cached outline. Run template_inspect(action:"outline", templateId:"${templateId}") first, or pass the real element UUID.`,
    }
  }
  const realId = cached.map?.[ref]
  if (!realId) {
    return { ok: false, reason: `Handle "${ref}" does not exist in the cached outline for ${templateId}.` }
  }
  return { ok: true, id: realId, updatedAt: cached.updatedAt }
}

export function registerTemplateTools(server, api, { tiers, handleCache }) {
  // ── 1. template_inspect (read) ────────────────────────────────────────────
  if (tiers.has('read')) {
    server.tool(
      'template_inspect',
      'Inspect Report Studio templates at low token cost: list, summary, outline (assigns short handles e1..), get_element (single element JSON), or versions.',
      {
        action: z.enum(['list', 'summary', 'outline', 'get_element', 'versions']),
        templateId: z.string().optional().describe('Template ID (required except for list)'),
        page: z.number().int().min(0).optional().describe('Optional 0-based page filter for outline'),
        elementId: z.string().optional().describe('Element UUID or short handle (e1..) for get_element'),
      },
      async ({ action, templateId, page, elementId }) => {
        try {
          if (action === 'list') {
            const res = await api.requestJson('GET', '/api/v2/templates')
            return okText(res)
          }
          if (!templateId) return errResult(new Error('templateId is required'))

          if (action === 'summary' || action === 'outline') {
            const query = page !== undefined ? `?page=${page}` : ''
            const res = await api.requestJson(
              'GET',
              `/api/v2/templates/${encodeURIComponent(templateId)}/outline${query}`,
            )
            if (res.handleMap) {
              handleCache.set(templateId, { updatedAt: res.updatedAt, map: res.handleMap })
            }
            if (action === 'summary') {
              const { groups: _g, handleMap: _m, ...summary } = res
              return okText(summary)
            }
            const formatted = formatOutline(
              {
                name: res.name,
                pageCount: res.pageCount,
                updatedAt: res.updatedAt,
              },
              { groups: res.groups ?? [], total: res.elements?.total ?? 0 },
              null,
            )
            return okText(formatted)
          }

          if (action === 'get_element') {
            if (!elementId) return errResult(new Error('elementId is required for get_element'))
            const resolved = resolveHandleInCache(handleCache, templateId, elementId)
            if (!resolved.ok) return errResult(new Error(resolved.reason))
            const full = await api.requestJson('GET', `/api/v2/templates/${encodeURIComponent(templateId)}`)
            const { definition } = unwrapEnvelope(full)
            const match = walkElements(definition).find((r) => r.element.id === resolved.id)
            if (!match) return errResult(new Error(`Element not found: ${elementId}`))
            return okText({
              pageIndex: match.pageIndex,
              sectionIndex: match.sectionIndex,
              sectionId: match.sectionId,
              sectionType: match.sectionType,
              element: match.element,
            })
          }

          if (action === 'versions') {
            const res = await api.requestJson(
              'GET',
              `/api/v2/templates/${encodeURIComponent(templateId)}/versions`,
            )
            return okText(res)
          }
          return errResult(new Error(`Unsupported action: ${action}`))
        } catch (err) {
          return errResult(err)
        }
      },
    )
  }

  // ── 2. template_mutate (write) ────────────────────────────────────────────
  if (tiers.has('write')) {
    server.tool(
      'template_mutate',
      'Create, duplicate, semantically edit (via atomic server PATCH /ops with auto-snapshot & invariant checks), restore version, or change template visibility.',
      {
        action: z.enum(['create', 'duplicate', 'edit_ops', 'restore_version', 'set_visibility']),
        templateId: z.string().optional().describe('Target template ID (required except for create)'),
        name: z.string().optional().describe('Template name for create/duplicate'),
        ops: z.array(z.record(z.string(), z.unknown())).optional().describe('Op array for edit_ops (addPage, addElement, updateElement, moveElement, resizeElement, removeElement, setSchemaGroup, setSchemaField, setRule, setVariant, setPointer)'),
        expectedUpdatedAt: z.string().optional().describe('Optimistic lock ISO timestamp'),
        dryRun: z.boolean().optional().describe('Validate and preview diff without saving'),
        autoSnapshot: z.boolean().optional().describe('Snapshot before editing (default true)'),
        versionId: z.string().optional().describe('Version ID for restore_version'),
        visibility: z.enum(['private', 'shared', 'public']).optional().describe('Visibility for set_visibility'),
      },
      async ({
        action,
        templateId,
        name,
        ops,
        expectedUpdatedAt,
        dryRun,
        autoSnapshot,
        versionId,
        visibility,
      }) => {
        try {
          if (action === 'create') {
            const res = await api.requestJson('POST', '/api/v2/templates', {
              body: { name: name || '新規テンプレート' },
            })
            return okText(res)
          }
          if (!templateId) return errResult(new Error('templateId is required'))

          if (action === 'duplicate') {
            const res = await api.requestJson(
              'POST',
              `/api/v2/templates/${encodeURIComponent(templateId)}/duplicate`,
              { body: name ? { name } : {} },
            )
            return okText(res)
          }

          if (action === 'edit_ops') {
            if (!Array.isArray(ops) || ops.length === 0) {
              return errResult(new Error('ops must be a non-empty array'))
            }
            let inferredUpdatedAt
            const resolvedOps = []
            for (const op of ops) {
              if (op && typeof op.elementId === 'string' && HANDLE_RE.test(op.elementId)) {
                const r = resolveHandleInCache(handleCache, templateId, op.elementId)
                if (!r.ok) return errResult(new Error(r.reason))
                inferredUpdatedAt = inferredUpdatedAt || r.updatedAt
                resolvedOps.push({ ...op, elementId: r.id })
              } else {
                resolvedOps.push(op)
              }
            }
            const lock = expectedUpdatedAt || inferredUpdatedAt
            const res = await api.requestJson(
              'PATCH',
              `/api/v2/templates/${encodeURIComponent(templateId)}/ops`,
              {
                body: {
                  ops: resolvedOps,
                  dryRun: Boolean(dryRun),
                  autoSnapshot: autoSnapshot !== false,
                  ...(lock ? { expectedUpdatedAt: lock } : {}),
                },
              },
            )
            if (!dryRun) handleCache.delete(templateId)
            return okText(res)
          }

          if (action === 'restore_version') {
            if (!versionId) return errResult(new Error('versionId is required'))
            const archived = await api.requestJson(
              'POST',
              `/api/v2/templates/${encodeURIComponent(templateId)}/versions/${encodeURIComponent(versionId)}/restore`,
            )
            if (!archived?.definition) return errResult(new Error('Archived version lacked definition'))
            const snap = await api.requestJson(
              'POST',
              `/api/v2/templates/${encodeURIComponent(templateId)}/versions`,
              { body: {} },
            )
            const saved = await api.requestJson(
              'PUT',
              `/api/v2/templates/${encodeURIComponent(templateId)}`,
              { body: { formatVersion: 2, definition: archived.definition } },
            )
            handleCache.delete(templateId)
            return okText({
              id: templateId,
              restoredFrom: versionId,
              preRestoreSnapshotId: snap?.id ?? null,
              updatedAt: saved?.updatedAt ?? null,
            })
          }

          if (action === 'set_visibility') {
            if (!visibility) return errResult(new Error('visibility is required'))
            const res = await api.requestJson(
              'PUT',
              `/api/v2/templates/${encodeURIComponent(templateId)}/visibility`,
              { body: { visibility } },
            )
            return okText(res)
          }
          return errResult(new Error(`Unsupported action: ${action}`))
        } catch (err) {
          return errResult(err)
        }
      },
    )
  }

  // ── 3. template_delete (destructive — opt-in tier only) ──────────────────
  if (tiers.has('destructive')) {
    server.tool(
      'template_delete',
      'Permanently delete a template (irreversible). Requires confirmTemplateId === templateId.',
      {
        templateId: z.string(),
        confirmTemplateId: z.string().describe('Must match templateId exactly to confirm permanent deletion'),
      },
      async ({ templateId, confirmTemplateId }) => {
        try {
          if (confirmTemplateId !== templateId) {
            return errResult(new Error('confirmTemplateId must match templateId exactly'))
          }
          await api.requestJson('DELETE', `/api/v2/templates/${encodeURIComponent(templateId)}`)
          handleCache.delete(templateId)
          return okText({ deleted: true, templateId })
        } catch (err) {
          return errResult(err)
        }
      },
    )
  }

  // ── 4. template_render (read) ─────────────────────────────────────────────
  if (tiers.has('read')) {
    server.tool(
      'template_render',
      'Render a template: preview_image (returns native image for visual inspection with live data & variantId), pdf, excel, or validate.',
      {
        action: z.enum(['preview_image', 'pdf', 'excel', 'validate']),
        templateId: z.string(),
        data: z.record(z.string(), z.unknown()).optional().describe('Live/test data object'),
        variantId: z.string().optional().describe('Output variant ID (for preview_image or pdf)'),
        page: z.number().int().min(1).optional().describe('1-based page number for preview_image (default 1)'),
        dpi: z.number().int().min(72).max(200).optional().describe('DPI for preview_image (72-200, default 150)'),
        format: z.enum(['jpeg', 'png']).optional().describe('Image format for preview_image (default jpeg)'),
        outPath: z.string().optional().describe('Optional local file path to write pdf/excel output'),
      },
      async ({ action, templateId, data, variantId, page, dpi, format, outPath }) => {
        try {
          if (action === 'preview_image') {
            const imgFormat = format || 'jpeg'
            const body = {
              ...(data ? { data } : {}),
              ...(variantId ? { variantId } : {}),
              page: page ?? 1,
              dpi: dpi ?? 150,
              format: imgFormat,
            }
            const bin = await api.requestBinary(
              'POST',
              `/api/v2/templates/${encodeURIComponent(templateId)}/render-preview`,
              { body },
            )
            const totalPages = Number(bin.headers.get('x-total-pages') ?? 1)
            const pageNum = Number(bin.headers.get('x-page-number') ?? body.page)
            const pdfBytes = Number(bin.headers.get('x-pdf-bytes') ?? 0)
            const meta = {
              templateId,
              page: pageNum,
              totalPages,
              pdfBytes,
              imageBytes: bin.buffer.length,
              ...(pdfBytes > 0 && pdfBytes < 2000
                ? { warning: 'PDF is under 2000 bytes and may be blank.' }
                : {}),
            }
            return {
              content: [
                {
                  type: 'image',
                  data: bin.buffer.toString('base64'),
                  mimeType: imgFormat === 'png' ? 'image/png' : 'image/jpeg',
                },
                { type: 'text', text: JSON.stringify(meta, null, 2) },
              ],
            }
          }

          if (action === 'pdf') {
            const body = {
              ...(data ? { testData: data } : {}),
              ...(variantId ? { variantId } : {}),
            }
            const bin = await api.requestBinary(
              'POST',
              `/api/v2/templates/${encodeURIComponent(templateId)}/pdf`,
              { body },
            )
            if (outPath) {
              const dir = dirname(outPath)
              if (dir && dir !== '.' && !existsSync(dir)) mkdirSync(dir, { recursive: true })
              writeFileSync(outPath, bin.buffer)
              return okText({ templateId, outPath, bytes: bin.buffer.length })
            }
            return okText({
              templateId,
              bytes: bin.buffer.length,
              contentType: bin.contentType,
              base64Preview: bin.buffer.subarray(0, 64).toString('base64'),
              note: 'Pass outPath to save the full PDF to disk, or use preview_image to visually inspect pages.',
            })
          }

          if (action === 'excel') {
            const full = await api.requestJson('GET', `/api/v2/templates/${encodeURIComponent(templateId)}`)
            const { definition } = unwrapEnvelope(full)
            const bin = await api.requestBinary('POST', '/api/v2/excel/generate', {
              body: { template: definition, data: data || {} },
            })
            if (outPath) {
              const dir = dirname(outPath)
              if (dir && dir !== '.' && !existsSync(dir)) mkdirSync(dir, { recursive: true })
              writeFileSync(outPath, bin.buffer)
              return okText({ templateId, outPath, bytes: bin.buffer.length })
            }
            return okText({ templateId, bytes: bin.buffer.length, contentType: bin.contentType })
          }

          if (action === 'validate') {
            const full = await api.requestJson('GET', `/api/v2/templates/${encodeURIComponent(templateId)}`)
            const { definition } = unwrapEnvelope(full)
            const res = await api.requestJson(
              'POST',
              `/api/v2/templates/${encodeURIComponent(templateId)}/validate`,
              { body: { definition, testData: data || {} } },
            )
            return okText(res)
          }
          return errResult(new Error(`Unsupported action: ${action}`))
        } catch (err) {
          return errResult(err)
        }
      },
    )
  }

  // ── 5. template_diagnose (read) ───────────────────────────────────────────
  if (tiers.has('read')) {
    server.tool(
      'template_diagnose',
      'Diagnose JEXL calculations (evaluate), live ScalarDB bindings (resolve_bindings), or infer schema from sample JSON (infer_schema).',
      {
        action: z.enum(['evaluate', 'resolve_bindings', 'infer_schema']),
        templateId: z.string().optional().describe('Template ID (for evaluate and resolve_bindings)'),
        data: z.record(z.string(), z.unknown()).optional().describe('Sample/test data (for evaluate or infer_schema)'),
        partitionKeys: z.record(z.string(), z.unknown()).optional().describe('Partition keys for resolve_bindings'),
      },
      async ({ action, templateId, data, partitionKeys }) => {
        try {
          if (action === 'infer_schema') {
            if (!data) return errResult(new Error('data is required for infer_schema'))
            const res = await api.requestJson('POST', '/api/v2/schemas/infer', {
              body: { sample: data },
            })
            return okText(res)
          }
          if (!templateId) return errResult(new Error('templateId is required'))
          const full = await api.requestJson('GET', `/api/v2/templates/${encodeURIComponent(templateId)}`)
          const { definition } = unwrapEnvelope(full)

          if (action === 'evaluate') {
            const res = await api.requestJson(
              'POST',
              `/api/v2/templates/${encodeURIComponent(templateId)}/evaluate`,
              { body: { definition, testData: data || {} } },
            )
            return okText(res)
          }
          if (action === 'resolve_bindings') {
            const res = await api.requestJson(
              'POST',
              `/api/v2/templates/${encodeURIComponent(templateId)}/resolve-bindings`,
              { body: { schema: definition.schema ?? { groups: [] }, partitionKeys: partitionKeys || {} } },
            )
            return okText(res)
          }
          return errResult(new Error(`Unsupported action: ${action}`))
        } catch (err) {
          return errResult(err)
        }
      },
    )
  }
}
