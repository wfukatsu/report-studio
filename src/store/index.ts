/**
 * Combined Zustand store — composes all slices into a single store instance.
 *
 * Import `useReportStore` from here (or from the `reportStore` shim).
 * Import selectors from `./selectors`.
 */

import { create } from 'zustand'
import { immer } from 'zustand/middleware/immer'
import { enableMapSet } from 'immer'
import type { StateCreator } from 'zustand'

// productSlice keeps its per-entity operation lock in a Map held in immer state.
// immer only drafts Map/Set when this plugin is enabled — without it, any produce
// that touches `productOps` throws "plugin for 'MapSet' has not been loaded" (#223).
enableMapSet()
import type { StoreState } from './types'
import { createLayoutSlice } from './layoutSlice'
import { createLayerSlice } from './layerSlice'
import { createClipboardSlice } from './clipboardSlice'
import { createRulesSlice } from './rulesSlice'
import { createHistorySlice, snapshotPages } from './historySlice'
import { createUISlice } from './uiSlice'
import { createComputedSlice } from './computedSlice'
import { createSchemaSlice } from './schemaSlice'
import { createVariantsSlice } from './variantsSlice'
import { createResponsesSlice } from './responsesSlice'
import { createAuthSlice } from './authSlice'
import { createOrchestrationSlice } from './orchestrationSlice'
import { createTenantSlice } from './tenantSlice'
import { createProductSlice } from './productSlice'
import { createAdminSlice } from './adminSlice'
import { setOnUnauthorized } from '@/api/authEvents'

type ImmerStateCreator = StateCreator<StoreState, [['zustand/immer', never]]>

// Build the combined store
export const useReportStore = create<StoreState>()(
  immer(((...a: Parameters<ImmerStateCreator>) => {
    const layout = createLayoutSlice(...a)
    const layer = createLayerSlice(...a)
    const clipboard = createClipboardSlice(...a)
    const rules = createRulesSlice(...a)
    const history = createHistorySlice(...a)
    const ui = createUISlice(...a)
    const computed = createComputedSlice(...a)
    const schema = createSchemaSlice(...a)
    const variants = createVariantsSlice(...a)
    const responses = createResponsesSlice(...a)
    const auth = createAuthSlice(...a)
    const tenant = createTenantSlice(...a)
    const product = createProductSlice(...a)
    const admin = createAdminSlice(...a)
    const orchestration = createOrchestrationSlice(...a)

    // Initialize history from layout.definition so history[0] shares the exact
    // initial page UUID with layout.selection.activePageId (#552).
    const initialHistory = [
      snapshotPages(
        layout.definition.pages,
        layout.definition.schema,
        layout.definition.calculationRules,
        layout.definition.validationRules,
        layout.definition.pageSettings,
      ),
    ]

    return {
      ...layout,
      ...layer,
      ...clipboard,
      ...rules,
      ...history,
      ...ui,
      ...computed,
      ...schema,
      ...variants,
      ...responses,
      ...auth,
      ...tenant,
      ...product,
      ...admin,
      ...orchestration,
      // Override initial history state with populated snapshot
      history: initialHistory,
      historyIndex: 0,
    }
  }) as ImmerStateCreator),
)

// Global 401 session-expiry handler (#552): when a non-auth API call returns 401
// while a user is signed in, clear currentUser and reset user-scoped state so
// LoginModal reappears immediately on any tab.
setOnUnauthorized(() => {
  const state = useReportStore.getState()
  if (state.currentUser !== null) {
    const prevUserId = state.currentUser.userId
    useReportStore.setState({ currentUser: null })
    state.resetForUserSwitch(prevUserId)
  }
})

// Re-export selectors and types for convenience
export { selectActivePageId, selectActivePage, selectSelectedElements, flattenPageElements } from './selectors'
export type { AlignmentType, ZOrderAction } from './types'
