import { mmToPx } from '@/lib/paperSizes'
import { RULER_SIZE, CANVAS_PADDING } from '@/config/constants'

// Trim mark dimensions (in mm, scaled by zoom at render time)
const TRIM_GAP_MM = 3
const TRIM_LENGTH_MM = 5

interface Margins {
  top: number
  right: number
  bottom: number
  left: number
}

export function CanvasGridOverlay({
  gridLinePxH,
  gridLinePxV,
  canvasWidthPx,
  canvasHeightPx,
}: {
  gridLinePxH: number[]
  gridLinePxV: number[]
  canvasWidthPx: number
  canvasHeightPx: number
}) {
  return (
    <svg
      style={{ position: 'absolute', inset: 0, width: '100%', height: '100%', pointerEvents: 'none', zIndex: 0 }}
    >
      {gridLinePxH.map((x) => (
        <line key={`h${x}`} x1={x} y1={0} x2={x} y2={canvasHeightPx} stroke="#e5e7eb" strokeWidth={0.5} />
      ))}
      {gridLinePxV.map((y) => (
        <line key={`v${y}`} x1={0} y1={y} x2={canvasWidthPx} y2={y} stroke="#e5e7eb" strokeWidth={0.5} />
      ))}
    </svg>
  )
}

export function CanvasMarginOverlay({
  margins,
  canvasWidthPx,
  canvasHeightPx,
}: {
  margins: Margins
  canvasWidthPx: number
  canvasHeightPx: number
}) {
  if (!(margins.top > 0 || margins.right > 0 || margins.bottom > 0 || margins.left > 0)) return null
  return (
    <svg
      style={{ position: 'absolute', inset: 0, width: '100%', height: '100%', pointerEvents: 'none', zIndex: 2 }}
    >
      <path
        d={`M0,0 H${canvasWidthPx} V${canvasHeightPx} H0 Z M${mmToPx(margins.left)},${mmToPx(margins.top)} V${canvasHeightPx - mmToPx(margins.bottom)} H${canvasWidthPx - mmToPx(margins.right)} V${mmToPx(margins.top)} Z`}
        fill="rgba(0,0,0,0.04)"
        fillRule="evenodd"
      />
      {margins.top > 0    && <line x1={0} y1={mmToPx(margins.top)}                     x2={canvasWidthPx} y2={mmToPx(margins.top)}                     stroke="#a0aec0" strokeWidth={0.5} strokeDasharray="4 3" />}
      {margins.bottom > 0 && <line x1={0} y1={canvasHeightPx - mmToPx(margins.bottom)} x2={canvasWidthPx} y2={canvasHeightPx - mmToPx(margins.bottom)} stroke="#a0aec0" strokeWidth={0.5} strokeDasharray="4 3" />}
      {margins.left > 0   && <line x1={mmToPx(margins.left)}                     y1={0} x2={mmToPx(margins.left)}                     y2={canvasHeightPx} stroke="#a0aec0" strokeWidth={0.5} strokeDasharray="4 3" />}
      {margins.right > 0  && <line x1={canvasWidthPx - mmToPx(margins.right)}    y1={0} x2={canvasWidthPx - mmToPx(margins.right)}    y2={canvasHeightPx} stroke="#a0aec0" strokeWidth={0.5} strokeDasharray="4 3" />}
    </svg>
  )
}

export function CanvasPageEdgeGuides({ pw, ph }: { pw: number; ph: number }) {
  const guideOffset = RULER_SIZE + CANVAS_PADDING
  return (
    <>
      <div style={{ position: 'absolute', top: guideOffset, left: 0, right: 0, height: 0, borderTop: '1px dashed #c8ccd0', pointerEvents: 'none', zIndex: 8 }} />
      <div style={{ position: 'absolute', top: guideOffset + ph, left: 0, right: 0, height: 0, borderTop: '1px dashed #c8ccd0', pointerEvents: 'none', zIndex: 8 }} />
      <div style={{ position: 'absolute', left: guideOffset, top: 0, bottom: 0, width: 0, borderLeft: '1px dashed #c8ccd0', pointerEvents: 'none', zIndex: 8 }} />
      <div style={{ position: 'absolute', left: guideOffset + pw, top: 0, bottom: 0, width: 0, borderLeft: '1px dashed #c8ccd0', pointerEvents: 'none', zIndex: 8 }} />
    </>
  )
}

