import { describe, it, expect, beforeEach, vi } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { AiSettings } from './AiSettings'
import * as aiApi from '@/api/aiApi'

vi.mock('@/api/aiApi', async (importOriginal) => {
  const actual = await importOriginal<typeof aiApi>()
  return {
    ...actual,
    getAdminAiConfig: vi.fn(),
    saveAdminAiConfig: vi.fn(),
  }
})

describe('AiSettings', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('loads current config, switches provider, and saves encrypted API key', async () => {
    const user = userEvent.setup()
    vi.mocked(aiApi.getAdminAiConfig).mockResolvedValue({
      enabled: false,
      provider: '',
      model: '',
      baseUrl: '',
      hasApiKey: false,
      source: 'none',
    })
    vi.mocked(aiApi.saveAdminAiConfig).mockResolvedValue({
      enabled: true,
      provider: 'gemini',
      model: 'gemini-2.5-flash',
      baseUrl: '',
      hasApiKey: true,
      source: 'db',
    })

    render(<AiSettings />)
    await waitFor(() => expect(screen.getByText(/内蔵 AI 設定/)).toBeInTheDocument())

    const select = screen.getByRole('combobox')
    await user.selectOptions(select, 'gemini')
    expect(screen.getByDisplayValue('gemini-2.5-flash')).toBeInTheDocument()

    const keyInput = screen.getByPlaceholderText('sk-...')
    await user.type(keyInput, 'AIza-secret')
    await user.click(screen.getByRole('button', { name: '保存' }))

    await waitFor(() => {
      expect(aiApi.saveAdminAiConfig).toHaveBeenCalledWith({
        provider: 'gemini',
        model: 'gemini-2.5-flash',
        baseUrl: '',
        apiKey: 'AIza-secret',
      })
      expect(screen.getByText('有効')).toBeInTheDocument()
      expect(screen.getByText(/設定済み/)).toBeInTheDocument()
    })
  })
})
