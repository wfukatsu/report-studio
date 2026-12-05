/**
 * Layer slice — element alignment, z-order, layer groups, and section reordering.
 * Extracted from layoutSlice so layoutSlice stays focused on definition/page/element CRUD.
 */

import type { StateCreator } from 'zustand'
import { castDraft } from 'immer'
import { v4 as uuidv4 } from 'uuid'
import i18n from '@/i18n/config'
import type { PageDef, ReportElement, LayerGroup } from '@/types'
import type { StoreState, AlignmentType, ZOrderAction } from './types'
import { flattenPageElements } from './selectors'
import { clearHistoryTimer } from './historyTimer'

export type LayerSlice = Pick<StoreState,
  | 'alignElements'
  | 'setZOrder'
  | 'addLayerGroup'
  | 'removeLayerGroup'
  | 'updateLayerGroup'
  | 'groupSelectedElements'
  | 'leaveGroup'
  | 'reorderElements'
>

export const createLayerSlice: StateCreator<
  StoreState,
  [['zustand/immer', never]],
  [],
  LayerSlice
> = (set, get) => ({
  alignElements: (pageId, elementIds, alignment: AlignmentType) => {
    clearHistoryTimer()
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page || elementIds.length < 2) return
      const allElements = flattenPageElements(page as PageDef)
      const els = allElements.filter((e) => elementIds.includes(e.id))
      if (els.length < 2) return

      const updatePos = (id: string, x: number, y: number) => {
        for (const section of page.sections ?? []) {
          const sEl = section.elements.find((e) => e.id === id)
          if (sEl) sEl.position = { x, y }
        }
      }

      if (alignment === 'left') {
        const minX = Math.min(...els.map((e) => e.position.x))
        els.forEach((e) => updatePos(e.id, minX, e.position.y))
      } else if (alignment === 'right') {
        const maxRight = Math.max(...els.map((e) => e.position.x + e.size.width))
        els.forEach((e) => updatePos(e.id, maxRight - e.size.width, e.position.y))
      } else if (alignment === 'centerH') {
        const cX = (Math.min(...els.map((e) => e.position.x)) + Math.max(...els.map((e) => e.position.x + e.size.width))) / 2
        els.forEach((e) => updatePos(e.id, cX - e.size.width / 2, e.position.y))
      } else if (alignment === 'top') {
        const minY = Math.min(...els.map((e) => e.position.y))
        els.forEach((e) => updatePos(e.id, e.position.x, minY))
      } else if (alignment === 'bottom') {
        const maxBottom = Math.max(...els.map((e) => e.position.y + e.size.height))
        els.forEach((e) => updatePos(e.id, e.position.x, maxBottom - e.size.height))
      } else if (alignment === 'centerV') {
        const cY = (Math.min(...els.map((e) => e.position.y)) + Math.max(...els.map((e) => e.position.y + e.size.height))) / 2
        els.forEach((e) => updatePos(e.id, e.position.x, cY - e.size.height / 2))
      } else if (alignment === 'distributeH') {
        const sorted = [...els].sort((a, b) => a.position.x - b.position.x)
        const minX = sorted[0].position.x
        const maxRight = sorted[sorted.length - 1].position.x + sorted[sorted.length - 1].size.width
        const totalWidth = sorted.reduce((sum, e) => sum + e.size.width, 0)
        const gap = (maxRight - minX - totalWidth) / (sorted.length - 1)
        let curX = minX
        sorted.forEach((e) => { updatePos(e.id, curX, e.position.y); curX += e.size.width + gap })
      } else if (alignment === 'distributeV') {
        const sorted = [...els].sort((a, b) => a.position.y - b.position.y)
        const minY = sorted[0].position.y
        const maxBottom = sorted[sorted.length - 1].position.y + sorted[sorted.length - 1].size.height
        const totalHeight = sorted.reduce((sum, e) => sum + e.size.height, 0)
        const gap = (maxBottom - minY - totalHeight) / (sorted.length - 1)
        let curY = minY
        sorted.forEach((e) => { updatePos(e.id, e.position.x, curY); curY += e.size.height + gap })
      }
    })
    get().pushHistory()
  },

  setZOrder: (pageId, elementId, order: ZOrderAction) => {
    clearHistoryTimer()
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page) return
      const allElements = flattenPageElements(page as PageDef)
      const els = [...allElements].sort((a, b) => a.zIndex - b.zIndex)
      const idx = els.findIndex((e) => e.id === elementId)
      if (idx === -1) return

      const reassign = (sorted: typeof els) => {
        sorted.forEach((e, i) => {
          for (const section of page.sections ?? []) {
            const sEl = section.elements.find((se) => se.id === e.id)
            if (sEl) sEl.zIndex = i + 1
          }
        })
      }

      if (order === 'front') {
        reassign([...els.slice(0, idx), ...els.slice(idx + 1), els[idx]])
      } else if (order === 'back') {
        reassign([els[idx], ...els.slice(0, idx), ...els.slice(idx + 1)])
      } else if (order === 'forward' && idx < els.length - 1) {
        const reordered = [...els]
        ;[reordered[idx], reordered[idx + 1]] = [reordered[idx + 1], reordered[idx]]
        reassign(reordered)
      } else if (order === 'backward' && idx > 0) {
        const reordered = [...els]
        ;[reordered[idx], reordered[idx - 1]] = [reordered[idx - 1], reordered[idx]]
        reassign(reordered)
      }
    })
    get().pushHistory()
  },

  // ── Group layer actions ───────────────────────────────────────────────────

  addLayerGroup: (pageId, group: LayerGroup) => {
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page) return
      if (!page.groups) page.groups = []
      page.groups.push(castDraft(group))
    })
    get().pushHistory()
  },

  removeLayerGroup: (pageId, groupId) => {
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page?.groups) return
      page.groups = page.groups.filter((g) => g.id !== groupId)
    })
    get().pushHistory()
  },

  groupSelectedElements: (pageId, name) => {
    const selectedIds = get().selection.selectedElementIds
    if (selectedIds.length < 2) return
    // Build Set outside immer to avoid O(n²) Array.includes inside Proxy (#119)
    const selectedSet = new Set(selectedIds)
    // Validate all selected elements belong to the same section (#121)
    const page = get().definition.pages.find((p) => p.id === pageId)
    if (!page) return
    let ownerSectionId: string | null = null
    for (const section of page.sections ?? []) {
      for (const el of section.elements) {
        if (selectedSet.has(el.id)) {
          if (ownerSectionId === null) ownerSectionId = section.id
          else if (ownerSectionId !== section.id) return // cross-section: abort
        }
      }
    }
    const group: LayerGroup = {
      id: uuidv4(),
      name: name ?? i18n.t('core:defaults.layerGroupName'),
      elementIds: [...selectedIds],
      collapsed: false,
      visible: true,
      locked: false,
    }
    set((s) => {
      const pg = s.definition.pages.find((p) => p.id === pageId)
      if (!pg) return
      if (!pg.groups) pg.groups = []
      // Remove selected elements from any existing groups first
      pg.groups = pg.groups
        .map((g) => ({ ...g, elementIds: g.elementIds.filter((id) => !selectedSet.has(id)) }))
        .filter((g) => g.elementIds.length > 0)
      pg.groups.push(castDraft(group))
    })
    get().pushHistory()
  },

  leaveGroup: (pageId, elementId) => {
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page?.groups) return
      page.groups = page.groups
        .map((g) => ({ ...g, elementIds: g.elementIds.filter((id) => id !== elementId) }))
        .filter((g) => g.elementIds.length > 0)
    })
    get().pushHistory()
  },

  updateLayerGroup: (pageId, groupId, patch) => {
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      const group = page?.groups?.find((g) => g.id === groupId)
      if (group) Object.assign(group, patch)
    })
    get().pushHistory()
  },

  reorderElements: (pageId, sectionId, orderedIds) => {
    clearHistoryTimer()
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page) return

      // Sort all page elements by current zIndex
      const allElements = flattenPageElements(page as PageDef).sort((a, b) => a.zIndex - b.zIndex)

      // Collect the IDs belonging to the target section
      const sectionElementIdSet = new Set(
        page.sections.find((sec) => sec.id === sectionId)?.elements.map((e) => e.id) ?? []
      )

      // Build the reordered section elements in the requested order
      const reorderedSection = orderedIds
        .map((id) => allElements.find((e) => e.id === id))
        .filter((e): e is ReportElement => e !== undefined)

      // Splice section elements in-place at their original position in global order
      const firstSectionIdx = allElements.findIndex((e) => sectionElementIdSet.has(e.id))
      const reorderedAll = [
        ...allElements.slice(0, firstSectionIdx).filter((e) => !sectionElementIdSet.has(e.id)),
        ...reorderedSection,
        ...allElements.slice(firstSectionIdx).filter((e) => !sectionElementIdSet.has(e.id)),
      ]

      // Reassign zIndex across all sections (same logic as setZOrder)
      reorderedAll.forEach((el, i) => {
        for (const section of page.sections) {
          const found = section.elements.find((e) => e.id === el.id)
          if (found) found.zIndex = i + 1
        }
      })
    })
    get().pushHistory()
  },
})
