import { describe, it, expect, vi, beforeEach } from 'vitest'
import { act, renderHook } from '@testing-library/react'
import type { DragEvent } from 'react'
import { useCanvasDropHandlers } from './useCanvasDropHandlers'
import { SCHEMA_FIELD_MIME, SCHEMA_GROUP_MIME } from '@/components/bindingEditor/types'
import type { PageDef, ReportElement } from '@/types'

vi.mock('sonner', () => ({
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
}))

function makePage(elements: ReportElement[] = []): PageDef {
  return {
    id: 'page-1',
    name: 'Page 1',
    width: 210,
    height: 297,
    background: '#ffffff',
    sections: [
      {
        id: 'sec-body',
        sectionType: 'body',
        name: 'Body',
        height: 297,
        elements,
      },
    ],
  }
}

function makeCanvasRef() {
  const div = document.createElement('div')
  div.getBoundingClientRect = () => ({
    left: 0,
    top: 0,
    right: 794,
    bottom: 1123,
    width: 794,
    height: 1123,
    x: 0,
    y: 0,
    toJSON: () => ({}),
  })
  return { current: div }
}

function makeDragEvent(data: Record<string, string>, clientX = 100, clientY = 100): DragEvent<HTMLDivElement> {
  return {
    clientX,
    clientY,
    preventDefault: vi.fn(),
    dataTransfer: {
      types: Object.keys(data),
      getData: (type: string) => data[type] ?? '',
      dropEffect: 'none',
    },
  } as unknown as DragEvent<HTMLDivElement>
}

describe('useCanvasDropHandlers', () => {
  const addElement = vi.fn()
  const updateElement = vi.fn()
  const setElementSchemaBinding = vi.fn()

  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('adds a palette element on palette drop', () => {
    const page = makePage()
    const { result } = renderHook(() =>
      useCanvasDropHandlers({
        page,
        canvasRef: makeCanvasRef(),
        zoom: 1,
        snapToGrid: false,
        gridSize: 5,
        addElement,
        updateElement,
        setElementSchemaBinding,
      }),
    )

    const ev = makeDragEvent({ 'application/rds-palette': 'text' })
    act(() => result.current.handleCanvasDrop(ev))

    expect(ev.preventDefault).toHaveBeenCalled()
    expect(addElement).toHaveBeenCalledTimes(1)
    expect(addElement.mock.calls[0][0]).toBe('page-1')
    expect(addElement.mock.calls[0][1].type).toBe('text')
  })

  it('creates a dataField on empty canvas schema field drop and binds on hit', () => {
    const existingText = {
      id: 'txt-1',
      type: 'text',
      position: { x: 10, y: 10 },
      size: { width: 50, height: 20 },
      zIndex: 1,
      visible: true,
      locked: false,
      content: 'hi',
      style: {},
    } as unknown as ReportElement

    const page = makePage([existingText])
    const { result } = renderHook(() =>
      useCanvasDropHandlers({
        page,
        canvasRef: makeCanvasRef(),
        zoom: 1,
        snapToGrid: false,
        gridSize: 5,
        addElement,
        updateElement,
        setElementSchemaBinding,
      }),
    )

    const payload = JSON.stringify({
      fieldId: 'f-1',
      fieldKey: 'customerName',
      fieldLabel: '顧客名',
      fieldType: 'string',
      groupDataKey: 'master',
    })

    // Drop on top of existingText (~25mm, 15mm -> ~95px, 57px)
    act(() => result.current.handleCanvasDrop(makeDragEvent({ [SCHEMA_FIELD_MIME]: payload }, 95, 57)))
    expect(setElementSchemaBinding).toHaveBeenCalledWith('page-1', 'txt-1', 'f-1')

    // Drop on empty area (~100mm, 100mm -> ~378px, 378px)
    act(() => result.current.handleCanvasDrop(makeDragEvent({ [SCHEMA_FIELD_MIME]: payload }, 378, 378)))
    expect(addElement).toHaveBeenCalledTimes(1)
    expect(addElement.mock.calls[0][1].type).toBe('dataField')
  })

  it('highlights repeatingBand on dragOver and appends columns on schema group drop', () => {
    const band = {
      id: 'band-1',
      type: 'repeatingBand',
      position: { x: 10, y: 10 },
      size: { width: 100, height: 40 },
      zIndex: 1,
      visible: true,
      locked: false,
      dataSource: '',
      columns: [],
    } as unknown as ReportElement

    const page = makePage([band])
    const { result } = renderHook(() =>
      useCanvasDropHandlers({
        page,
        canvasRef: makeCanvasRef(),
        zoom: 1,
        snapToGrid: false,
        gridSize: 5,
        addElement,
        updateElement,
        setElementSchemaBinding,
      }),
    )

    const groupPayload = JSON.stringify({
      groupDataKey: 'items',
      fields: [
        { fieldKey: 'name', fieldLabel: '品名', fieldType: 'string' },
        { fieldKey: 'qty', fieldLabel: '数量', fieldType: 'number' },
      ],
    })

    act(() => result.current.handlePaletteDragOver(makeDragEvent({ [SCHEMA_GROUP_MIME]: '' }, 100, 100)))
    expect(result.current.dropHighlightId).toBe('band-1')

    act(() => result.current.handleCanvasDrop(makeDragEvent({ [SCHEMA_GROUP_MIME]: groupPayload }, 100, 100)))
    expect(result.current.dropHighlightId).toBeNull()
    expect(updateElement).toHaveBeenCalledWith('page-1', 'band-1', expect.objectContaining({ dataSource: 'items' }))
  })
})
