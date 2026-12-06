/**
 * Permission tier parsing and CLI argument helpers for @report-studio/mcp.
 *
 * Tiers:
 *   - read        : inspect, render preview/pdf/excel, diagnose, catalog/table scan
 *   - write       : template create/edit/restore, batch jobs, responses, master data writes
 *   - destructive : hard template delete, ScalarDB row insert/update/delete (OPT-IN ONLY)
 */

export const VALID_TIERS = new Set(['read', 'write', 'destructive'])
export const DEFAULT_TIERS = ['read', 'write']

export function parseTiers(spec) {
  if (!spec || typeof spec !== 'string' || !spec.trim()) {
    return new Set(DEFAULT_TIERS)
  }
  const parsed = new Set()
  for (const part of spec.split(',')) {
    const t = part.trim().toLowerCase()
    if (!t) continue
    if (!VALID_TIERS.has(t)) {
      throw new Error(`Invalid tier "${t}". Valid tiers: read, write, destructive`)
    }
    parsed.add(t)
  }
  if (parsed.size === 0) return new Set(DEFAULT_TIERS)
  return parsed
}

export function parseCliFlags(argv) {
  const out = {}
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i]
    if (!arg.startsWith('--')) continue
    const eq = arg.indexOf('=')
    if (eq > 0) {
      out[arg.slice(2, eq)] = arg.slice(eq + 1)
    } else if (argv[i + 1] && !argv[i + 1].startsWith('--')) {
      out[arg.slice(2)] = argv[++i]
    } else {
      out[arg.slice(2)] = true
    }
  }
  return out
}
