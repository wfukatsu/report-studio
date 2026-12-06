/**
 * AiSettings — Admin UI for configuring the BYOK LLM provider used by the
 * browser editor's built-in AI chat (Phase 4).
 */
import { useCallback, useEffect, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Loader2, Sparkles, Check } from 'lucide-react'
import { toast } from 'sonner'
import {
  getAdminAiConfig,
  saveAdminAiConfig,
  type AdminAiConfig,
  type AiProviderId,
} from '@/api/aiApi'

const DEFAULT_MODELS: Record<AiProviderId, string> = {
  openai: 'gpt-4.1-mini',
  anthropic: 'claude-sonnet-4-5',
  gemini: 'gemini-2.5-flash',
  openai_compatible: 'llama3.2',
}

export function AiSettings() {
  const { t } = useTranslation('components')
  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [config, setConfig] = useState<AdminAiConfig | null>(null)
  const [provider, setProvider] = useState<AiProviderId>('openai')
  const [model, setModel] = useState(DEFAULT_MODELS.openai)
  const [baseUrl, setBaseUrl] = useState('')
  const [apiKey, setApiKey] = useState('')
  const [clearApiKey, setClearApiKey] = useState(false)

  useEffect(() => {
    getAdminAiConfig()
      .then((cfg) => {
        setConfig(cfg)
        if (cfg.provider && cfg.provider in DEFAULT_MODELS) {
          setProvider(cfg.provider as AiProviderId)
        }
        if (cfg.model) setModel(cfg.model)
        if (cfg.baseUrl) setBaseUrl(cfg.baseUrl)
      })
      .catch(() => toast.error(t('admin.aiSettings.fetchFailed')))
      .finally(() => setLoading(false))
  }, [t])

  const handleProviderChange = (next: AiProviderId) => {
    setProvider(next)
    setModel(DEFAULT_MODELS[next])
  }

  const handleSave = useCallback(async () => {
    if (saving) return
    setSaving(true)
    try {
      const updated = await saveAdminAiConfig({
        provider,
        model: model.trim(),
        baseUrl: baseUrl.trim(),
        ...(apiKey.trim() ? { apiKey: apiKey.trim() } : {}),
        ...(clearApiKey ? { clearApiKey: true } : {}),
      })
      setConfig(updated)
      setApiKey('')
      setClearApiKey(false)
      toast.success(t('admin.aiSettings.saved'))
    } catch (err) {
      toast.error(err instanceof Error ? err.message : t('admin.aiSettings.saveFailed'))
    } finally {
      setSaving(false)
    }
  }, [saving, provider, model, baseUrl, apiKey, clearApiKey, t])

  if (loading) {
    return (
      <div className="flex justify-center p-6">
        <Loader2 className="w-5 h-5 animate-spin text-muted-foreground" />
      </div>
    )
  }

  return (
    <div className="p-4 space-y-4">
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <Sparkles className="w-4 h-4 text-primary" />
          <h2 className="text-sm font-medium">{t('admin.aiSettings.title')}</h2>
        </div>
        {config?.enabled && (
          <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-green-50 text-green-700 border border-green-200 text-[11px] font-medium">
            <Check className="w-3 h-3" />
            {t('admin.aiSettings.enabledBadge')}
          </span>
        )}
      </div>
      <p className="text-xs text-muted-foreground leading-relaxed">
        {t('admin.aiSettings.description')}
      </p>

      <div className="space-y-3 text-xs">
        <label className="block space-y-1">
          <span className="font-medium">{t('admin.aiSettings.providerLabel')}</span>
          <select
            value={provider}
            onChange={(e) => handleProviderChange(e.target.value as AiProviderId)}
            className="w-full px-2.5 py-1.5 rounded border bg-background text-sm"
          >
            <option value="openai">OpenAI</option>
            <option value="anthropic">Anthropic (Claude)</option>
            <option value="gemini">Google Gemini</option>
            <option value="openai_compatible">{t('admin.aiSettings.providerCompatible')}</option>
          </select>
        </label>

        <label className="block space-y-1">
          <span className="font-medium">{t('admin.aiSettings.modelLabel')}</span>
          <input
            type="text"
            value={model}
            onChange={(e) => setModel(e.target.value)}
            placeholder={DEFAULT_MODELS[provider]}
            className="w-full px-2.5 py-1.5 rounded border bg-background text-sm font-mono"
          />
        </label>

        <label className="block space-y-1">
          <span className="font-medium">
            {t('admin.aiSettings.baseUrlLabel')}
            {provider === 'openai_compatible' ? ' *' : ''}
          </span>
          <input
            type="url"
            value={baseUrl}
            onChange={(e) => setBaseUrl(e.target.value)}
            placeholder={
              provider === 'openai_compatible'
                ? 'http://localhost:11434'
                : t('admin.aiSettings.baseUrlOptional')
            }
            className="w-full px-2.5 py-1.5 rounded border bg-background text-sm font-mono"
          />
        </label>

        <div className="space-y-1">
          <div className="flex items-center justify-between">
            <span className="font-medium">{t('admin.aiSettings.apiKeyLabel')}</span>
            {config?.hasApiKey && (
              <span className="text-[11px] text-green-700">
                {t('admin.aiSettings.apiKeyConfigured')}
              </span>
            )}
          </div>
          <input
            type="password"
            value={apiKey}
            onChange={(e) => {
              setApiKey(e.target.value)
              if (e.target.value) setClearApiKey(false)
            }}
            placeholder={
              config?.hasApiKey
                ? t('admin.aiSettings.apiKeyKeepPlaceholder')
                : t('admin.aiSettings.apiKeyPlaceholder')
            }
            className="w-full px-2.5 py-1.5 rounded border bg-background text-sm font-mono"
          />
          {config?.hasApiKey && (
            <label className="inline-flex items-center gap-1.5 text-[11px] text-muted-foreground pt-1">
              <input
                type="checkbox"
                checked={clearApiKey}
                onChange={(e) => setClearApiKey(e.target.checked)}
              />
              <span>{t('admin.aiSettings.clearApiKey')}</span>
            </label>
          )}
        </div>

        <button
          type="button"
          onClick={() => void handleSave()}
          disabled={saving}
          className="text-sm px-4 py-1.5 rounded bg-primary text-primary-foreground hover:opacity-90 disabled:opacity-40 flex items-center gap-1.5"
        >
          {saving && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
          {t('admin.aiSettings.save')}
        </button>
      </div>
    </div>
  )
}
