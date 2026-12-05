import { useCallback, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import {
  ChevronDown, Download, Eye, FileImage, FileSpreadsheet, FileText,
  ShieldAlert, ShieldCheck,
} from 'lucide-react'
import { useReportStore } from '@/store/reportStore'
import { cn } from '@/lib/utils'
import { MenuButton, ToolbarButton } from './ToolbarPrimitives'
import { handleMenuKeyDown, useDropdownDismiss } from './toolbarMenuUtils'

interface ToolbarExportGroupProps {
  isExporting: boolean
  isPreviewingPdf: boolean
  isValidating: boolean
  onFullPreviewPdf: () => Promise<void>
  onValidate: () => Promise<void> | void
  onExportPdf: () => Promise<void>
  onExportExcel: () => Promise<void>
  onExportCsv: () => void
  onExportPng: () => void
  onBackendPdf: () => void
}

/**
 * Preview, Validate, and Export toolbar controls.
 */
export function ToolbarExportGroup({
  isExporting,
  isPreviewingPdf,
  isValidating,
  onFullPreviewPdf,
  onValidate,
  onExportPdf,
  onExportExcel,
  onExportCsv,
  onExportPng,
  onBackendPdf,
}: ToolbarExportGroupProps) {
  const { t } = useTranslation('toolbar')
  const livePreviewEnabled = useReportStore((s) => s.livePreviewEnabled)
  const toggleLivePreview = useReportStore((s) => s.toggleLivePreview)
  const violationCount = useReportStore((s) => s.computedViolations.length)
  const hasTemplateId = useReportStore((s) => s.currentTemplateId !== null)
  const backendConnected = useReportStore((s) => s.backendConnected)

  const [showPreviewMenu, setShowPreviewMenu] = useState(false)
  const [showExportMenu, setShowExportMenu] = useState(false)
  const previewMenuRef = useRef<HTMLDivElement>(null)
  const exportMenuRef = useRef<HTMLDivElement>(null)
  const closePreviewMenu = useCallback(() => setShowPreviewMenu(false), [])
  const closeExportMenu = useCallback(() => setShowExportMenu(false), [])
  useDropdownDismiss(previewMenuRef, showPreviewMenu, closePreviewMenu)
  useDropdownDismiss(exportMenuRef, showExportMenu, closeExportMenu)

  return (
    <>
      {/* Preview */}
      <div className="relative flex items-center" ref={previewMenuRef}>
        <ToolbarButton
          onClick={toggleLivePreview}
          title={livePreviewEnabled ? t('preview.close') : t('preview.show')}
          active={livePreviewEnabled}
        >
          <Eye className="w-4 h-4" />
        </ToolbarButton>
        <button
          onClick={() => setShowPreviewMenu((v) => !v)}
          className="flex items-center justify-center min-w-[28px] h-7 px-1 rounded hover:bg-accent -ml-1"
          aria-expanded={showPreviewMenu}
          aria-haspopup="menu"
          aria-label={t('preview.menu')}
        >
          <ChevronDown className="w-3.5 h-3.5" />
        </button>
        {showPreviewMenu && (
          <div className="absolute top-full left-0 mt-1 bg-popover border rounded-md shadow-lg z-50 min-w-[180px] py-1">
            <button
              className={cn('w-full text-left px-3 py-1.5 text-sm hover:bg-accent flex items-center gap-2', livePreviewEnabled && 'text-primary font-medium')}
              onClick={() => { toggleLivePreview(); setShowPreviewMenu(false) }}
            >
              <Eye className="w-3.5 h-3.5 shrink-0" />
              {t('preview.label')}
              {livePreviewEnabled && <span className="ml-auto text-[10px]">✓</span>}
            </button>
            <button
              className="w-full text-left px-3 py-1.5 text-sm hover:bg-accent flex items-center gap-2 disabled:opacity-50"
              onClick={() => { void onFullPreviewPdf(); setShowPreviewMenu(false) }}
              disabled={isPreviewingPdf}
            >
              <Eye className="w-3.5 h-3.5 shrink-0" />
              {isPreviewingPdf ? t('preview.generatingPdf') : t('preview.fullPreviewPdf')}
            </button>
          </div>
        )}
      </div>

      {/* Validate */}
      <ToolbarButton
        onClick={onValidate}
        disabled={!hasTemplateId || isValidating}
        title={t('validate.run')}
      >
        {violationCount > 0
          ? <ShieldAlert className="w-4 h-4" />
          : <ShieldCheck className="w-4 h-4" />}
        {violationCount > 0 && !isValidating && (
          <span className="ml-1 text-xs bg-destructive text-destructive-foreground rounded-full px-1 min-w-[16px] text-center">
            {violationCount}
          </span>
        )}
      </ToolbarButton>

      {/* Export dropdown — consolidated PNG / PDF / backend PDF */}
      <div className="relative" ref={exportMenuRef}>
        <ToolbarButton
          onClick={() => setShowExportMenu((v) => !v)}
          disabled={isExporting}
          title={t('export.title')}
          active={showExportMenu}
          ariaExpanded={showExportMenu}
          ariaHasPopup="menu"
        >
          <Download className="w-4 h-4" />
          <ChevronDown className="w-3 h-3 ml-0.5" />
        </ToolbarButton>
        {showExportMenu && (
          <div role="menu" className="absolute top-full right-0 mt-1 bg-popover border rounded-md shadow-lg z-50 min-w-[200px] py-1" onKeyDown={handleMenuKeyDown}>
            <MenuButton
              onClick={() => { void onExportPdf(); setShowExportMenu(false) }}
              disabled={isExporting}
              icon={<FileText className="w-4 h-4" />}
              label={t('export.pdfCurrent')}
              title={t('export.pdfCurrentTitle')}
            />
            <MenuButton
              onClick={() => { void onExportExcel(); setShowExportMenu(false) }}
              disabled={isExporting}
              icon={<FileSpreadsheet className="w-4 h-4" />}
              label={t('export.excel')}
            />
            <MenuButton
              onClick={() => { onExportCsv(); setShowExportMenu(false) }}
              disabled={isExporting}
              icon={<FileSpreadsheet className="w-4 h-4" />}
              label={t('export.csv')}
            />
            <MenuButton
              onClick={() => { onExportPng(); setShowExportMenu(false) }}
              disabled={isExporting}
              icon={<FileImage className="w-4 h-4" />}
              label={t('export.png')}
            />
            {hasTemplateId && backendConnected && (
              <>
                <div className="border-t my-1" />
                <MenuButton
                  onClick={() => { onBackendPdf(); setShowExportMenu(false) }}
                  disabled={isExporting}
                  icon={<FileText className="w-4 h-4" />}
                  label={t('export.pdfBackend')}
                  title={t('export.pdfBackendTitle')}
                />
              </>
            )}
          </div>
        )}
      </div>
    </>
  )
}
