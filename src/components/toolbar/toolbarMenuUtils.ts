import { useEffect } from 'react'

/** Close a dropdown when clicking outside or pressing Escape. */
export function useDropdownDismiss(
  ref: React.RefObject<HTMLElement | null>,
  isOpen: boolean,
  onClose: () => void,
) {
  useEffect(() => {
    if (!isOpen) return
    const handler = (e: MouseEvent | KeyboardEvent) => {
      if (e instanceof KeyboardEvent && e.key === 'Escape') { onClose(); return }
      if (e instanceof MouseEvent && ref.current && !ref.current.contains(e.target as Node)) onClose()
    }
    document.addEventListener('mousedown', handler)
    document.addEventListener('keydown', handler)
    return () => {
      document.removeEventListener('mousedown', handler)
      document.removeEventListener('keydown', handler)
    }
  }, [isOpen, onClose, ref])
}

/** Keyboard navigation (ArrowDown / ArrowUp / Home / End) for dropdown menus. */
export function handleMenuKeyDown(e: React.KeyboardEvent<HTMLDivElement>) {
  if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(e.key)) return
  e.preventDefault()
  const items = Array.from(
    (e.currentTarget as HTMLElement).querySelectorAll<HTMLElement>('[role="menuitem"]:not([disabled])'),
  )
  if (items.length === 0) return
  const current = document.activeElement as HTMLElement
  const idx = items.indexOf(current)
  let next: HTMLElement | undefined
  if (e.key === 'ArrowDown') next = items[(idx + 1) % items.length]
  else if (e.key === 'ArrowUp') next = items[(idx - 1 + items.length) % items.length]
  else if (e.key === 'Home') next = items[0]
  else if (e.key === 'End') next = items[items.length - 1]
  next?.focus()
}
