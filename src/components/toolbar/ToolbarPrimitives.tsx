import { cn } from '@/lib/utils'
import { Tooltip } from '@/components/common/Tooltip'
import { ToolbarIndicatorDot } from './ToolbarIndicatorDot'

/** 細いグループ内セパレーター */
export function Divider() {
  return <div className="w-px h-5 bg-border mx-0.5 shrink-0" />
}

/** 太いグループ間セパレーター（視覚的なグルーピング用） */
export function GroupDivider() {
  return <div className="w-px h-6 bg-border/60 mx-2 shrink-0" />
}

export function MenuButton({
  onClick,
  disabled,
  icon,
  label,
  title,
}: {
  onClick: () => void
  disabled?: boolean
  icon: React.ReactNode
  label: string
  title?: string
}) {
  return (
    <button
      role="menuitem"
      onClick={onClick}
      disabled={disabled}
      title={title}
      className="w-full flex items-center gap-2 px-3 py-1.5 text-xs hover:bg-accent disabled:opacity-40 disabled:cursor-not-allowed"
    >
      {icon}
      {label}
    </button>
  )
}

export function ToolbarButton({
  children,
  onClick,
  disabled,
  title,
  active,
  indicator,
  ariaExpanded,
  ariaHasPopup,
}: {
  children: React.ReactNode
  onClick?: () => void
  disabled?: boolean
  title?: string
  /**
   * Pressed / expanded look (solid primary fill). Use ONLY for "this button is
   * currently held down": an ON/OFF toggle that is ON, or a dropdown whose
   * menu is open. Do NOT pass derived state such as "has unsaved changes" or
   * "clipboard is non-empty" here — that reads as a stuck button (#498); use
   * `indicator` (or a badge inside `children`) for that instead.
   */
  active?: boolean
  /** Show a small corner dot: "state present" notification, not a pressed look. */
  indicator?: boolean
  ariaExpanded?: boolean
  ariaHasPopup?: 'menu' | 'listbox' | 'dialog' | 'true'
}) {
  return (
    <Tooltip content={title} placement="bottom">
      <button
        onClick={onClick}
        disabled={disabled}
        aria-label={title}
        aria-pressed={active !== undefined && ariaExpanded === undefined ? active : undefined}
        aria-expanded={ariaExpanded}
        aria-haspopup={ariaHasPopup}
        className={cn(
          'relative flex items-center px-1.5 py-1 rounded text-sm transition-colors shrink-0',
          active ? 'bg-primary text-primary-foreground' : 'hover:bg-accent text-foreground',
          'disabled:opacity-30 disabled:cursor-not-allowed',
        )}
      >
        {children}
        {indicator && !active && <ToolbarIndicatorDot />}
      </button>
    </Tooltip>
  )
}
