import type { PageDef, Section } from '@/types'
import { cloneSectionForPage } from '@/lib/sectionUtils'

/**
 * Recalculate the body section height so that the total of all sections
 * equals page.height. Header and footer keep their own heights; the body
 * section absorbs the remainder. Minimum body height is 50mm.
 */
export function fitBodyToPage(page: PageDef): void {
  const body = page.sections.find((s) => s.sectionType === 'body')
  if (!body) return
  const nonBodyHeight = page.sections
    .filter((s) => s.sectionType !== 'body')
    .reduce((sum, s) => sum + s.height, 0)
  body.height = Math.max(50, page.height - nonBodyHeight)
}

/** Remove element IDs from page.groups and prune any groups that become empty. */
export function pruneRemovedFromGroups(page: PageDef, removedIds: Set<string>): void {
  if (!page.groups) return
  page.groups = page.groups
    .map((g) => ({ ...g, elementIds: g.elementIds.filter((id) => !removedIds.has(id)) }))
    .filter((g) => g.elementIds.length > 0)
}

/** Sync a master header/footer section across all pages and refit body height. */
export function applyMasterSection(
  pages: PageDef[],
  type: 'header' | 'footer',
  section: Section | null,
): void {
  for (const page of pages) {
    if (section) {
      const idx = page.sections.findIndex((sec) => sec.sectionType === type)
      const cloned = cloneSectionForPage(section)
      if (idx !== -1) {
        page.sections[idx] = cloned
      } else if (type === 'header') {
        page.sections.unshift(cloned)
      } else {
        page.sections.push(cloned)
      }
    } else {
      page.sections = page.sections.filter((sec) => sec.sectionType !== type)
    }
    fitBodyToPage(page)
  }
}
