/**
 * variantApplicator — apply an OutputVariant to a set of pages before PDF export.
 *
 * Creates a new page array (immutable) with:
 * - Hidden elements removed (via hiddenElementIds)
 * - Text content replaced / masked (fullReplace / partial)
 *
 * The original pages are never mutated.
 */

import type { PageDef, ReportElement, OutputVariant, MaskingRule } from '@/types'
import { resolveField, interpolate } from './dataBinding'

// ---------------------------------------------------------------------------
// Partial mask helper
// ---------------------------------------------------------------------------

/**
 * Partial mask: keep `keepFirst` leading and `keepLast` trailing chars, star
 * the middle. Shared with the client PDF fallback (`exportUtils.onclone`) and
 * kept in exact parity with server `VariantContext.applyPartial` (#61, #554).
 *
 * When `keepFirst + keepLast >= value.length`, masks every character rather
 * than leaking short secrets in plaintext.
 */
export function applyPartialMask(value: string, keepFirst?: number, keepLast?: number): string {
  const len = value.length
  if (len === 0) return ''
  const first = Math.max(0, keepFirst ?? 0)
  const last = Math.max(0, keepLast ?? 0)
  if (first + last >= len) return '*'.repeat(len)
  const suffix = last > 0 ? value.slice(len - last) : ''
  return value.slice(0, first) + '*'.repeat(len - first - last) + suffix
}

// ---------------------------------------------------------------------------
// Single element masking
// ---------------------------------------------------------------------------

function applyMaskingToElement(
  el: ReportElement,
  rules: MaskingRule[],
  data?: Record<string, unknown>,
): ReportElement {
  const rule = rules.find((r) => r.targetElementId === el.id)
  if (!rule) return el

  if (rule.type === 'fullReplace') {
    const replacement = rule.replaceValue ?? ''
    if (el.type === 'text') {
      return { ...el, content: replacement } as ReportElement
    }
    if (el.type === 'dataField') {
      return { ...el, fieldKey: '', fallbackText: replacement, format: undefined } as ReportElement
    }
    if (el.type === 'barcode') {
      return { ...el, value: replacement } as ReportElement
    }
    return el
  }

  if (rule.type === 'partial') {
    if (el.type === 'text') {
      const rawContent = typeof el.content === 'string' ? el.content : ''
      const resolved =
        data && rawContent.includes('{{') ? interpolate(rawContent, data) : rawContent
      return { ...el, content: applyPartialMask(resolved, rule.keepFirst, rule.keepLast) }
    }
    // dataField partial: mask the resolved data value (not the fieldKey identifier — #554)
    if (el.type === 'dataField') {
      const resolved =
        data && el.fieldKey ? resolveField(data, el.fieldKey) : ''
      const sourceText = resolved || (el.fallbackText ?? '')
      const masked = applyPartialMask(sourceText, rule.keepFirst, rule.keepLast)
      return { ...el, fieldKey: '', fallbackText: masked, format: undefined } as ReportElement
    }
    if (el.type === 'barcode') {
      const sourceText = typeof el.value === 'string' ? el.value : ''
      return { ...el, value: applyPartialMask(sourceText, rule.keepFirst, rule.keepLast) } as ReportElement
    }
    return el
  }

  if ((rule as { type?: string }).type === 'hidden') {
    if (el.type === 'text') return { ...el, content: '' } as ReportElement
    if (el.type === 'dataField') {
      return { ...el, fieldKey: '', fallbackText: '', format: undefined } as ReportElement
    }
    if (el.type === 'barcode') return { ...el, value: '' } as ReportElement
    return el
  }

  return el
}

// ---------------------------------------------------------------------------
// Main entry point
// ---------------------------------------------------------------------------

/**
 * Apply a variant to pages, returning a new page array safe for PDF export.
 * Returns the original pages unchanged when variant is null.
 *
 * When `data` is supplied, dynamic bindings (`dataField.fieldKey` and `{{token}}`
 * interpolations in `text`) are resolved before partial masking so actual values
 * are masked instead of field identifiers (#554).
 */
export function applyVariant(
  pages: PageDef[],
  variant: OutputVariant | null,
  data?: Record<string, unknown>,
): PageDef[] {
  if (!variant) return pages

  const hiddenSet = new Set(variant.hiddenElementIds)

  return pages.map((page) => ({
    ...page,
    sections: page.sections.map((section) => ({
      ...section,
      elements: section.elements
        .filter((el) => !hiddenSet.has(el.id))
        .map((el) => applyMaskingToElement(el, variant.maskingRules, data)),
    })),
  }))
}
