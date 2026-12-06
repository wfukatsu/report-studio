/**
 * AiChatPanel — Browser editor built-in AI assistant (Phase 4).
 *
 * Sends the live editor definition, active page index, and selected element IDs
 * to `POST /api/v2/ai/chat`. Generated `ops[]` are pre-validated server-side
 * through `TemplateOpsApplier` and displayed as a diff preview card. Clicking
 * "Apply" commits the validated definition via `applyAiDefinition()` so native
 * Ctrl+Z / Cmd+Z Undo & Redo works seamlessly.
 */
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { useShallow } from 'zustand/shallow'
import { Sparkles, Send, Check, X, Undo2, Trash2, Loader2, AlertTriangle } from 'lucide-react'
import { toast } from 'sonner'
import { useReportStore, selectActivePageId } from '@/store/reportStore'
import {
  getAiStatus,
  sendAiChat,
  type AiChatPreview,
  type AiChatTurn,
  type AiStatus,
} from '@/api/aiApi'

interface ChatEntry {
  id: string
  role: 'user' | 'assistant'
  content: string
  preview?: AiChatPreview | null
  status?: 'pending' | 'applied' | 'dismissed'
}

export function AiChatPanel() {
  const { t } = useTranslation('components')
  const backendConnected = useReportStore((s) => s.backendConnected)
  const definition = useReportStore((s) => s.definition)
  const currentTemplateId = useReportStore((s) => s.currentTemplateId)
  const activePageId = useReportStore(selectActivePageId)
  const selectedIds = useReportStore(useShallow((s) => s.selection.selectedElementIds))
  const applyAiDefinition = useReportStore((s) => s.applyAiDefinition)
  const undo = useReportStore((s) => s.undo)

  const [aiStatus, setAiStatus] = useState<AiStatus | null>(null)
  const [statusLoading, setStatusLoading] = useState(true)
  const [messages, setMessages] = useState<ChatEntry[]>([])
  const [input, setInput] = useState('')
  const [sending, setSending] = useState(false)
  const listEndRef = useRef<HTMLDivElement>(null)

  const activePageIndex = useMemo(() => {
    const idx = definition.pages.findIndex((p) => p.id === activePageId)
    return idx >= 0 ? idx : 0
  }, [definition.pages, activePageId])

  useEffect(() => {
    if (!backendConnected) return
    let cancelled = false
    getAiStatus()
      .then((status) => {
        if (!cancelled) setAiStatus(status)
      })
      .catch(() => {
        if (!cancelled) setAiStatus({ enabled: false, provider: '', model: '' })
      })
      .finally(() => {
        if (!cancelled) setStatusLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [backendConnected])

  const effectiveStatus = backendConnected ? aiStatus : null
  const effectiveStatusLoading = backendConnected && statusLoading

  useEffect(() => {
    listEndRef.current?.scrollIntoView({ behavior: 'smooth' })
  }, [messages.length, sending])

  const sendPrompt = useCallback(
    async (text: string) => {
      const trimmed = text.trim()
      if (!trimmed || sending) return
      const userEntry: ChatEntry = {
        id: `u-${Date.now()}`,
        role: 'user',
        content: trimmed,
      }
      const history: AiChatTurn[] = messages.slice(-8).map((m) => ({
        role: m.role,
        content: m.content,
      }))
      setMessages((prev) => [...prev, userEntry])
      setInput('')
      setSending(true)
      try {
        const res = await sendAiChat({
          message: trimmed,
          history,
          definition,
          templateId: currentTemplateId,
          activePageIndex,
          selectedElementIds: selectedIds,
        })
        const assistantEntry: ChatEntry = {
          id: `a-${Date.now()}`,
          role: 'assistant',
          content: res.reply,
          preview: res.preview,
          status: res.preview?.ok ? 'pending' : undefined,
        }
        setMessages((prev) => [...prev, assistantEntry])
      } catch (err) {
        const msg = err instanceof Error ? err.message : t('sidebar.aiChat.sendFailed')
        toast.error(msg)
        setMessages((prev) => [
          ...prev,
          { id: `e-${Date.now()}`, role: 'assistant', content: msg },
        ])
      } finally {
        setSending(false)
      }
    },
    [sending, messages, definition, currentTemplateId, activePageIndex, selectedIds, t],
  )

  const handleApply = useCallback(
    (entry: ChatEntry) => {
      if (!entry.preview?.ok || !entry.preview.definition) return
      applyAiDefinition(entry.preview.definition)
      setMessages((prev) =>
        prev.map((m) => (m.id === entry.id ? { ...m, status: 'applied' } : m)),
      )
      toast.success(t('sidebar.aiChat.appliedToast'))
    },
    [applyAiDefinition, t],
  )

  const handleDismiss = useCallback((entryId: string) => {
    setMessages((prev) =>
      prev.map((m) => (m.id === entryId ? { ...m, status: 'dismissed' } : m)),
    )
  }, [])

  const handleUndo = useCallback(
    (entryId: string) => {
      undo()
      setMessages((prev) =>
        prev.map((m) => (m.id === entryId ? { ...m, status: 'pending' } : m)),
      )
      toast.info(t('sidebar.aiChat.undoneToast'))
    },
    [undo, t],
  )

  const suggestions = [
    t('sidebar.aiChat.suggestionBoldCenter'),
    t('sidebar.aiChat.suggestionAddPageNumber'),
    t('sidebar.aiChat.suggestionAlignRight'),
  ]

  if (!backendConnected) {
    return (
      <div className="p-3 text-xs text-muted-foreground space-y-2">
        <div className="flex items-center gap-1.5 font-medium text-foreground">
          <Sparkles className="w-3.5 h-3.5 text-primary" />
          <span>{t('sidebar.aiChat.title')}</span>
        </div>
        <p>{t('sidebar.aiChat.backendRequired')}</p>
      </div>
    )
  }

  return (
    <div className="flex flex-col h-full text-xs">
      {/* Header */}
      <div className="px-3 py-2 border-b flex items-center justify-between gap-2 shrink-0">
        <div className="flex items-center gap-1.5 min-w-0">
          <Sparkles className="w-3.5 h-3.5 text-primary shrink-0" />
          <span className="font-medium truncate">{t('sidebar.aiChat.title')}</span>
        </div>
        <div className="flex items-center gap-1.5 shrink-0">
          {effectiveStatus?.enabled && (
            <span
              className="px-1.5 py-0.5 rounded bg-muted text-[10px] font-mono text-muted-foreground truncate max-w-[110px]"
              title={`${effectiveStatus.provider} / ${effectiveStatus.model}`}
            >
              {effectiveStatus.model}
            </span>
          )}
          {messages.length > 0 && (
            <button
              type="button"
              onClick={() => setMessages([])}
              className="p-1 rounded hover:bg-muted text-muted-foreground hover:text-foreground"
              title={t('sidebar.aiChat.clear')}
              aria-label={t('sidebar.aiChat.clear')}
            >
              <Trash2 className="w-3 h-3" />
            </button>
          )}
        </div>
      </div>

      {/* Editor Context Pill */}
      <div className="px-3 py-1.5 bg-muted/40 border-b text-[11px] text-muted-foreground flex items-center justify-between shrink-0">
        <span>
          {t('sidebar.aiChat.contextPage', { page: activePageIndex + 1 })}
        </span>
        <span>
          {t('sidebar.aiChat.contextSelected', { count: selectedIds.length })}
        </span>
      </div>

      {/* Body */}
      <div className="flex-1 overflow-y-auto p-3 space-y-3">
        {effectiveStatusLoading ? (
          <div className="flex justify-center py-6">
            <Loader2 className="w-4 h-4 animate-spin text-muted-foreground" />
          </div>
        ) : !effectiveStatus?.enabled ? (
          <div className="rounded-md border border-amber-200 bg-amber-50 p-3 text-amber-900 space-y-1.5">
            <p className="font-medium">{t('sidebar.aiChat.notConfiguredTitle')}</p>
            <p className="text-[11px] leading-relaxed">{t('sidebar.aiChat.notConfiguredHint')}</p>
          </div>
        ) : messages.length === 0 ? (
          <div className="space-y-3">
            <p className="text-muted-foreground leading-relaxed">
              {t('sidebar.aiChat.welcome')}
            </p>
            <div className="space-y-1.5">
              <p className="text-[10px] font-medium text-muted-foreground uppercase tracking-wide">
                {t('sidebar.aiChat.examplesLabel')}
              </p>
              {suggestions.map((s) => (
                <button
                  key={s}
                  type="button"
                  onClick={() => void sendPrompt(s)}
                  className="w-full text-left px-2.5 py-1.5 rounded border bg-background hover:bg-muted/60 text-[11px] transition-colors"
                >
                  {s}
                </button>
              ))}
            </div>
          </div>
        ) : (
          messages.map((m) => (
            <div
              key={m.id}
              className={m.role === 'user' ? 'flex justify-end' : 'space-y-1.5'}
            >
              <div
                className={
                  m.role === 'user'
                    ? 'rounded-lg bg-primary text-primary-foreground px-2.5 py-1.5 max-w-[90%] whitespace-pre-wrap'
                    : 'rounded-lg bg-muted/60 border px-2.5 py-2 whitespace-pre-wrap'
                }
              >
                {m.content}
              </div>

              {/* Diff Preview Card */}
              {m.preview && (
                <div className="rounded-md border bg-card p-2.5 space-y-2">
                  {m.preview.ok ? (
                    <>
                      <p className="text-[11px] font-medium text-foreground">
                        {t('sidebar.aiChat.diffHeading', { count: m.preview.applied.length })}
                      </p>
                      <ul className="space-y-0.5 font-mono text-[10px] text-muted-foreground max-h-32 overflow-y-auto">
                        {m.preview.applied.map((op, i) => (
                          <li key={i} className="truncate" title={op.summary}>
                            {op.summary}
                          </li>
                        ))}
                      </ul>
                      {m.preview.warnings.length > 0 && (
                        <div className="rounded bg-amber-50 border border-amber-200 px-2 py-1 text-[10px] text-amber-800 space-y-0.5">
                          {m.preview.warnings.map((w, i) => (
                            <p key={i} className="flex items-start gap-1">
                              <AlertTriangle className="w-3 h-3 shrink-0 mt-0.5" />
                              <span>{w}</span>
                            </p>
                          ))}
                        </div>
                      )}
                      <div className="flex items-center gap-1.5 pt-1">
                        {m.status === 'pending' && (
                          <>
                            <button
                              type="button"
                              onClick={() => handleApply(m)}
                              className="flex-1 px-2 py-1 rounded bg-primary text-primary-foreground hover:opacity-90 flex items-center justify-center gap-1 text-[11px] font-medium"
                            >
                              <Check className="w-3 h-3" />
                              {t('sidebar.aiChat.apply')}
                            </button>
                            <button
                              type="button"
                              onClick={() => handleDismiss(m.id)}
                              className="px-2 py-1 rounded border hover:bg-muted text-muted-foreground flex items-center gap-1 text-[11px]"
                            >
                              <X className="w-3 h-3" />
                              {t('sidebar.aiChat.dismiss')}
                            </button>
                          </>
                        )}
                        {m.status === 'applied' && (
                          <div className="flex items-center justify-between w-full text-[11px]">
                            <span className="text-green-700 font-medium flex items-center gap-1">
                              <Check className="w-3 h-3" />
                              {t('sidebar.aiChat.appliedBadge')}
                            </span>
                            <button
                              type="button"
                              onClick={() => handleUndo(m.id)}
                              className="px-2 py-0.5 rounded border hover:bg-muted text-muted-foreground flex items-center gap-1"
                            >
                              <Undo2 className="w-3 h-3" />
                              {t('sidebar.aiChat.undo')}
                            </button>
                          </div>
                        )}
                        {m.status === 'dismissed' && (
                          <span className="text-[11px] text-muted-foreground">
                            {t('sidebar.aiChat.dismissedBadge')}
                          </span>
                        )}
                      </div>
                    </>
                  ) : (
                    <div className="text-[11px] text-red-700 space-y-1">
                      <p className="font-medium">{t('sidebar.aiChat.validationFailed')}</p>
                      {m.preview.errors.map((e, i) => (
                        <p key={i} className="font-mono text-[10px]">
                          {e}
                        </p>
                      ))}
                    </div>
                  )}
                </div>
              )}
            </div>
          ))
        )}
        {sending && (
          <div className="flex items-center gap-1.5 text-muted-foreground text-[11px]">
            <Loader2 className="w-3.5 h-3.5 animate-spin" />
            <span>{t('sidebar.aiChat.thinking')}</span>
          </div>
        )}
        <div ref={listEndRef} />
      </div>

      {/* Input */}
      <form
        onSubmit={(e) => {
          e.preventDefault()
          void sendPrompt(input)
        }}
        className="p-2 border-t flex gap-1.5 shrink-0 bg-background"
      >
        <input
          type="text"
          value={input}
          onChange={(e) => setInput(e.target.value)}
          disabled={!effectiveStatus?.enabled || sending}
          placeholder={t('sidebar.aiChat.inputPlaceholder')}
          aria-label={t('sidebar.aiChat.inputPlaceholder')}
          className="flex-1 min-w-0 text-xs px-2 py-1.5 rounded border bg-background disabled:opacity-50"
        />
        <button
          type="submit"
          disabled={!effectiveStatus?.enabled || sending || !input.trim()}
          aria-label={t('sidebar.aiChat.send')}
          title={t('sidebar.aiChat.send')}
          className="px-2.5 py-1.5 rounded bg-primary text-primary-foreground hover:opacity-90 disabled:opacity-40 flex items-center"
        >
          <Send className="w-3.5 h-3.5" />
        </button>
      </form>
    </div>
  )
}
