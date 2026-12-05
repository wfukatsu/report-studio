import { useCallback, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { ChevronDown, ZoomIn, ZoomOut } from 'lucide-react'
import { useReportStore, selectActivePage } from '@/store/reportStore'
import { cn } from '@/lib/utils'
import { clampZoom, computeFitZoom } from '@/lib/zoomMath'
import { FitWidthIcon, FitPageIcon } from '@/components/common/zoomUtils'
import { ToolbarButton } from './ToolbarPrimitives'
import { handleMenuKeyDown, useDropdownDismiss } from './toolbarMenuUtils'

const ZOOM_PRESETS = [0.25, 0.5, 0.75, 1.0, 1.25, 1.5, 2.0]

interface ToolbarZoomControlProps {
  /** Editor container ref — used to compute fit-width / fit-page zoom */
  containerRef?: React.RefObject<HTMLElement | null>
}

/**
 * Isolated zoom controls so `editorZoom` / `previewZoom` updates do not
 * re-render the rest of Toolbar or ToolbarDialogs.
 */
export function ToolbarZoomControl({ containerRef }: ToolbarZoomControlProps) {
  const { t } = useTranslation('toolbar')
  const editorZoom = useReportStore((s) => s.editorZoom)
  const previewZoom = useReportStore((s) => s.previewZoom)
  const setZoom = useReportStore((s) => s.setZoom)
  const setEditorZoom = useReportStore((s) => s.setEditorZoom)
  const livePreviewEnabled = useReportStore((s) => s.livePreviewEnabled)
  const activePage = useReportStore(selectActivePage)

  const [inputZoom, setInputZoom] = useState<string | null>(null)
  const [showZoomMenu, setShowZoomMenu] = useState(false)
  const zoomMenuRef = useRef<HTMLDivElement>(null)
  const closeZoomMenu = useCallback(() => setShowZoomMenu(false), [])
  useDropdownDismiss(zoomMenuRef, showZoomMenu, closeZoomMenu)

  const zoomsMatch = editorZoom === previewZoom

  return (
    <>
      <ToolbarButton onClick={() => setEditorZoom(clampZoom(editorZoom - 0.1))} disabled={editorZoom <= 0.1} title={t('zoom.out')}>
        <ZoomOut className="w-4 h-4" />
      </ToolbarButton>
      <div className="relative flex flex-col items-center" ref={zoomMenuRef}>
        <div
          className="flex items-center border rounded hover:bg-accent/50 transition-colors"
          style={!zoomsMatch ? { borderColor: 'rgb(217 119 6)' } : undefined}
          title={zoomsMatch ? undefined : t('zoom.mismatchTitle', { editor: Math.round(editorZoom * 100), preview: Math.round(previewZoom * 100) })}
        >
          <input
            type="text"
            value={inputZoom ?? `${Math.round(editorZoom * 100)}%`}
            onChange={(e) => setInputZoom(e.target.value)}
            onFocus={(e) => { setInputZoom(String(Math.round(editorZoom * 100))); e.target.select(); setShowZoomMenu(false) }}
            onBlur={(e) => {
              const parsed = parseFloat(e.target.value.replace('%', ''))
              if (!isNaN(parsed) && parsed > 0) setEditorZoom(clampZoom(parsed / 100))
              setInputZoom(null)
            }}
            onKeyDown={(e) => {
              if (e.nativeEvent.isComposing) return
              if (e.key === 'Enter') {
                const parsed = parseFloat((e.target as HTMLInputElement).value.replace('%', ''))
                if (!isNaN(parsed) && parsed > 0) setEditorZoom(clampZoom(parsed / 100))
                ;(e.target as HTMLInputElement).blur()
              }
              if (e.key === 'Escape') { setInputZoom(null); (e.target as HTMLInputElement).blur() }
              e.stopPropagation()
            }}
            aria-label={t('zoom.level')}
            className={cn(
              'w-12 bg-transparent text-xs text-center outline-none px-1 py-1 cursor-text',
              !zoomsMatch && inputZoom === null && 'text-amber-600 font-medium',
            )}
          />
          <button
            tabIndex={-1}
            onClick={() => setShowZoomMenu((v) => !v)}
            aria-expanded={showZoomMenu}
            aria-haspopup="listbox"
            className="px-0.5 py-1 text-muted-foreground hover:text-foreground"
          >
            <ChevronDown className="w-3 h-3" />
          </button>
        </div>
        {!zoomsMatch && livePreviewEnabled && inputZoom === null && (
          <span className="text-[9px] text-amber-600 leading-none mt-0.5 whitespace-nowrap">
            P: {Math.round(previewZoom * 100)}%
          </span>
        )}
        {showZoomMenu && (
          <div role="menu" aria-label={t('zoom.menuLabel')} className="absolute right-0 top-9 bg-popover border rounded shadow-lg z-50 py-1 min-w-[120px]" onKeyDown={handleMenuKeyDown}>
            {ZOOM_PRESETS.map((z) => (
              <button
                key={z}
                role="menuitem"
                aria-pressed={editorZoom === z}
                className={cn('w-full text-left px-3 py-1 text-xs hover:bg-accent', editorZoom === z && 'bg-accent font-medium')}
                onClick={() => { setEditorZoom(z); setShowZoomMenu(false) }}
              >
                {Math.round(z * 100)}%
              </button>
            ))}
            {containerRef && activePage && (
              <>
                <div className="border-t my-1" />
                <button role="menuitem" aria-label={t('zoom.fitWidth')} title={t('zoom.fitWidth')} className="w-full flex justify-center px-3 py-1.5 hover:bg-accent"
                  onClick={() => { setEditorZoom(computeFitZoom(containerRef, activePage).fitWidth); setShowZoomMenu(false) }}>
                  <FitWidthIcon />
                </button>
                <button role="menuitem" aria-label={t('zoom.fitPage')} title={t('zoom.fitPage')} className="w-full flex justify-center px-3 py-1.5 hover:bg-accent"
                  onClick={() => { setEditorZoom(computeFitZoom(containerRef, activePage).fitPage); setShowZoomMenu(false) }}>
                  <FitPageIcon />
                </button>
              </>
            )}
            {!zoomsMatch && (
              <>
                <div className="border-t my-1" />
                <button className="w-full text-left px-3 py-1 text-xs hover:bg-accent text-amber-600"
                  onClick={() => { setZoom(editorZoom); setShowZoomMenu(false) }}>
                  {t('zoom.syncPreview', { pct: Math.round(editorZoom * 100) })}
                </button>
              </>
            )}
          </div>
        )}
      </div>
      <ToolbarButton onClick={() => setEditorZoom(clampZoom(editorZoom + 0.1))} disabled={editorZoom >= 3} title={t('zoom.in')}>
        <ZoomIn className="w-4 h-4" />
      </ToolbarButton>
    </>
  )
}
