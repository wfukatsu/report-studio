import { describe, it, expect, vi, beforeEach } from 'vitest'
import { act, fireEvent, render, screen } from '@testing-library/react'
import { useReportStore } from '@/store'

const dialogRenderSpy = vi.fn()

vi.mock('./ToolbarDialogs', () => ({
  ToolbarDialogs: () => {
    dialogRenderSpy()
    return null
  },
}))

import { Toolbar } from './Toolbar'

describe('ToolbarZoomControl isolation', () => {
  beforeEach(() => {
    useReportStore.getState().newReport()
    useReportStore.getState().setZoom(1)
    dialogRenderSpy.mockClear()
  })

  it('does not re-render ToolbarDialogs when editorZoom changes', () => {
    const canvasRef = { current: null } as React.RefObject<HTMLDivElement | null>
    render(<Toolbar canvasRefs={[canvasRef]} />)
    expect(dialogRenderSpy).toHaveBeenCalledTimes(1)

    act(() => {
      useReportStore.getState().setEditorZoom(1.5)
    })

    expect(screen.getByLabelText('拡大率')).toHaveValue('150%')
    expect(dialogRenderSpy).toHaveBeenCalledTimes(1)
  })

  it('updates editorZoom via zoom-in and zoom-out buttons', () => {
    const canvasRef = { current: null } as React.RefObject<HTMLDivElement | null>
    render(<Toolbar canvasRefs={[canvasRef]} />)

    fireEvent.click(screen.getByRole('button', { name: 'ズームイン (⌘=)' }))
    expect(useReportStore.getState().editorZoom).toBeCloseTo(1.1)

    fireEvent.click(screen.getByRole('button', { name: 'ズームアウト (⌘-)' }))
    expect(useReportStore.getState().editorZoom).toBeCloseTo(1.0)
  })
})
