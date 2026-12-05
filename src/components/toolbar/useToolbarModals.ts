import { useCallback, useRef, useState } from 'react'
import { useDropdownDismiss } from './toolbarMenuUtils'

/**
 * Dialog and file-menu open-state management for the Toolbar.
 * Per-group dropdowns (zoom, align, z-order, preview, export, user) live inside
 * their respective subcomponents so toggling them does not re-render ToolbarDialogs.
 */
export function useToolbarModals() {
  const [showSaveDialog, setShowSaveDialog] = useState(false)
  const [isSavingNew, setIsSavingNew] = useState(false)
  const [showServerSettings, setShowServerSettings] = useState(false)
  const [showOpenMenu, setShowOpenMenu] = useState(false)
  const [showSaveMenu, setShowSaveMenu] = useState(false)
  const [showDataModal, setShowDataModal] = useState(false)
  const [showManagerModal, setShowManagerModal] = useState(false)
  const [showVariantDialog, setShowVariantDialog] = useState(false)
  const [showOpenLocalConfirm, setShowOpenLocalConfirm] = useState(false)
  const [showOpenServerConfirm, setShowOpenServerConfirm] = useState(false)
  const [showDeleteHeaderConfirm, setShowDeleteHeaderConfirm] = useState(false)
  const [showDeleteFooterConfirm, setShowDeleteFooterConfirm] = useState(false)
  const [showValidationWarnConfirm, setShowValidationWarnConfirm] = useState(false)
  const [validationWarnings, setValidationWarnings] = useState<string[]>([])

  const fileInputRef = useRef<HTMLInputElement>(null)
  const openMenuRef = useRef<HTMLDivElement>(null)
  const saveMenuRef = useRef<HTMLDivElement>(null)

  const closeOpenMenu = useCallback(() => setShowOpenMenu(false), [])
  const closeSaveMenu = useCallback(() => setShowSaveMenu(false), [])

  useDropdownDismiss(openMenuRef, showOpenMenu, closeOpenMenu)
  useDropdownDismiss(saveMenuRef, showSaveMenu, closeSaveMenu)

  return {
    showSaveDialog, setShowSaveDialog,
    isSavingNew, setIsSavingNew,
    showServerSettings, setShowServerSettings,
    showOpenMenu, setShowOpenMenu,
    showSaveMenu, setShowSaveMenu,
    showDataModal, setShowDataModal,
    showManagerModal, setShowManagerModal,
    showVariantDialog, setShowVariantDialog,
    showOpenLocalConfirm, setShowOpenLocalConfirm,
    showOpenServerConfirm, setShowOpenServerConfirm,
    showDeleteHeaderConfirm, setShowDeleteHeaderConfirm,
    showDeleteFooterConfirm, setShowDeleteFooterConfirm,
    showValidationWarnConfirm, setShowValidationWarnConfirm,
    validationWarnings, setValidationWarnings,
    fileInputRef,
    openMenuRef,
    saveMenuRef,
    closeSaveMenu,
  }
}
