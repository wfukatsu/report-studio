import { describe, expect, it } from 'vitest'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { buildElementCatalog } from './elementCatalog'
import { ELEMENT_TYPES } from '../../types/elementTypes'

describe('element-catalog.json drift guard', () => {
  it('covers all ELEMENT_TYPES and matches checked-in schemas/element-catalog.json', () => {
    const generated = buildElementCatalog()
    expect(generated.elementCount).toBe(ELEMENT_TYPES.length)
    expect(generated.elements.map((e) => e.type)).toEqual([...ELEMENT_TYPES])

    const checkedInPath = resolve(import.meta.dirname, '../../../schemas/element-catalog.json')
    const checkedIn = JSON.parse(readFileSync(checkedInPath, 'utf8'))
    expect(checkedIn).toEqual(generated)
  })
})
