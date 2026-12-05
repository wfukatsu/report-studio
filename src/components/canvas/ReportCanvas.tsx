import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { PanelTop } from 'lucide-react'
import { useDragSelect } from '@/hooks/useDragSelect'
import { useShiftKeyTracker } from '@/hooks/useShiftKeyTracker'
import { constrainDelta } from '@/lib/axisConstraint'
import {
  DndContext,
  PointerSensor,
  useSensor,
  useSensors,
  type DragEndEvent,
  type Modifier,
} from '@dnd-kit/core'
import { restrictToParentElement } from '@dnd-kit/modifiers'
import { useShallow } from 'zustand/shallow'
import { useReportStore, selectActivePage, flattenPageElements } from '@/store/reportStore'
import { clearHistoryTimer } from '@/store/historyTimer'
import { useResolvedData } from '@/hooks/useResolvedData'
import { SectionContainer } from './SectionContainer'
import { snapAxis } from './canvasGeometry'
import { ContextMenu, type ContextMenuState } from './ContextMenu'
import { useCanvasDropHandlers } from './useCanvasDropHandlers'
import {
  CanvasGridOverlay,
  CanvasMarginOverlay,
  CanvasPageEdgeGuides,
  CanvasTrimMarks,
  HorizontalRuler,
  VerticalRuler,
} from './CanvasRulersAndGuides'
import { mmToPx, pxToMm } from '@/lib/paperSizes'
import type { PageDef } from '@/types'
import { RULER_SIZE, CANVAS_PADDING } from '@/config/constants'

interface Props {
  readonly?: boolean
  pageOverride?: PageDef
  dataOverride?: Record<string, unknown>
  canvasRef?: React.RefObject<HTMLDivElement | null>
}

