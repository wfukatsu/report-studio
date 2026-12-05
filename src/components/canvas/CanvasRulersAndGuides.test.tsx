import { describe, it, expect } from 'vitest'
import { render } from '@testing-library/react'
import {
  CanvasGridOverlay,
  CanvasMarginOverlay,
  CanvasPageEdgeGuides,
  CanvasTrimMarks,
  HorizontalRuler,
  VerticalRuler,
} from './CanvasRulersAndGuides'

describe('CanvasRulersAndGuides', () => {
  it('renders grid lines for horizontal and vertical coordinates', () => {
    const { container } = render(
      <CanvasGridOverlay
        gridLinePxH={[0, 10, 20]}
        gridLinePxV={[0, 15]}
        canvasWidthPx={100}
        canvasHeightPx={200}
      />,
    )
    expect(container.querySelectorAll('line')).toHaveLength(5)
  })

  it('renders margin overlay only when at least one margin is positive', () => {
    const empty = render(
      <CanvasMarginOverlay
        margins={{ top: 0, right: 0, bottom: 0, left: 0 }}
        canvasWidthPx={100}
        canvasHeightPx={200}
      />,
    )
    expect(empty.container.querySelector('svg')).toBeNull()

    const withMargins = render(
      <CanvasMarginOverlay
        margins={{ top: 10, right: 10, bottom: 10, left: 10 }}
        canvasWidthPx={100}
        canvasHeightPx={200}
      />,
    )
    expect(withMargins.container.querySelector('path')).not.toBeNull()
    expect(withMargins.container.querySelectorAll('line')).toHaveLength(4)
  })

  it('renders rulers, trim marks, and page edge guides', () => {
    const { container: h } = render(<HorizontalRuler hTicks={[0, 10, 50]} canvasWidthPx={200} zoom={1} />)
    expect(h.querySelectorAll('text')).toHaveLength(2)

    const { container: v } = render(<VerticalRuler vTicks={[0, 10, 50]} canvasHeightPx={300} zoom={1} />)
    expect(v.querySelectorAll('text')).toHaveLength(1)

    const { container: t } = render(<CanvasTrimMarks canvasWidthPx={200} canvasHeightPx={300} zoom={1} />)
    expect(t.querySelectorAll('line')).toHaveLength(8)

    const { container: g } = render(<CanvasPageEdgeGuides pw={200} ph={300} />)
    expect(g.querySelectorAll('div')).toHaveLength(4)
  })
})
