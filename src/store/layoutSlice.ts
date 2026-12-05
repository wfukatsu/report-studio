/**
 * Layout slice — definition, pages, sections, elements, selection.
 * This is the primary slice managing report structure and user interactions.
 */

import type { StateCreator } from 'zustand'
import { castDraft } from 'immer'
import { v4 as uuidv4 } from 'uuid'
import i18n from '@/i18n/config'
import type {
  ReportDefinition,
  PageDef,
  Section,
  ReportElement,
  DataSourceDefinition,
} from '@/types'
import { getPageDimensions } from '@/lib/paperSizes'
import { migrateReport, importFromJSON } from '@/lib/migration'
import { exportToJSON } from '@/lib/exportUtils'
import { mergePreviewData } from '@/lib/dataSourceUtils'
import type { StoreState, SelectionState } from './types'
import { snapshotPages } from './historySlice'
import { flattenPageElements } from './selectors'
import { historyTimerRef, clearHistoryTimer } from './historyTimer'
import { fitBodyToPage, pruneRemovedFromGroups, applyMasterSection } from './layoutHelpers'

// #436: blank-definition factories moved to @/lib/defaultDefinition (lib must
// not depend on the store) — re-exported here for existing consumers.
import {
  createDefaultSection,
  createDefaultPageDef,
  createDefaultDefinition,
} from '@/lib/defaultDefinition'
export { createDefaultPageDef, createDefaultDefinition }

// ---------------------------------------------------------------------------
// Slice type
// ---------------------------------------------------------------------------

export type LayoutSlice = Pick<StoreState,
  | 'definition'
  | 'selection'
  | 'testData'
  | 'setReportName'
  | 'updateMetadata'
  | 'updateSettings'
  | 'updateDefaultTextStyle'
  | 'setDataSource'
  | 'loadReport'
  | 'loadLegacyReport'
  | 'newReport'
  | 'exportReportJSON'
  | 'importReportJSON'
  | 'addPage'
  | 'removePage'
  | 'renamePage'
  | 'updatePageBackground'
  | 'setActivePage'
  | 'updateSectionHeight'
  | 'updateTestData'
  | 'addElement'
  | 'updateElement'
  | 'removeElement'
  | 'moveElement'
  | 'resizeElement'
  | 'duplicateElement'
  | 'updateElements'
  | 'removeElements'
  | 'selectElement'
  | 'clearSelection'
  | 'selectAll'
  | 'setSelectionIds'
  | 'setMasterHeader'
  | 'setMasterFooter'
>

// ---------------------------------------------------------------------------
// Slice creator
// ---------------------------------------------------------------------------

const _initialDefinition = createDefaultDefinition()
const _initialPages = _initialDefinition.pages

export const createLayoutSlice: StateCreator<
  StoreState,
  [['zustand/immer', never]],
  [],
  LayoutSlice