export function HorizontalRuler({
  hTicks,
  canvasWidthPx,
  zoom,
}: {
  hTicks: number[]
  canvasWidthPx: number
  zoom: number
}) {
  return (
    <div style={{ position: 'sticky', top: 0, zIndex: 10, display: 'flex', pointerEvents: 'none' }}>
      <div
        style={{
          width: RULER_SIZE,
          height: RULER_SIZE,
          flexShrink: 0,
          background: '#f8f9fa',
          borderRight: '1px solid #e5e7eb',
          borderBottom: '1px solid #e5e7eb',
        }}
      />
      <div
        style={{
          height: RULER_SIZE,
          overflow: 'hidden',
          background: '#f8f9fa',
          borderBottom: '1px solid #e5e7eb',
          userSelect: 'none',
          flex: 1,
        }}
      >
        <svg width={CANVAS_PADDING + canvasWidthPx * zoom + CANVAS_PADDING} height={RULER_SIZE} style={{ display: 'block' }}>
          {hTicks.map((mm) => {
            const x = CANVAS_PADDING + mmToPx(mm) * zoom
            const isMajor = mm % 50 === 0
            return (
              <g key={mm}>
                <line x1={x} y1={isMajor ? 4 : 10} x2={x} y2={RULER_SIZE} stroke="#9ca3af" strokeWidth={0.5} />
                {isMajor && <text x={x + 2} y={10} fontSize={8} fill="#6b7280">{mm}</text>}
              </g>
            )
          })}
        </svg>
      </div>
    </div>
  )
}

export function VerticalRuler({
  vTicks,
  canvasHeightPx,
  zoom,
}: {
  vTicks: number[]
  canvasHeightPx: number
  zoom: number
}) {
  return (
    <div
      style={{
        position: 'sticky',
        left: 0,
        zIndex: 9,
        width: RULER_SIZE,
        flexShrink: 0,
        background: '#f8f9fa',
        borderRight: '1px solid #e5e7eb',
        overflow: 'hidden',
        userSelect: 'none',
        pointerEvents: 'none',
      }}
    >
      <svg width={RULER_SIZE} height={CANVAS_PADDING + canvasHeightPx * zoom + CANVAS_PADDING} style={{ display: 'block' }}>
        {vTicks.map((mm) => {
          const y = CANVAS_PADDING + mmToPx(mm) * zoom
          const isMajor = mm % 50 === 0
          return (
            <g key={mm}>
              <line x1={isMajor ? 4 : 10} y1={y} x2={RULER_SIZE} y2={y} stroke="#9ca3af" strokeWidth={0.5} />
              {isMajor && mm > 0 && (
                <text
                  x={RULER_SIZE / 2}
                  y={y - 2}
                  fontSize={8}
                  fill="#6b7280"
                  textAnchor="middle"
                  transform={`rotate(-90, ${RULER_SIZE / 2}, ${y - 2})`}
                >
                  {mm}
                </text>
              )}
            </g>
          )
        })}
      </svg>
    </div>
  )
}

export function CanvasTrimMarks({
  canvasWidthPx,
  canvasHeightPx,
  zoom,
}: {
  canvasWidthPx: number
  canvasHeightPx: number
  zoom: number
}) {
  const gapPx = mmToPx(TRIM_GAP_MM) * zoom
  const markPx = mmToPx(TRIM_LENGTH_MM) * zoom
  const offset = gapPx + markPx
  const pw = canvasWidthPx * zoom
  const ph = canvasHeightPx * zoom
  const corners = [
    [
      { x1: 0, y1: offset, x2: markPx, y2: offset },
      { x1: offset, y1: 0, x2: offset, y2: markPx },
    ],
    [
      { x1: offset + pw + gapPx, y1: offset, x2: offset + pw + gapPx + markPx, y2: offset },
      { x1: offset + pw, y1: 0, x2: offset + pw, y2: markPx },
    ],
    [
      { x1: 0, y1: offset + ph, x2: markPx, y2: offset + ph },
      { x1: offset, y1: offset + ph + gapPx, x2: offset, y2: offset + ph + gapPx + markPx },
    ],
    [
      { x1: offset + pw + gapPx, y1: offset + ph, x2: offset + pw + gapPx + markPx, y2: offset + ph },
      { x1: offset + pw, y1: offset + ph + gapPx, x2: offset + pw, y2: offset + ph + gapPx + markPx },
    ],
  ]
  return (
    <svg
      style={{ position: 'absolute', top: -offset, left: -offset, pointerEvents: 'none', zIndex: 5, overflow: 'visible' }}
      width={2 * offset + pw}
      height={2 * offset + ph}
    >
      {corners.map((lines, ci) =>
        lines.map((l, li) => (
          <line key={`${ci}-${li}`} {...l} stroke="#333" strokeWidth={0.75} />
        )),
      )}
    </svg>
  )
}
