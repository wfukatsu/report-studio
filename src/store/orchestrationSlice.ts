/**
 * Orchestration slice (#437) — cross-slice workflows that no single domain
 * slice should own. Keeps e.g. authSlice from reaching into the editing
 * domain's lifecycle.
 */
import type { StateCreator } from 'zustand'
import type { StoreState } from './types'
import { getAutoSaveKey } from '@/lib/autoSaveKey'
import { useDataBrowserStore } from './dataBrowserStore'

export type OrchestrationSlice = Pick<StoreState, 'resetForUserSwitch'>

export const createOrchestrationSlice: StateCreator<
  StoreState,
  [['zustand/immer', never]],
  [],
  OrchestrationSlice
> = (set, get) => ({
  resetForUserSwitch: (prevUserId) => {
    if (prevUserId === null) return
    // Prevent data leakage between users (#437, #552): drop the previous user's
    // autosave draft and reset all user/tenant-scoped slices + dataBrowserStore.
    const prevKey = getAutoSaveKey(prevUserId)
    if (prevKey) {
      try { localStorage.removeItem(prevKey) } catch { /* storage disabled */ }
    }
    get().setCurrentTemplateId(null)
    get().newReport()
    set((s) => {
      // Test data & live preview
      s.testData = {}
      s.livePreviewData = null
      s.activeTab = 'design'
      s.previewMode = false
      // Clipboard
      s.clipboard = null
      s.styleClipboard = null
      // Computed values
      s.computedValues = {}
      s.computedErrors = {}
      s.computedViolations = []
      s.computedLoading = false
      // Responses
      s.responses = []
      s.responsesTotal = 0
      s.responsesCacheTime = 0
      s.responsesLoading = false
      s.submitResponseModalOpen = false
      // Tenant
      s.tenantInfo = null
      s.tenantLoading = false
      s.tenantError = null
      // Products
      s.products = []
      s.customFieldDefs = []
      s.productsLoading = false
      s.productsError = null
      s.customFieldDefsError = null
      s.productOps = new Map()
      // Admin
      s.adminUsers = []
      s.adminUsersLoading = false
      s.adminUsersError = null
      s.adminServerConfig = {}
      s.adminServerConfigOriginal = {}
      s.adminServerConfigLoading = false
      s.adminServerConfigError = null
      // Schema library
      s.schemaId = null
      s.schemaName = ''
      s.schemaVisibility = 'private'
      s.schemaLoading = false
      s.schemaSaving = false
      s.schemaPendingCreate = false
      s.schemaError = null
      s.schemaUpdatedAt = null
      s.schemaList = []
    })
    useDataBrowserStore.getState().setSource(null)
  },
})
