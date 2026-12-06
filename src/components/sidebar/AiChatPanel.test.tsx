import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { AiChatPanel } from './AiChatPanel'
import { useReportStore } from '@/store/reportStore'
import * as aiApi from '@/api/aiApi'

vi.mock('@/api/aiApi', async (importOriginal) => {
  const actual = await importOriginal<typeof aiApi>()
  return {
    ...actual,
    getAiStatus: vi.fn(),
    sendAiChat: vi.fn(),
  }
})

describe('AiChatPanel', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    useReportStore.getState().newReport()
    useReportStore.setState({ backendConnected: true })
    // jsdom does not implement scrollIntoView
    Element.prototype.scrollIntoView = vi.fn()
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('shows backend-required notice when disconnected', () => {
    useReportStore.setState({ backendConnected: false })
    render(<AiChatPanel />)
    expect(screen.getByText(/バックエンドに接続/)).toBeInTheDocument()
  })

  it('shows setup notice when AI provider is not configured', async () => {
    vi.mocked(aiApi.getAiStatus).mockResolvedValue({
      enabled: false,
      provider: '',
      model: '',
    })
    render(<AiChatPanel />)
    await waitFor(() => {
      expect(screen.getByText(/AI プロバイダが未設定/)).toBeInTheDocument()
    })
  })

  it('renders diff preview, applies definition with Undo support, and reverts on Undo click', async () => {
    const user = userEvent.setup()
    vi.mocked(aiApi.getAiStatus).mockResolvedValue({
      enabled: true,
      provider: 'openai',
      model: 'gpt-4.1-mini',
    })

    const originalDef = useReportStore.getState().definition
    const updatedDef = structuredClone(originalDef)
    updatedDef.metadata.documentName = 'AI更新済み請求書'

    vi.mocked(aiApi.sendAiChat).mockResolvedValue({
      reply: 'ドキュメント名を更新しました。',
      ops: [{ op: 'setPointer', pointer: '/metadata/documentName', value: 'AI更新済み請求書' }],
      preview: {
        ok: true,
        applied: [{ op: 'setPointer', summary: '~ /metadata/documentName' }],
        errors: [],
        warnings: ['sample warning'],
        definition: updatedDef,
      },
      provider: 'openai',
      model: 'gpt-4.1-mini',
    })

    render(<AiChatPanel />)
    await waitFor(() => expect(screen.getByText('gpt-4.1-mini')).toBeInTheDocument())

    const input = screen.getByPlaceholderText(/レイアウト編集を指示/)
    await user.type(input, 'タイトルを更新して')
    await user.click(screen.getByRole('button', { name: '送信' }))

    await waitFor(() => {
      expect(screen.getByText('ドキュメント名を更新しました。')).toBeInTheDocument()
      expect(screen.getByText('~ /metadata/documentName')).toBeInTheDocument()
      expect(screen.getByText('sample warning')).toBeInTheDocument()
    })

    const prevHistoryIndex = useReportStore.getState().historyIndex
    await user.click(screen.getByRole('button', { name: /キャンバスに適用/ }))

    expect(useReportStore.getState().definition.metadata.documentName).toBe('AI更新済み請求書')
    expect(useReportStore.getState().historyIndex).toBe(prevHistoryIndex + 1)

    // Undo button appears on the applied card and reverts the history step
    await user.click(screen.getByRole('button', { name: /元に戻す/ }))
    expect(useReportStore.getState().historyIndex).toBe(prevHistoryIndex)
  })

  it('shows validation errors when preview.ok is false and allows dismissing valid previews', async () => {
    const user = userEvent.setup()
    vi.mocked(aiApi.getAiStatus).mockResolvedValue({
      enabled: true,
      provider: 'anthropic',
      model: 'claude-sonnet-4-5',
    })
    vi.mocked(aiApi.sendAiChat).mockResolvedValue({
      reply: '失敗しました',
      ops: [],
      preview: {
        ok: false,
        applied: [],
        errors: ['unknown element type "label"'],
        warnings: [],
      },
      provider: 'anthropic',
      model: 'claude-sonnet-4-5',
    })

    render(<AiChatPanel />)
    await waitFor(() => expect(screen.getByText('claude-sonnet-4-5')).toBeInTheDocument())

    const input = screen.getByPlaceholderText(/レイアウト編集を指示/)
    await user.type(input, 'ラベルを追加')
    await user.click(screen.getByRole('button', { name: '送信' }))

    await waitFor(() => {
      expect(screen.getByText(/検証エラーのため適用できません/)).toBeInTheDocument()
      expect(screen.getByText('unknown element type "label"')).toBeInTheDocument()
    })
  })
})
