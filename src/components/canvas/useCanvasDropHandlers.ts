import { useCallback, useState, type DragEvent } from 'react'
import { useTranslation } from 'react-i18next'
import { toast } from 'sonner'
import { pxToMm } from '@/lib/paperSizes'
import { PALETTE_ITEM_MAP } from '@/components/sidebar/ElementPalette'
import { SCHEMA_FIELD_MIME, SCHEMA_GROUP_MIME } from '@/components/bindingEditor/types'
import type { SchemaFieldDragPayload, SchemaGroupDragPayload } from '@/components/bindingEditor/types'
import { createDataFieldFromSchema } from '@/lib/elementFactories'
import type { PageDef, ReportElement } from '@/types'
import { snapAxis, findSectionAtY, topmostElementAt } from './canvasGeometry'
import {
  SCHEMA_DROP_BINDABLE_TYPES,
  REPEATING_CONTAINER_TYPES,
  buildBandColumnsPatch,
  resolveCollisionFreePosition,
  type BandLike,
} from './schemaDrop'

interface Margins {
  top: number
  right: number
  bottom: number
  left: number
}

interface UseCanvasDropHandlersParams {
  page: PageDef | null | undefined
  canvasRef: React.RefObject<HTMLDivElement | null>
  zoom: number
  snapToGrid: boolean
  gridSize: number
  margins?: Margins
  addElement: (pageId: string, element: ReportElement, sectionId?: string) => void
  updateElement: (pageId: string, elementId: string, patch: Partial<ReportElement>) => void
  setElementSchemaBinding: (pageId: string, elementId: string, fieldId: string | undefined) => void
}

/**
 * Palette, schema-field, and schema-group drag/drop handlers extracted from ReportCanvas.
 */