export function ReportCanvas({
  readonly = false,
  pageOverride,
  dataOverride,
  canvasRef,
}: Props) {
  const { t } = useTranslation('components')
  const activePage = useReportStore(selectActivePage)
  const selectedIds = useReportStore(useShallow((s) => s.selection.selectedElementIds))
  const selectElement = useReportStore((s) => s.selectElement)
  const clearSelection = useReportStore((s) => s.clearSelection)
  const setSelectionIds = useReportStore((s) => s.setSelectionIds)
  const moveElement = useReportStore((s) => s.moveElement)
  const pushHistory = useReportStore((s) => s.pushHistory)
  const resizeElement = useReportStore((s) => s.resizeElement)
  const updateElement = useReportStore((s) => s.updateElement)
  const removeElement = useReportStore((s) => s.removeElement)
  const duplicateElement = useReportStore((s) => s.duplicateElement)
  const copyElements = useReportStore((s) => s.copyElements)
  const cutElements = useReportStore((s) => s.cutElements)
  const pasteElements = useReportStore((s) => s.pasteElements)
  const setZOrder = useReportStore((s) => s.setZOrder)
  const clipboard = useReportStore((s) => s.clipboard)
  const addElement = useReportStore((s) => s.addElement)
  const setElementSchemaBinding = useReportStore((s) => s.setElementSchemaBinding)
  const groupSelectedElements = useReportStore((s) => s.groupSelectedElements)
  const pages = useReportStore(useShallow((s) => s.definition.pages))
  const zoom = useReportStore((s) => (readonly ? s.previewZoom : s.editorZoom))
  const showGrid = useReportStore((s) => s.showGrid)
  const showTrimMarks = useReportStore((s) => s.showTrimMarks)
  const showMarginGuide = useReportStore((s) => s.showMarginGuide)
  const margins = useReportStore((s) => s.definition.pageSettings.margins)
  const snapToGrid = useReportStore((s) => s.snapToGrid)
  const gridSize = useReportStore((s) => s.gridSize)
  const headerEditMode = useReportStore((s) => s.headerEditMode)
  const setHeaderEditMode = useReportStore((s) => s.setHeaderEditMode)
  const updateSectionHeight = useReportStore((s) => s.updateSectionHeight)

  const page = pageOverride ?? activePage
  const data = useResolvedData(dataOverride)
  const totalPages = pages.length
  const pageIndex = page ? pages.findIndex((p) => p.id === page.id) + 1 : 1

  const internalRef = useRef<HTMLDivElement>(null)
  const ref = canvasRef ?? internalRef
  const shiftRef = useShiftKeyTracker()

  const axisConstraintModifier = useCallback<Modifier>(
    ({ transform }) => {
      if (!shiftRef.current) return transform
      if (Math.abs(transform.x) >= Math.abs(transform.y)) {
        return { ...transform, y: 0 }
      }
      return { ...transform, x: 0 }
    },
    [shiftRef],
  )

  const sensors = useSensors(useSensor(PointerSensor, { activationConstraint: { distance: 4 } }))

  const {
    marquee,
    onPointerDown: onMarqueePointerDown,
    onPointerMove: onMarqueePointerMove,
    onPointerUp: onMarqueePointerUp,
    consumeClickIfDragSelected,
  } = useDragSelect({
    sections: page?.sections ?? [],
    zoom,
    readonly,
    onSelectIds: setSelectionIds,
    currentSelectedIds: selectedIds,
  })

  const {
    dropHighlightId,
    clearDropHighlight,
    handlePaletteDragOver,
    handleCanvasDrop,
  } = useCanvasDropHandlers({
    page,
    canvasRef: ref,
    zoom,
    snapToGrid,
    gridSize,
    margins,
    addElement,
    updateElement,
    setElementSchemaBinding,
  })

  const selectedIdSet = useMemo(() => new Set(selectedIds), [selectedIds])
  const [contextMenu, setContextMenu] = useState<ContextMenuState | null>(null)

  // ⌘G / Ctrl+G — group selected elements (skip when a text input has focus)
  useEffect(() => {
    if (readonly) return
    const handleKeyDown = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement
      if (
        target.tagName === 'INPUT' ||
        target.tagName === 'TEXTAREA' ||
        target.isContentEditable
      ) return
      if ((e.metaKey || e.ctrlKey) && e.key === 'g') {
        e.preventDefault()
        if (activePage) groupSelectedElements(activePage.id)
      }
    }
    document.addEventListener('keydown', handleKeyDown)
    return () => document.removeEventListener('keydown', handleKeyDown)
  }, [readonly, activePage, groupSelectedElements])

  const getActivePage = useCallback(() => {
    const state = useReportStore.getState()
    const id = state.selection.activePageId
    return state.definition.pages.find((p) => p.id === id) ?? null
  }, [])

  const handleDragEnd = useCallback(
    (event: DragEndEvent) => {
      const currentPage = getActivePage()
      if (!currentPage || !event.delta) return
      const el = flattenPageElements(currentPage).find((e) => e.id === event.active.id)
      if (!el) return
      const constrained = constrainDelta(event.delta, shiftRef.current)
      const newX = el.position.x + pxToMm(constrained.x / zoom)
      const newY = el.position.y + pxToMm(constrained.y / zoom)
      const snappedX = snapAxis(newX, el.size.width, margins?.left ?? 0, margins?.right ?? 0, currentPage.width, snapToGrid, gridSize)
      const snappedY = snapAxis(newY, el.size.height, margins?.top ?? 0, margins?.bottom ?? 0, currentPage.height, snapToGrid, gridSize)
      moveElement(currentPage.id, el.id, { x: snappedX, y: snappedY })
      clearHistoryTimer()
      pushHistory()
    },
    [getActivePage, moveElement, pushHistory, zoom, snapToGrid, gridSize, margins, shiftRef],
  )

  const handleResize = useCallback(
    (elementId: string, size: { width: number; height: number }) => {
      const activePageId = useReportStore.getState().selection.activePageId
      if (!activePageId) return
      resizeElement(activePageId, elementId, size)
    },
    [resizeElement],
  )

  const handleMove = useCallback(
    (elementId: string, position: { x: number; y: number }) => {
      const currentPage = getActivePage()
      if (!currentPage) return
      const el = flattenPageElements(currentPage).find((e) => e.id === elementId)
      const snappedX = snapAxis(position.x, el?.size.width, margins?.left ?? 0, margins?.right ?? 0, currentPage.width, snapToGrid, gridSize)
      const snappedY = snapAxis(position.y, el?.size.height, margins?.top ?? 0, margins?.bottom ?? 0, currentPage.height, snapToGrid, gridSize)
      moveElement(currentPage.id, elementId, { x: snappedX, y: snappedY })
    },
    [getActivePage, moveElement, snapToGrid, gridSize, margins],
  )

  const handleResizeSection = useCallback(
    (sectionId: string, newHeightMm: number) => {
      const activePageId = useReportStore.getState().selection.activePageId
      if (!activePageId) return
      updateSectionHeight(activePageId, sectionId, newHeightMm)
    },
    [updateSectionHeight],
  )

  const handleContextMenuClose = useCallback(() => setContextMenu(null), [])

  const ctxEl = contextMenu && page
    ? flattenPageElements(page).find((e) => e.id === contextMenu.elementId) ?? null
    : null

  const pageWidth = page?.width ?? 0
  const pageHeight = page?.height ?? 0
  const { hTicks, vTicks, gridLinePxH, gridLinePxV } = useMemo(() => {
    const hTicks: number[] = []
    for (let mm = 0; mm <= pageWidth; mm += 10) hTicks.push(mm)
    const vTicks: number[] = []
    for (let mm = 0; mm <= pageHeight; mm += 10) vTicks.push(mm)
    const gridLinePxH: number[] = []
    for (let mm = 0; mm <= pageWidth; mm += gridSize) gridLinePxH.push(mmToPx(mm))
    const gridLinePxV: number[] = []
    for (let mm = 0; mm <= pageHeight; mm += gridSize) gridLinePxV.push(mmToPx(mm))
    return { hTicks, vTicks, gridLinePxH, gridLinePxV }
  }, [pageWidth, pageHeight, gridSize])

  if (!page) return null

  const canvasWidthPx = mmToPx(page.width)
  const canvasHeightPx = mmToPx(page.height)
  const pw = canvasWidthPx * zoom
  const ph = canvasHeightPx * zoom

  const contextMenuEl = (
    <ContextMenu
      menu={contextMenu}
      pageId={page.id}
      onClose={handleContextMenuClose}
      onCopy={() => copyElements(page.id, contextMenu ? [contextMenu.elementId] : [])}
      onCut={() => cutElements(page.id, contextMenu ? [contextMenu.elementId] : [])}
      onPaste={() => pasteElements(page.id)}
      onDuplicate={() => { if (contextMenu) duplicateElement(page.id, contextMenu.elementId) }}
      onDelete={() => { if (contextMenu) removeElement(page.id, contextMenu.elementId) }}
      onToggleLock={() => { if (ctxEl) updateElement(page.id, ctxEl.id, { locked: !ctxEl.locked }) }}
      onToggleVisible={() => { if (ctxEl) updateElement(page.id, ctxEl.id, { visible: !ctxEl.visible }) }}
      onZOrder={(order) => { if (contextMenu) setZOrder(page.id, contextMenu.elementId, order) }}
      onGroup={selectedIds.length >= 2 ? () => groupSelectedElements(page.id) : undefined}
      hasPaste={!!clipboard && clipboard.length > 0}
    />
  )

  const paperEl = (
    <DndContext
      sensors={sensors}
      modifiers={readonly ? [] : [restrictToParentElement, axisConstraintModifier]}
      onDragEnd={handleDragEnd}
    >
      <div
        ref={ref}
        className="report-page"
        style={{
          position: 'relative',
          width: canvasWidthPx,
          height: canvasHeightPx,
          background: page.background,
          boxShadow: '0 4px 24px rgba(0,0,0,0.12)',
          flexShrink: 0,
          overflow: 'hidden',
          transform: `scale(${zoom})`,
          transformOrigin: 'top left',
        }}
        onClick={() => { if (!readonly && !consumeClickIfDragSelected()) clearSelection() }}
        onContextMenu={(e) => { if (!readonly) e.preventDefault() }}
        onPointerDown={onMarqueePointerDown}
        onPointerMove={onMarqueePointerMove}
        onPointerUp={onMarqueePointerUp}
        onDragOver={readonly ? undefined : handlePaletteDragOver}
        onDragLeave={readonly ? undefined : clearDropHighlight}
        onDrop={readonly ? undefined : handleCanvasDrop}
      >
        {showGrid && !readonly && (
          <CanvasGridOverlay
            gridLinePxH={gridLinePxH}
            gridLinePxV={gridLinePxV}
            canvasWidthPx={canvasWidthPx}
            canvasHeightPx={canvasHeightPx}
          />
        )}
        {showMarginGuide && !readonly && margins && (
          <CanvasMarginOverlay
            margins={margins}
            canvasWidthPx={canvasWidthPx}
            canvasHeightPx={canvasHeightPx}
          />
        )}
        {page.sections.map((section) => (
          <SectionContainer
            key={section.id}
            section={section}
            pageId={page.id}
            selectedIds={selectedIdSet}
            dropHighlightId={dropHighlightId}
            onSelectElement={selectElement}
            onMoveElement={handleMove}
            onResizeElement={handleResize}
            onResizeSection={!readonly && headerEditMode && section.sectionType !== 'body' ? handleResizeSection : undefined}
            onContextMenu={setContextMenu}
            data={data}
            readonly={readonly}
            zoom={zoom}
            pageIndex={pageIndex}
            totalPages={totalPages}
          />
        ))}
        {marquee && (
          <div
            style={{
              position: 'absolute',
              left: marquee.x,
              top: marquee.y,
              width: marquee.width,
              height: marquee.height,
              border: '1px solid hsl(var(--primary))',
              backgroundColor: 'hsl(var(--primary) / 0.08)',
              pointerEvents: 'none',
              zIndex: 9999,
            }}
          />
        )}
      </div>
    </DndContext>
  )

  return (
    <div style={{ width: '100%', height: '100%', overflow: 'auto', position: 'relative' }}>
      {!readonly && <CanvasPageEdgeGuides pw={pw} ph={ph} />}
      <HorizontalRuler hTicks={hTicks} canvasWidthPx={canvasWidthPx} zoom={zoom} />

      {!readonly && headerEditMode && (
        <div
          style={{
            position: 'sticky',
            top: RULER_SIZE,
            zIndex: 10,
            display: 'flex',
            alignItems: 'center',
            gap: '8px',
            padding: '5px 12px',
            background: '#fffbeb',
            borderBottom: '1px solid #fcd34d',
            color: '#92400e',
            fontSize: '12px',
          }}
          role="status"
          aria-live="polite"
        >
          <PanelTop style={{ width: 14, height: 14, flexShrink: 0 }} />
          <span style={{ flex: 1 }}>{t('canvas.reportCanvas.headerFooterEditMode')}</span>
          <button
            onClick={() => setHeaderEditMode(false)}
            style={{
              padding: '2px 8px',
              fontSize: '11px',
              border: '1px solid #fcd34d',
              borderRadius: '4px',
              background: 'white',
              color: '#92400e',
              cursor: 'pointer',
            }}
            aria-label={t('canvas.reportCanvas.exitHeaderFooterEditMode')}
          >
            {t('canvas.reportCanvas.exitEdit')}
          </button>
        </div>
      )}

      <div style={{ display: 'flex' }}>
        <VerticalRuler vTicks={vTicks} canvasHeightPx={canvasHeightPx} zoom={zoom} />
        <div style={{ padding: CANVAS_PADDING }}>
          <div style={{ position: 'relative' }}>
            {showTrimMarks && (
              <CanvasTrimMarks canvasWidthPx={canvasWidthPx} canvasHeightPx={canvasHeightPx} zoom={zoom} />
            )}
            {paperEl}
          </div>
          {contextMenuEl}
        </div>
      </div>
    </div>
  )
}