> = (set, get) => ({
  definition: _initialDefinition,
  selection: {
    selectedElementIds: [],
    activePageId: _initialPages[0]?.id ?? null,
  } as SelectionState,
  testData: mergePreviewData(_initialDefinition.dataSources),

  setReportName: (name) => set((s) => {
    s.definition.metadata.documentName = name
  }),

  updateMetadata: (patch) => set((s) => {
    Object.assign(s.definition.metadata, patch)
  }),

  updateSettings: (settings) => {
    clearHistoryTimer()
    set((s) => {
      Object.assign(s.definition.pageSettings, settings)
      const { paperSize, orientation, customWidth, customHeight } = s.definition.pageSettings
      const dims = getPageDimensions(paperSize, orientation, customWidth, customHeight)
      for (const page of s.definition.pages) {
        page.width = dims.width
        page.height = dims.height
        const bodySection = page.sections.find((sec) => sec.sectionType === 'body')
        if (bodySection) {
          bodySection.height = dims.height
        } else if (page.sections.length > 0) {
          page.sections[0].height = dims.height
        }
      }
    })
    get().pushHistory() // page/settings changes are undoable (#215)
  },

  updateDefaultTextStyle: (patch) => set((s) => {
    Object.assign(s.definition.defaultTextStyle, patch)
  }),

  setDataSource: (dataSource: DataSourceDefinition | null) => set((s) => {
    s.definition.dataSources = dataSource === null ? [] : [dataSource]
  }),

  loadReport: (definition: ReportDefinition) => {
    clearHistoryTimer()
    const migratedPages = definition.pages.map((p) => {
      if (!p.sections || p.sections.length === 0) {
        return { ...p, sections: [createDefaultSection([], p.height)] }
      }
      return p
    })
    const migratedDefinition = { ...definition, pages: migratedPages }
    const initial = snapshotPages(
      migratedPages,
      migratedDefinition.schema,
      migratedDefinition.calculationRules,
      migratedDefinition.validationRules,
      migratedDefinition.pageSettings,
    )
    set((s) => {
      s.definition = castDraft(migratedDefinition)
      s.selection = { selectedElementIds: [], activePageId: migratedPages[0]?.id ?? null }
      s.history = [castDraft(initial)]
      s.historyIndex = 0
      s.testData = mergePreviewData(migratedDefinition.dataSources)
    })
    get().invalidateComputed()
  },

  loadLegacyReport: (report) => {
    get().loadReport(migrateReport(report))
  },

  newReport: () => {
    clearHistoryTimer()
    const definition = createDefaultDefinition()
    const initial = snapshotPages(
      definition.pages,
      definition.schema,
      definition.calculationRules,
      definition.validationRules,
      definition.pageSettings,
    )
    set((s) => {
      s.definition = castDraft(definition)
      s.selection = { selectedElementIds: [], activePageId: definition.pages[0].id }
      s.history = [castDraft(initial)]
      s.historyIndex = 0
    })
    get().invalidateComputed()
  },

  exportReportJSON: () => {
    return exportToJSON(get().definition)
  },

  importReportJSON: (json) => {
    const result = importFromJSON(json)
    if (!result.ok) return { ok: false, error: result.error }
    get().loadReport(result.definition)
    return { ok: true }
  },

  addPage: (name) => {
    clearHistoryTimer()
    set((s) => {
      const pageName = name ?? i18n.t('core:defaults.pageName', { n: s.definition.pages.length + 1 })
      const page = createDefaultPageDef(pageName)
      const { masterHeader, masterFooter } = s.definition
      if (masterHeader) applyMasterSection([page], 'header', masterHeader as Section)
      if (masterFooter) applyMasterSection([page], 'footer', masterFooter as Section)
      if (!masterHeader && !masterFooter) fitBodyToPage(page)
      s.definition.pages.push(castDraft(page))
      s.selection.activePageId = page.id
    })
    get().pushHistory() // page add is undoable (#215)
  },

  removePage: (pageId) => {
    clearHistoryTimer()
    set((s) => {
      if (s.definition.pages.length <= 1) return
      const idx = s.definition.pages.findIndex((p) => p.id === pageId)
      if (idx === -1) return
      s.definition.pages.splice(idx, 1)
      if (s.selection.activePageId === pageId) {
        s.selection.activePageId = s.definition.pages[Math.max(0, idx - 1)]?.id ?? null
      }
    })
    get().pushHistory() // page removal is undoable (#215)
  },

  renamePage: (pageId, name) => {
    clearHistoryTimer()
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (page) page.name = name
    })
    get().pushHistory() // rename is undoable (#215)
  },

  updatePageBackground: (pageId, background) => {
    clearHistoryTimer()
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (page) page.background = background
    })
    get().pushHistory() // background change is undoable (#215)
  },

  setActivePage: (pageId) => set((s) => {
    s.selection.activePageId = pageId
    s.selection.selectedElementIds = []
  }),

  updateSectionHeight: (pageId, sectionId, heightMm) => {
    clearHistoryTimer()
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page) return
      const section = page.sections.find((sec) => sec.id === sectionId)
      if (!section) return
      const MIN_HEIGHT: Record<string, number> = {
        header: 10, footer: 10, body: 50, custom: 10,
      }
      const min = MIN_HEIGHT[section.sectionType] ?? 10
      section.height = Math.max(min, heightMm)
      // If a non-body section was resized, adjust body to fit page
      if (section.sectionType !== 'body') fitBodyToPage(page)
    })
    // Called once on section-resize pointerup (SectionContainer accumulates locally), so a
    // single history entry per resize gesture (#215).
    get().pushHistory()
  },

  updateTestData: (dataSourceId, fieldKey, value) => set((s) => {
    const ds = s.definition.dataSources.find((d) => d.id === dataSourceId)
    if (ds) {
      (ds.fields as Record<string, unknown>)[fieldKey] = value
      // Keep testData in sync for expression evaluation
      s.testData = mergePreviewData(s.definition.dataSources as DataSourceDefinition[])
    }
    // Not pushed to history — test data changes are not undo-able
  }),

  addElement: (pageId, element, sectionId?) => {
    clearHistoryTimer()
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page) return
      const allElements = flattenPageElements(page as PageDef)
      const maxZ = allElements.reduce((m, e) => Math.max(m, e.zIndex), 0)
      const newEl = { ...element, zIndex: maxZ + 1 }
      if (!page.sections || page.sections.length === 0) {
        page.sections = [createDefaultSection([newEl], page.height)]
      } else {
        // If sectionId is given, add to that section; otherwise fall back to body
        const targetIdx = sectionId
          ? page.sections.findIndex((sec) => sec.id === sectionId)
          : page.sections.findIndex((sec) => sec.sectionType === 'body')
        const idx = targetIdx !== -1 ? targetIdx : 0
        page.sections[idx].elements.push(newEl)
      }
      s.selection.selectedElementIds = [element.id]
    })
    get().pushHistory()
  },

  updateElement: (pageId, elementId, patch) => {
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page) return
      for (const section of page.sections ?? []) {
        const sEl = section.elements.find((e) => e.id === elementId)
        if (sEl) Object.assign(sEl, patch)
      }
    })
    // Debounce history push
    if (historyTimerRef.current) clearTimeout(historyTimerRef.current)
    historyTimerRef.current = setTimeout(() => {
      historyTimerRef.current = null
      get().pushHistory()
    }, 300)
  },

  removeElement: (pageId, elementId) => {
    clearHistoryTimer()
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page) return
      for (const section of page.sections ?? []) {
        section.elements = section.elements.filter((e) => e.id !== elementId)
      }
      pruneRemovedFromGroups(page as PageDef, new Set([elementId]))
      s.selection.selectedElementIds = s.selection.selectedElementIds.filter(
        (id) => id !== elementId,
      )
    })
    // Clean up variant references — called after set() so the draft is committed
    get().cleanupVariantRefsForElement(elementId)
    get().pushHistory()
  },

  moveElement: (pageId, elementId, position) => set((s) => {
    const page = s.definition.pages.find((p) => p.id === pageId)
    if (!page) return
    for (const section of page.sections ?? []) {
      const sEl = section.elements.find((e) => e.id === elementId)
      if (sEl) sEl.position = position
    }
    // No history push for move — too noisy during drag
  }),

  resizeElement: (pageId, elementId, size) => set((s) => {
    const page = s.definition.pages.find((p) => p.id === pageId)
    if (!page) return
    for (const section of page.sections ?? []) {
      const sEl = section.elements.find((e) => e.id === elementId)
      if (sEl) sEl.size = size
    }
    // No history push for resize — too noisy during drag
  }),

  duplicateElement: (pageId, elementId) => {
    clearHistoryTimer()
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page) return
      let sourceEl: ReportElement | undefined
      let sourceSectionIdx = -1
      for (let i = 0; i < page.sections.length; i++) {
        const found = page.sections[i].elements.find((e) => e.id === elementId)
        if (found) {
          sourceEl = found
          sourceSectionIdx = i
          break
        }
      }
      if (!sourceEl) return
      const copy = JSON.parse(JSON.stringify(sourceEl)) as ReportElement
      copy.id = uuidv4()
      copy.position = { x: sourceEl.position.x + 5, y: sourceEl.position.y + 5 }
      const allElements = flattenPageElements(page as PageDef)
      const maxZ = allElements.reduce((m, e) => Math.max(m, e.zIndex), 0)
      copy.zIndex = maxZ + 1
      page.sections[sourceSectionIdx].elements.push(copy)
      s.selection.selectedElementIds = [copy.id]
    })
    get().pushHistory()
  },

  selectElement: (elementId, multi = false) => set((s) => {
    if (multi) {
      const already = s.selection.selectedElementIds.includes(elementId)
      s.selection.selectedElementIds = already
        ? s.selection.selectedElementIds.filter((id) => id !== elementId)
        : [...s.selection.selectedElementIds, elementId]
    } else {
      s.selection.selectedElementIds = [elementId]
    }
  }),

  clearSelection: () => set((s) => {
    s.selection.selectedElementIds = []
  }),

  selectAll: (pageId) => set((s) => {
    const page = s.definition.pages.find((p) => p.id === pageId)
    if (!page) return
    s.selection.selectedElementIds = flattenPageElements(page as PageDef).map((e) => e.id)
  }),

  setSelectionIds: (ids: string[]) => set((s) => {
    s.selection.selectedElementIds = ids
  }),

  setMasterHeader: (section: Section | null) => {
    clearHistoryTimer()
    set((s) => {
      s.definition.masterHeader = section ?? undefined
      applyMasterSection(s.definition.pages as PageDef[], 'header', section)
    })
    get().pushHistory()
  },

  setMasterFooter: (section: Section | null) => {
    clearHistoryTimer()
    set((s) => {
      s.definition.masterFooter = section ?? undefined
      applyMasterSection(s.definition.pages as PageDef[], 'footer', section)
    })
    get().pushHistory()
  },

  // ── Batch element actions ─────────────────────────────────────────────────

  updateElements: (pageId, elementIds, patch) => {
    clearHistoryTimer()
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page) return
      for (const section of page.sections) {
        for (const el of section.elements) {
          if (elementIds.includes(el.id)) Object.assign(el, patch)
        }
      }
    })
    get().pushHistory()
  },

  removeElements: (pageId, elementIds) => {
    clearHistoryTimer()
    const removedSet = new Set(elementIds)
    set((s) => {
      const page = s.definition.pages.find((p) => p.id === pageId)
      if (!page) return
      for (const section of page.sections) {
        section.elements = section.elements.filter((e) => !removedSet.has(e.id))
      }
      pruneRemovedFromGroups(page as PageDef, removedSet)
      s.selection.selectedElementIds = s.selection.selectedElementIds.filter(
        (id) => !removedSet.has(id),
      )
    })
    get().pushHistory()
  },
})
