/**
 * Built-in AI assistant & BYOK provider configuration API (Phase 4).
 */
import type { ReportDefinition } from '@/types'

export type AiProviderId = 'openai' | 'anthropic' | 'gemini' | 'openai_compatible'

export interface AiStatus {
  enabled: boolean
  provider: string
  model: string
}

export interface AdminAiConfig {
  enabled: boolean
  provider: string
  model: string
  baseUrl: string
  hasApiKey: boolean
  source: 'db' | 'env' | 'none'
}

export interface AiAppliedOp {
  op: string
  elementId?: string
  summary: string
}

export interface AiChatPreview {
  ok: boolean
  applied: AiAppliedOp[]
  errors: string[]
  warnings: string[]
  definition?: ReportDefinition
}

export interface AiChatResponse {
  reply: string
  ops: Record<string, unknown>[]
  preview: AiChatPreview | null
  provider: string
  model: string
}

export interface AiChatTurn {
  role: 'user' | 'assistant'
  content: string
}

export interface AiChatRequest {
  message: string
  history?: AiChatTurn[]
  definition: ReportDefinition
  templateId?: string | null
  activePageIndex: number
  selectedElementIds: string[]
}

async function parseError(res: Response, fallback: string): Promise<Error> {
  try {
    const data = (await res.json()) as { error?: string; message?: string }
    return new Error(data.error || data.message || fallback)
  } catch {
    return new Error(`${fallback} (${res.status})`)
  }
}

export async function getAiStatus(): Promise<AiStatus> {
  const res = await fetch('/api/v2/ai/status', { credentials: 'include' })
  if (!res.ok) throw await parseError(res, 'Failed to check AI status')
  return res.json()
}

export async function sendAiChat(req: AiChatRequest): Promise<AiChatResponse> {
  const res = await fetch('/api/v2/ai/chat', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(req),
    credentials: 'include',
  })
  if (!res.ok) throw await parseError(res, 'AI request failed')
  return res.json()
}

export async function getAdminAiConfig(): Promise<AdminAiConfig> {
  const res = await fetch('/api/v1/admin/ai-config', { credentials: 'include' })
  if (!res.ok) throw await parseError(res, 'Failed to load AI config')
  return res.json()
}

export async function saveAdminAiConfig(payload: {
  provider: AiProviderId
  model?: string
  baseUrl?: string
  apiKey?: string
  clearApiKey?: boolean
}): Promise<AdminAiConfig> {
  const res = await fetch('/api/v1/admin/ai-config', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(payload),
    credentials: 'include',
  })
  if (!res.ok) throw await parseError(res, 'Failed to save AI config')
  return res.json()
}
