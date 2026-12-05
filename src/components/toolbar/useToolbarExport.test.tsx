import { describe, it, expect, vi, beforeEach } from 'vitest'
import { renderHook, act, waitFor } from '@testing-library/react'
import { useToolbarExport } from './useToolbarExport'

// Server PDF success/failure is the branch under test (#326)
vi.mock('@/api/reportApi', () => ({
  generateStatelessPdf: vi.fn(),
  generateStatelessExcel: vi.fn(),
  generateTemplatePdf: vi.fn(),
  evaluateValidate: vi.fn(),
}))
vi.mock('@/api/client', () => ({
  downloadBlob: vi.fn(),
}))
vi.mock('@/lib/exportUtils', () => ({
  exportReportToPdf: vi.fn().mockResolvedValue(undefined),
  exportReportToPdfBlob: vi.fn(),
  exportPageToPng: vi.fn(),
  collectAutoFieldModels: vi.fn().mockReturnValue([]),
}))

import { generateStatelessPdf } from '@/api/reportApi'
import { downloadBlob } from '@/api/client'

function renderExportHook() {
  return renderHook(() =>
    useToolbarExport({
      canvasRefs: [],
      reportName: 'テスト帳票',
      pages: [],
      activePage: null,
      setShowVariantDialog: vi.fn(),
      setShowValidationWarnConfirm: vi.fn(),
      setValidationWarnings: vi.fn(),
    }),
  )
}

describe('useToolbarExport — isExporting のリセット (#326)', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('サーバPDF成功後に isExporting が false へ戻る', async () => {
    vi.mocked(generateStatelessPdf).mockResolvedValue(new Blob(['%PDF']))

    const { result } = renderExportHook()

    await act(async () => {
      await result.current.handleExportPdf()
    })

    expect(downloadBlob).toHaveBeenCalledTimes(1)
    await waitFor(() => expect(result.current.isExporting).toBe(false))
  })

  it('サーバPDF失敗（クライアントフォールバック）後も isExporting が false へ戻る', async () => {
    vi.mocked(generateStatelessPdf).mockRejectedValue(new Error('HTTP 500'))

    const { result } = renderExportHook()

    await act(async () => {
      await result.current.handleExportPdf()
    })

    await waitFor(() => expect(result.current.isExporting).toBe(false))
  })

  it('バリアント出力時は未加工定義と variantId をサーバへ渡し、フォールバックでもライブDOMを破壊しない (#554)', async () => {
    const { exportReportToPdf } = await import('@/lib/exportUtils')
    const variant = {
      id: 'v-ext',
      name: '社外向け',
      hiddenElementIds: ['el-hide'],
      maskingRules: [{ id: 'r1', targetElementId: 'el-mask', type: 'partial' as const, keepFirst: 2, keepLast: 2 }],
    }

    // 1. Server path passes variantId directly
    vi.mocked(generateStatelessPdf).mockResolvedValueOnce(new Blob(['%PDF']))
    const { result } = renderExportHook()
    await act(async () => {
      await result.current.doExportPdf(variant)
    })
    expect(generateStatelessPdf).toHaveBeenCalledWith(
      expect.any(Object),
      expect.any(Object),
      'v-ext',
    )

    // 2. Client fallback passes variant into exportReportToPdf without mutating live DOM children
    const liveNode = document.createElement('div')
    liveNode.setAttribute('data-element-id', 'el-mask')
    const childSpan = document.createElement('span')
    childSpan.textContent = '09012345678'
    liveNode.appendChild(childSpan)
    document.body.appendChild(liveNode)

    try {
      vi.mocked(generateStatelessPdf).mockRejectedValueOnce(new Error('HTTP 500'))
      await act(async () => {
        await result.current.doExportPdf(variant)
      })
      expect(exportReportToPdf).toHaveBeenCalledWith(
        expect.any(Array),
        expect.stringContaining('社外向け'),
        expect.anything(),
        variant,
      )
      // Live React DOM child node MUST remain intact
      expect(liveNode.firstChild).toBe(childSpan)
      expect(childSpan.textContent).toBe('09012345678')
    } finally {
      liveNode.remove()
    }
  })
})
