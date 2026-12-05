import { useCallback, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import {
  Undo2, Redo2, AlignLeft, AlignCenter, AlignRight,
  AlignStartVertical, AlignCenterVertical, AlignEndVertical,
  BringToFront, SendToBack, Copy, Clipboard, Scissors,
  ArrowUpToLine, ArrowDownToLine,
  AlignVerticalJustifyCenter, AlignHorizontalJustifyCenter,
  Layers, ChevronDown, Paintbrush, PaintBucket,
} from 'lucide-react'
import { useReportStore, selectActivePageId } from '@/store/reportStore'
import { useShallow } from 'zustand/shallow'
import { Divider, MenuButton, ToolbarButton } from './ToolbarPrimitives'
import { handleMenuKeyDown, useDropdownDismiss } from './toolbarMenuUtils'

/**
 * Edit toolbar group (Undo/Redo, Copy/Cut/Paste, Style Copy/Paste, Align, Z-Order).
 * Isolated so frequent selection/clipboard/history changes do not re-render unrelated toolbar groups.
 */
export function ToolbarEditGroup() {
  const { t } = useTranslation('toolbar')
  const undo = useReportStore((s) => s.undo)
  const redo = useReportStore((s) => s.redo)
  const historyIndex = useReportStore((s) => s.historyIndex)
  const historyLength = useReportStore((s) => s.history.length)

  const activePageId = useReportStore(selectActivePageId)
  const selectedIds = useReportStore(useShallow((s) => s.selection.selectedElementIds))
  const alignElements = useReportStore((s) => s.alignElements)
  const setZOrder = useReportStore((s) => s.setZOrder)
  const copyElements = useReportStore((s) => s.copyElements)
  const cutElements = useReportStore((s) => s.cutElements)
  const pasteElements = useReportStore((s) => s.pasteElements)
  const clipboard = useReportStore((s) => s.clipboard)

  const copyStyle = useReportStore((s) => s.copyStyle)
  const pasteStyle = useReportStore((s) => s.pasteStyle)
  const styleClipboard = useReportStore((s) => s.styleClipboard)

  const [showAlignMenu, setShowAlignMenu] = useState(false)
  const [showZOrderMenu, setShowZOrderMenu] = useState(false)
  const alignMenuRef = useRef<HTMLDivElement>(null)
  const zOrderMenuRef = useRef<HTMLDivElement>(null)
  const closeAlignMenu = useCallback(() => setShowAlignMenu(false), [])
  const closeZOrderMenu = useCallback(() => setShowZOrderMenu(false), [])
  useDropdownDismiss(alignMenuRef, showAlignMenu, closeAlignMenu)
  useDropdownDismiss(zOrderMenuRef, showZOrderMenu, closeZOrderMenu)

  const hasSelection = selectedIds.length > 0
  const hasMultiSelection = selectedIds.length >= 2
  const singleId = selectedIds[0]
  const hasSingleSelection = selectedIds.length === 1

  const handleAlign = (alignment: Parameters<typeof alignElements>[2]) => {
    if (!activePageId || selectedIds.length < 2) return
    alignElements(activePageId, selectedIds, alignment)
    setShowAlignMenu(false)
  }

  const handleZOrder = (order: Parameters<typeof setZOrder>[2]) => {
    if (!activePageId || !singleId) return
    setZOrder(activePageId, singleId, order)
    setShowZOrderMenu(false)
  }

  return (
    <>
      <ToolbarButton onClick={undo} disabled={historyIndex < 1} title={t('edit.undo')}>
        <Undo2 className="w-4 h-4" />
      </ToolbarButton>
      <ToolbarButton onClick={redo} disabled={historyIndex >= historyLength - 1} title={t('edit.redo')}>
        <Redo2 className="w-4 h-4" />
      </ToolbarButton>

      <Divider />

      <ToolbarButton
        onClick={() => activePageId && copyElements(activePageId, selectedIds)}
        disabled={!hasSelection}
        title={t('edit.copy')}
      >
        <Copy className="w-4 h-4" />
      </ToolbarButton>
      <ToolbarButton
        onClick={() => activePageId && cutElements(activePageId, selectedIds)}
        disabled={!hasSelection}
        title={t('edit.cut')}
      >
        <Scissors className="w-4 h-4" />
      </ToolbarButton>
      <ToolbarButton
        onClick={() => {
          if (activePageId) {
            pasteElements(activePageId)
            requestAnimationFrame(() => {
              const ids = useReportStore.getState().selection.selectedElementIds
              if (ids.length > 0) {
                const el = document.querySelector(`[data-element-id="${ids[0]}"]`)
                el?.scrollIntoView({ block: 'nearest', inline: 'nearest', behavior: 'smooth' })
              }
            })
          }
        }}
        disabled={!clipboard || clipboard.length === 0}
        title={t('edit.paste')}
      >
        <Clipboard className="w-4 h-4" />
      </ToolbarButton>

      <Divider />

      {/* Style copy / paste */}
      <ToolbarButton
        onClick={() => activePageId && singleId && copyStyle(activePageId, singleId)}
        disabled={!hasSingleSelection}
        title={t('edit.copyStyle')}
        indicator={!!styleClipboard}
      >
        <Paintbrush className="w-4 h-4" />
      </ToolbarButton>
      <ToolbarButton
        onClick={() => activePageId && pasteStyle(activePageId, selectedIds)}
        disabled={!hasSelection || !styleClipboard}
        title={t('edit.pasteStyle')}
      >
        <PaintBucket className="w-4 h-4" />
      </ToolbarButton>

      <Divider />

      {/* Alignment dropdown */}
      <div className="relative" ref={alignMenuRef}>
        <ToolbarButton
          onClick={() => setShowAlignMenu((v) => !v)}
          disabled={selectedIds.length < 2}
          title={selectedIds.length < 2 ? t('align.titleDisabled') : t('align.title')}
          active={showAlignMenu}
          ariaExpanded={showAlignMenu}
          ariaHasPopup="menu"
        >
          <AlignCenter className="w-4 h-4" />
          <ChevronDown className="w-3 h-3 ml-0.5" />
        </ToolbarButton>
        {showAlignMenu && (
          <div role="menu" className="absolute top-9 left-0 bg-popover border rounded shadow-lg z-50 py-1 min-w-[160px]" onKeyDown={handleMenuKeyDown}>
            <MenuButton onClick={() => handleAlign('left')} disabled={!hasMultiSelection} icon={<AlignLeft className="w-4 h-4" />} label={t('align.left')} />
            <MenuButton onClick={() => handleAlign('centerH')} disabled={!hasMultiSelection} icon={<AlignCenter className="w-4 h-4" />} label={t('align.centerH')} />
            <MenuButton onClick={() => handleAlign('right')} disabled={!hasMultiSelection} icon={<AlignRight className="w-4 h-4" />} label={t('align.right')} />
            <div className="border-t my-1" />
            <MenuButton onClick={() => handleAlign('top')} disabled={!hasMultiSelection} icon={<AlignStartVertical className="w-4 h-4" />} label={t('align.top')} />
            <MenuButton onClick={() => handleAlign('centerV')} disabled={!hasMultiSelection} icon={<AlignCenterVertical className="w-4 h-4" />} label={t('align.centerV')} />
            <MenuButton onClick={() => handleAlign('bottom')} disabled={!hasMultiSelection} icon={<AlignEndVertical className="w-4 h-4" />} label={t('align.bottom')} />
            <div className="border-t my-1" />
            <MenuButton onClick={() => handleAlign('distributeH')} disabled={!hasMultiSelection} icon={<AlignHorizontalJustifyCenter className="w-4 h-4" />} label={t('align.distributeH')} />
            <MenuButton onClick={() => handleAlign('distributeV')} disabled={!hasMultiSelection} icon={<AlignVerticalJustifyCenter className="w-4 h-4" />} label={t('align.distributeV')} />
          </div>
        )}
      </div>

      {/* Z-order dropdown */}
      <div className="relative" ref={zOrderMenuRef}>
        <ToolbarButton
          onClick={() => setShowZOrderMenu((v) => !v)}
          title={t('zorder.title')}
          active={showZOrderMenu}
          ariaExpanded={showZOrderMenu}
          ariaHasPopup="menu"
        >
          <Layers className="w-4 h-4" />
          <ChevronDown className="w-3 h-3 ml-0.5" />
        </ToolbarButton>
        {showZOrderMenu && (
          <div role="menu" className="absolute top-9 left-0 bg-popover border rounded shadow-lg z-50 py-1 min-w-[140px]" onKeyDown={handleMenuKeyDown}>
            <MenuButton onClick={() => handleZOrder('front')} disabled={!hasSelection} icon={<BringToFront className="w-4 h-4" />} label={t('zorder.front')} />
            <MenuButton onClick={() => handleZOrder('forward')} disabled={!hasSelection} icon={<ArrowUpToLine className="w-4 h-4" />} label={t('zorder.forward')} />
            <MenuButton onClick={() => handleZOrder('backward')} disabled={!hasSelection} icon={<ArrowDownToLine className="w-4 h-4" />} label={t('zorder.backward')} />
            <MenuButton onClick={() => handleZOrder('back')} disabled={!hasSelection} icon={<SendToBack className="w-4 h-4" />} label={t('zorder.back')} />
          </div>
        )}
      </div>
    </>
  )
}