export function useCanvasDropHandlers({
  page,
  canvasRef,
  zoom,
  snapToGrid,
  gridSize,
  margins,
  addElement,
  updateElement,
  setElementSchemaBinding,
}: UseCanvasDropHandlersParams) {
  const { t } = useTranslation('components')
  const [dropHighlightId, setDropHighlightId] = useState<string | null>(null)
  const clearDropHighlight = useCallback(() => setDropHighlightId(null), [])

  const handlePaletteDragOver = useCallback(
    (e: DragEvent<HTMLDivElement>) => {
      const isSchema =
        e.dataTransfer.types.includes(SCHEMA_FIELD_MIME) ||
        e.dataTransfer.types.includes(SCHEMA_GROUP_MIME)
      if (e.dataTransfer.types.includes('application/rds-palette') || isSchema) {
        e.preventDefault()
        e.dataTransfer.dropEffect = 'copy'
      }

      // Hit-test for repeatingBand/List highlight during schema field/group drag
      if (isSchema && page && canvasRef.current) {
        const rect = canvasRef.current.getBoundingClientRect()
        const xMm = pxToMm((e.clientX - rect.left) / zoom)
        const yMm = pxToMm((e.clientY - rect.top) / zoom)

        const { section: targetSection, relativeY } = findSectionAtY(page.sections, yMm)
        const hit = topmostElementAt(
          targetSection?.elements ?? [],
          xMm,
          relativeY,
          (el) => el.type === 'repeatingBand' || el.type === 'repeatingList',
        )
        setDropHighlightId(hit?.id ?? null)
      }
    },
    [page, zoom, canvasRef],
  )

  const handlePaletteDrop = useCallback(
    (e: DragEvent<HTMLDivElement>) => {
      const paletteType = e.dataTransfer.getData('application/rds-palette')
      if (!paletteType || !page) return
      const createElement = PALETTE_ITEM_MAP[paletteType]
      if (!createElement) return
      e.preventDefault()

      const canvasEl = canvasRef.current
      if (!canvasEl) return
      const rect = canvasEl.getBoundingClientRect()
      const xMm = pxToMm((e.clientX - rect.left) / zoom)
      const yMm = pxToMm((e.clientY - rect.top) / zoom)

      const { section: targetSection, relativeY } = findSectionAtY(page.sections, yMm)
      const sectionId = targetSection?.id
      const sectionH = targetSection?.height ?? page.height
      const clampedX = Math.max(0, Math.min(xMm, page.width))
      const clampedY = Math.max(0, Math.min(relativeY, sectionH))

      const finalX = snapAxis(clampedX, undefined, margins?.left ?? 0, margins?.right ?? 0, page.width, snapToGrid, gridSize)
      const finalY = snapAxis(clampedY, undefined, margins?.top ?? 0, margins?.bottom ?? 0, page.height, snapToGrid, gridSize)

      const el = createElement()
      const pos = resolveCollisionFreePosition(
        finalX, finalY, el.size, targetSection?.elements ?? [], page.width, sectionH,
      )
      addElement(page.id, { ...el, position: pos }, sectionId)
    },
    [page, zoom, snapToGrid, gridSize, margins, addElement, canvasRef],
  )

  const handleSchemaFieldDrop = useCallback(
    (e: DragEvent<HTMLDivElement>) => {
      const raw = e.dataTransfer.getData(SCHEMA_FIELD_MIME)
      if (!raw || !page) return

      let payload: SchemaFieldDragPayload
      try {
        payload = JSON.parse(raw)
      } catch {
        return
      }
      e.preventDefault()

      const canvasEl = canvasRef.current
      if (!canvasEl) return
      const rect = canvasEl.getBoundingClientRect()
      const xMm = pxToMm((e.clientX - rect.left) / zoom)
      const yMm = pxToMm((e.clientY - rect.top) / zoom)

      const { section: targetSection, relativeY } = findSectionAtY(page.sections, yMm)
      const sectionId = targetSection?.id
      const sectionH = targetSection?.height ?? page.height
      const sectionElements = targetSection?.elements ?? []

      const hitElement = topmostElementAt(sectionElements, xMm, relativeY) ?? null
      if (hitElement && SCHEMA_DROP_BINDABLE_TYPES.has(hitElement.type)) {
        setElementSchemaBinding(page.id, hitElement.id, payload.fieldId)
        return
      }

      if (hitElement && REPEATING_CONTAINER_TYPES.has(hitElement.type)) {
        const result = buildBandColumnsPatch(
          hitElement as ReportElement & BandLike,
          [{ fieldKey: payload.fieldKey, fieldLabel: payload.fieldLabel, fieldType: payload.fieldType }],
          payload.groupDataKey,
        )
        if (result) {
          updateElement(page.id, hitElement.id, result.patch)
          toast.success(t('canvas.reportCanvas.columnAdded', { label: payload.fieldLabel }))
        }
        return
      }

      const clampedX = Math.max(0, Math.min(xMm, page.width))
      const clampedY = Math.max(0, Math.min(relativeY, sectionH))
      const finalX = snapAxis(clampedX, undefined, margins?.left ?? 0, margins?.right ?? 0, page.width, snapToGrid, gridSize)
      const finalY = snapAxis(clampedY, undefined, margins?.top ?? 0, margins?.bottom ?? 0, page.height, snapToGrid, gridSize)

      const el = createDataFieldFromSchema({
        fieldId: payload.fieldId,
        fieldKey: payload.fieldKey,
        fieldLabel: payload.fieldLabel,
      })

      const pos = resolveCollisionFreePosition(
        finalX, finalY, el.size, sectionElements, page.width, sectionH,
      )
      addElement(page.id, { ...el, position: pos }, sectionId)
    },
    [page, zoom, snapToGrid, gridSize, margins, addElement, updateElement, setElementSchemaBinding, canvasRef, t],
  )

  const handleSchemaGroupDrop = useCallback(
    (e: DragEvent<HTMLDivElement>) => {
      const raw = e.dataTransfer.getData(SCHEMA_GROUP_MIME)
      if (!raw || !page) return

      let payload: SchemaGroupDragPayload
      try {
        payload = JSON.parse(raw)
      } catch {
        return
      }
      e.preventDefault()

      const canvasEl = canvasRef.current
      if (!canvasEl) return
      const rect = canvasEl.getBoundingClientRect()
      const xMm = pxToMm((e.clientX - rect.left) / zoom)
      const yMm = pxToMm((e.clientY - rect.top) / zoom)

      const { section: targetSection, relativeY } = findSectionAtY(page.sections, yMm)
      const sectionElements = targetSection?.elements ?? []
      const hitElement = topmostElementAt(sectionElements, xMm, relativeY) ?? null

      if (hitElement && REPEATING_CONTAINER_TYPES.has(hitElement.type)) {
        const result = buildBandColumnsPatch(
          hitElement as ReportElement & BandLike,
          payload.fields,
          payload.groupDataKey,
        )
        if (!result) return
        updateElement(page.id, hitElement.id, result.patch)
        toast.success(t('canvas.reportCanvas.columnsAdded', { n: result.addedCount }))
      }
    },
    [page, zoom, updateElement, canvasRef, t],
  )

  const handleCanvasDrop = useCallback(
    (e: DragEvent<HTMLDivElement>) => {
      setDropHighlightId(null)
      if (e.dataTransfer.types.includes(SCHEMA_GROUP_MIME)) {
        handleSchemaGroupDrop(e)
      } else if (e.dataTransfer.types.includes(SCHEMA_FIELD_MIME)) {
        handleSchemaFieldDrop(e)
      } else {
        handlePaletteDrop(e)
      }
    },
    [handleSchemaGroupDrop, handleSchemaFieldDrop, handlePaletteDrop],
  )

  return {
    dropHighlightId,
    clearDropHighlight,
    handlePaletteDragOver,
    handleCanvasDrop,
  }
}
