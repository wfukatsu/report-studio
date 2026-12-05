/**
 * Regression tests for Issue #552 frontend fixes:
 * - Undo to historyIndex === 0 keeps activePageId valid and editable
 * - Undo removing a page reconciles activePageId and selectedElementIds
 * - resetForUserSwitch clears all user/tenant-scoped slices + dataBrowserStore
 * - Global 401 handler clears currentUser and resets state on non-auth 401
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { z } from 'zod'
import { useReportStore, selectActivePageId, selectActivePage } from '@/store'
import { useDataBrowserStore } from '@/store/dataBrowserStore'
import { apiFetch, ApiError } from '@/api/client'
import { createTextElement } from '@/lib/elementFactories'

describe('Issue #552 — Undo-to-0 activePageId integrity & selection reconciliation', () => {
  it('initial history[0] page UUID matches initial definition and selection.activePageId', () => {
    const s = useReportStore.getState()
    const initialPageId = s.definition.pages[0].id
    expect(s.selection.activePageId).toBe(initialPageId)
    expect(s.history[0].pages[0].id).toBe(initialPageId)
    expect(selectActivePageId(s)).toBe(initialPageId)
  })

  it('adding an element then undoing to index 0 still allows subsequent mutations', () => {
    useReportStore.getState().newReport()
    const pageIdBefore = selectActivePageId(useReportStore.getState())!
    const el1 = createTextElement()
    useReportStore.getState().addElement(pageIdBefore, el1)
    expect(useReportStore.getState().historyIndex).toBe(1)

    // Undo back to index 0
    useReportStore.getState().undo()
    const afterUndo = useReportStore.getState()
    expect(afterUndo.historyIndex).toBe(0)
    const activeIdAfterUndo = selectActivePageId(afterUndo)!
    expect(activeIdAfterUndo).toBe(afterUndo.definition.pages[0].id)
    expect(afterUndo.selection.activePageId).toBe(activeIdAfterUndo)

    // Adding a new element using selectActivePageId must succeed (not silently fail)
    const el2 = createTextElement()
    useReportStore.getState().addElement(activeIdAfterUndo, el2)
    const activePage = selectActivePage(useReportStore.getState())!
    const allIds = activePage.sections.flatMap((sec) => sec.elements.map((e) => e.id))
    expect(allIds).toContain(el2.id)
  })

  it('undoing addPage reconciles activePageId to an existing page and prunes stale selection', () => {
    useReportStore.getState().newReport()
    const firstPageId = selectActivePageId(useReportStore.getState())!
    useReportStore.getState().addPage()
    const secondPage = useReportStore.getState().definition.pages[1]
    useReportStore.getState().setActivePage(secondPage.id)
    const el = createTextElement()
    useReportStore.getState().addElement(secondPage.id, el)
    useReportStore.getState().selectElement(el.id)

    // Undo element add, then undo page add
    useReportStore.getState().undo()
    useReportStore.getState().undo()

    const after = useReportStore.getState()
    expect(after.definition.pages).toHaveLength(1)
    expect(after.selection.activePageId).toBe(firstPageId)
    expect(selectActivePageId(after)).toBe(firstPageId)
    expect(after.selection.selectedElementIds).toEqual([])
  })
})

describe('Issue #552 — resetForUserSwitch & global 401 session expiry', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
  })

  it('resetForUserSwitch clears all user/tenant-scoped slices and dataBrowserStore', () => {
    useReportStore.setState({
      currentTemplateId: 'tpl-1',
      testData: { customer: { name: 'Secret Corp' } },
      livePreviewData: { customer: { name: 'Live Corp' } },
      activeTab: 'admin',
      previewMode: true,
      clipboard: [createTextElement()],
      responses: [{ id: 'r1' } as never],
      responsesTotal: 1,
      tenantInfo: { companyName: 'Secret', address: '', phone: '', representativeName: '' },
      products: [{ id: 'p1' } as never],
      adminUsers: [{ userId: 'u1', displayName: 'U1', roles: ['user'] }],
      schemaList: [{ id: 's1', name: 'S1', visibility: 'private', updatedAt: 1, isOwner: true } as never],
      schemaId: 's1',
    })
    useDataBrowserStore.getState().setSource({ kind: 'product-master' })

    useReportStore.getState().resetForUserSwitch('alice')

    const s = useReportStore.getState()
    expect(s.currentTemplateId).toBeNull()
    expect(s.testData).toEqual({})
    expect(s.livePreviewData).toBeNull()
    expect(s.activeTab).toBe('design')
    expect(s.previewMode).toBe(false)
    expect(s.clipboard).toBeNull()
    expect(s.responses).toEqual([])
    expect(s.tenantInfo).toBeNull()
    expect(s.products).toEqual([])
    expect(s.adminUsers).toEqual([])
    expect(s.schemaList).toEqual([])
    expect(s.schemaId).toBeNull()
    expect(useDataBrowserStore.getState().selectedSource).toBeNull()
  })

  it('global 401 handler clears currentUser and resets state on non-auth 401', async () => {
    useReportStore.setState({
      currentUser: { userId: 'alice', displayName: 'Alice', roles: ['user'], anonymous: false },
      testData: { secret: 'value' },
      activeTab: 'templates',
    })
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(JSON.stringify({ error: 'Unauthorized', code: 'UNAUTHORIZED' }), {
        status: 401,
        statusText: 'Unauthorized',
        headers: { 'Content-Type': 'application/json' },
      }),
    )

    await expect(apiFetch('/api/v2/templates', z.unknown())).rejects.toBeInstanceOf(ApiError)

    const s = useReportStore.getState()
    expect(s.currentUser).toBeNull()
    expect(s.testData).toEqual({})
    expect(s.activeTab).toBe('design')
  })
})
