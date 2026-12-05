import { useTranslation } from 'react-i18next'
import { ChevronDown, Database, FilePlus, FileText, FolderOpen, Save } from 'lucide-react'
import { useReportStore } from '@/store/reportStore'
import { cn } from '@/lib/utils'
import { useToolbarModals } from './useToolbarModals'
import { useToolbarExport } from './useToolbarExport'
import { useToolbarFile } from './useToolbarFile'
import { ToolbarDialogs } from './ToolbarDialogs'
import { ToolbarViewMenu } from './ToolbarViewMenu'
import { ToolbarEditGroup } from './ToolbarEditGroup'
import { ToolbarZoomControl } from './ToolbarZoomControl'
import { ToolbarExportGroup } from './ToolbarExportGroup'
import { ToolbarUserMenu } from './ToolbarUserMenu'
import { Divider, GroupDivider, ToolbarButton } from './ToolbarPrimitives'

interface Props {
  canvasRefs: React.RefObject<HTMLDivElement | null>[]
  /** Editor container ref — used to compute fit-width / fit-page zoom */
  containerRef?: React.RefObject<HTMLElement | null>
  /** Callback to open the template selection modal (managed by App) */
  onRequestTemplateModal?: () => void
}

export function Toolbar({ canvasRefs, containerRef, onRequestTemplateModal }: Props) {
  const { t } = useTranslation('toolbar')
  const reportName = useReportStore((s) => s.definition.metadata.documentName)
  const setReportName = useReportStore((s) => s.setReportName)
  const hasUnsavedChanges = useReportStore((s) => s.historyIndex > 0)

  const showGrid = useReportStore((s) => s.showGrid)
  const toggleGrid = useReportStore((s) => s.toggleGrid)
  const showTrimMarks = useReportStore((s) => s.showTrimMarks)
  const showMarginGuide = useReportStore((s) => s.showMarginGuide)
  const toggleTrimMarks = useReportStore((s) => s.toggleTrimMarks)
  const toggleMarginGuide = useReportStore((s) => s.toggleMarginGuide)
  const snapToGrid = useReportStore((s) => s.snapToGrid)
  const toggleSnapToGrid = useReportStore((s) => s.toggleSnapToGrid)
  const headerEditMode = useReportStore((s) => s.headerEditMode)
  const toggleHeaderEditMode = useReportStore((s) => s.toggleHeaderEditMode)
  const setHeaderEditMode = useReportStore((s) => s.setHeaderEditMode)

  const masterHeader = useReportStore((s) => s.definition.masterHeader)
  const masterFooter = useReportStore((s) => s.definition.masterFooter)
  const setMasterHeader = useReportStore((s) => s.setMasterHeader)
  const setMasterFooter = useReportStore((s) => s.setMasterFooter)
  const backendConnected = useReportStore((s) => s.backendConnected)

  const {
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
  } = useToolbarModals()

  const {
    isExporting,
    isPreviewingPdf,
    isValidating,
    doExportPdf,
    handleExportPdf,
    handleFullPreviewPdf,
    handleBackendPdf,
    handleExportPng,
    handleExportCsv,
    handleExportExcel,
    handleValidate,
  } = useToolbarExport({
    canvasRefs,
    reportName,
    setShowVariantDialog,
    setShowValidationWarnConfirm,
    setValidationWarnings,
  })

  const {
    handleNew: handleNewFn,
    handleOpenLocal,
    handleFileChange,
    handleToggleMasterHeader,
    handleToggleMasterFooter,
    handleDownloadJson,
    handleSave,
    handleSaveNew,
  } = useToolbarFile({
    reportName,
    backendConnected,
    hasUnsavedChanges,
    masterHeader,
    masterFooter,
    headerEditMode,
    containerRef,
    fileInputRef,
    setShowSaveDialog,
    setIsSavingNew,
    setShowManagerModal,
    setShowOpenLocalConfirm,
    setShowOpenServerConfirm,
    setShowDeleteHeaderConfirm,
    setShowDeleteFooterConfirm,
    setShowSaveMenu,
  })

  const handleNew = () => handleNewFn(onRequestTemplateModal)

  return (
    <>
      <header className="flex flex-col border-b bg-background shrink-0">
        <div className="flex items-center gap-1 h-11 px-3">
          <FileText className="w-4 h-4 text-primary shrink-0" />
          <input
            type="text"
            value={reportName}
            onChange={(e) => setReportName(e.target.value)}
            aria-label={t('reportName')}
            className="text-sm font-medium bg-transparent outline-none border-b border-transparent hover:border-border focus:border-primary transition-colors w-44"
          />
          {hasUnsavedChanges && (
            <span
              className="w-1.5 h-1.5 rounded-full bg-amber-500 shrink-0"
              title={t('unsavedChanges')}
              role="status"
              aria-label={t('unsavedChanges')}
            />
          )}
          <input
            ref={fileInputRef}
            type="file"
            accept=".json,.rds.json,.rds2.json"
            onChange={handleFileChange}
            className="hidden"
          />

          {/* ─── G1: ファイル操作 ─────────────────────────────────────── */}
          <GroupDivider />

          <ToolbarButton onClick={handleNew} title={t('file.new')}>
            <FilePlus className="w-4 h-4" />
          </ToolbarButton>
          <div className="relative flex items-center" ref={openMenuRef}>
            {/* Primary "開く" opens the template picker that can actually LOAD a
                template into the editor (TemplateSelectionModal). Routing this to the
                management-only modal made "開く" unable to open anything (#169). The
                unsaved-changes guard fires at the load step (handleTemplateChange). */}
            <ToolbarButton
              onClick={backendConnected ? (onRequestTemplateModal ?? handleOpenLocal) : handleOpenLocal}
              title={backendConnected ? t('file.openServerTemplate') : t('file.open')}
            >
              <FolderOpen className="w-4 h-4" />
            </ToolbarButton>
            <button
              onClick={() => setShowOpenMenu((v) => !v)}
              className="h-7 px-0.5 rounded hover:bg-accent -ml-1"
              aria-expanded={showOpenMenu}
              aria-haspopup="menu"
              aria-label={t('file.openMenu')}
            >
              <ChevronDown className="w-3 h-3" />
            </button>
            {showOpenMenu && (
              <div className="absolute top-full left-0 mt-1 bg-popover border rounded-md shadow-lg z-50 min-w-[210px] py-1">
                <button className="w-full text-left px-3 py-1.5 text-sm hover:bg-accent" onClick={() => { handleOpenLocal(); setShowOpenMenu(false) }}>
                  {t('file.openLocal')}
                </button>
                <button
                  className={cn('w-full text-left px-3 py-1.5 text-sm', backendConnected ? 'hover:bg-accent' : 'opacity-40 cursor-not-allowed')}
                  disabled={!backendConnected}
                  onClick={() => { onRequestTemplateModal?.(); setShowOpenMenu(false) }}
                >
                  {t('file.openFromServer')}
                </button>
              </div>
            )}
          </div>
          <div className="relative flex items-center" ref={saveMenuRef}>
            <ToolbarButton onClick={handleSave} title={t('file.save')}>
              <Save className="w-4 h-4" />
            </ToolbarButton>
            <button
              onClick={() => setShowSaveMenu((v) => !v)}
              className="h-7 px-0.5 rounded hover:bg-accent -ml-1"
              aria-expanded={showSaveMenu}
              aria-haspopup="menu"
              aria-label={t('file.saveMenu')}
            >
              <ChevronDown className="w-3 h-3" />
            </button>
            {showSaveMenu && (
              <div className="absolute top-full left-0 mt-1 bg-popover border rounded-md shadow-lg z-50 min-w-[210px] py-1">
                <button className="w-full text-left px-3 py-1.5 text-sm hover:bg-accent" onClick={() => { void handleSave(); setShowSaveMenu(false) }}>
                  {t('file.saveToServer')}
                </button>
                <button className="w-full text-left px-3 py-1.5 text-sm hover:bg-accent" onClick={handleDownloadJson}>
                  {t('file.downloadJson')}
                </button>
              </div>
            )}
          </div>

          {/* ─── G2: 編集 ─────────────────────────────────────────────── */}
          <GroupDivider />
          <ToolbarEditGroup />

          {/* ─── G3: 表示・構造 ──────────────────────────────────────── */}
          <GroupDivider />

          <ToolbarButton onClick={() => setShowDataModal(true)} title={t('data')}>
            <Database className="w-4 h-4" />
          </ToolbarButton>

          <Divider />

          {/* Advanced view/layout tools consolidated behind one dropdown (#111) */}
          <ToolbarViewMenu
            showGrid={showGrid}
            toggleGrid={toggleGrid}
            snapToGrid={snapToGrid}
            toggleSnapToGrid={toggleSnapToGrid}
            showTrimMarks={showTrimMarks}
            toggleTrimMarks={toggleTrimMarks}
            showMarginGuide={showMarginGuide}
            toggleMarginGuide={toggleMarginGuide}
            headerEditMode={headerEditMode}
            toggleHeaderEditMode={toggleHeaderEditMode}
            canEditHeaderFooter={!!masterHeader || !!masterFooter}
            hasMasterHeader={!!masterHeader}
            onToggleMasterHeader={handleToggleMasterHeader}
            hasMasterFooter={!!masterFooter}
            onToggleMasterFooter={handleToggleMasterFooter}
          />

          <div className="flex-1" />

          {/* ─── ズーム ──────────────────────────────────────────────── */}
          <ToolbarZoomControl containerRef={containerRef} />

          {/* ─── G4: 出力 ────────────────────────────────────────────── */}
          <GroupDivider />
          <ToolbarExportGroup
            isExporting={isExporting}
            isPreviewingPdf={isPreviewingPdf}
            isValidating={isValidating}
            onFullPreviewPdf={handleFullPreviewPdf}
            onValidate={handleValidate}
            onExportPdf={handleExportPdf}
            onExportExcel={handleExportExcel}
            onExportCsv={handleExportCsv}
            onExportPng={handleExportPng}
            onBackendPdf={handleBackendPdf}
          />

          {/* ─── ユーザーメニュー ────────────────────────────────────── */}
          <ToolbarUserMenu onOpenServerSettings={() => setShowServerSettings(true)} />
        </div>
      </header>

      {/* All dialogs rendered via ToolbarDialogs — no duplicates here */}
      <ToolbarDialogs
        reportName={reportName}
        showDataModal={showDataModal}
        showServerSettings={showServerSettings}
        showSaveDialog={showSaveDialog}
        showManagerModal={showManagerModal}
        showVariantDialog={showVariantDialog}
        showValidationWarnConfirm={showValidationWarnConfirm}
        showOpenLocalConfirm={showOpenLocalConfirm}
        showOpenServerConfirm={showOpenServerConfirm}
        showDeleteHeaderConfirm={showDeleteHeaderConfirm}
        showDeleteFooterConfirm={showDeleteFooterConfirm}
        isSavingNew={isSavingNew}
        validationWarnings={validationWarnings}
        onCloseDataModal={() => setShowDataModal(false)}
        onCloseServerSettings={() => setShowServerSettings(false)}
        onSaveNew={handleSaveNew}
        onCancelSave={() => setShowSaveDialog(false)}
        onCloseManagerModal={() => setShowManagerModal(false)}
        onSelectVariant={(variant) => { setShowVariantDialog(false); void doExportPdf(variant) }}
        onCancelVariantDialog={() => setShowVariantDialog(false)}
        onConfirmExportWithWarnings={() => { setShowValidationWarnConfirm(false); void handleExportPdf(true) }}
        onCancelValidationWarn={() => setShowValidationWarnConfirm(false)}
        onConfirmOpenLocal={() => { setShowOpenLocalConfirm(false); fileInputRef.current?.click() }}
        onCancelOpenLocal={() => setShowOpenLocalConfirm(false)}
        onConfirmOpenServer={() => { setShowOpenServerConfirm(false); setShowManagerModal(true) }}
        onCancelOpenServer={() => setShowOpenServerConfirm(false)}
        onConfirmDeleteHeader={() => { setShowDeleteHeaderConfirm(false); setMasterHeader(null); if (!masterFooter) setHeaderEditMode(false) }}
        onCancelDeleteHeader={() => setShowDeleteHeaderConfirm(false)}
        onConfirmDeleteFooter={() => { setShowDeleteFooterConfirm(false); setMasterFooter(null); if (!masterHeader) setHeaderEditMode(false) }}
        onCancelDeleteFooter={() => setShowDeleteFooterConfirm(false)}
      />
    </>
  )
}
