import { useCallback, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { toast } from 'sonner'
import { ChevronDown, User } from 'lucide-react'
import { useReportStore } from '@/store/reportStore'
import { Divider } from './ToolbarPrimitives'
import { useDropdownDismiss } from './toolbarMenuUtils'

interface ToolbarUserMenuProps {
  onOpenServerSettings: () => void
}

/**
 * Signed-in user menu (settings / logout).
 */
export function ToolbarUserMenu({ onOpenServerSettings }: ToolbarUserMenuProps) {
  const { t } = useTranslation('toolbar')
  const currentUser = useReportStore((s) => s.currentUser)
  const logoutUser = useReportStore((s) => s.logoutUser)

  const [showUserMenu, setShowUserMenu] = useState(false)
  const userMenuRef = useRef<HTMLDivElement>(null)
  const closeUserMenu = useCallback(() => setShowUserMenu(false), [])
  useDropdownDismiss(userMenuRef, showUserMenu, closeUserMenu)

  if (!currentUser) return null

  return (
    <>
      <Divider />
      <div className="relative flex items-center" ref={userMenuRef}>
        <button
          onClick={() => setShowUserMenu((v) => !v)}
          className="flex items-center gap-1.5 h-7 px-2 rounded hover:bg-accent text-xs"
          aria-expanded={showUserMenu}
          aria-haspopup="menu"
          aria-label={t('user.menu')}
        >
          <User className="w-3.5 h-3.5" />
          <span className="max-w-[80px] truncate">{currentUser.displayName}</span>
          <ChevronDown className="w-3 h-3" />
        </button>
        {showUserMenu && (
          <div className="absolute top-full right-0 mt-1 bg-popover border rounded-md shadow-lg z-50 min-w-[140px] py-1">
            <button
              className="w-full text-left px-3 py-1.5 text-sm hover:bg-accent"
              onClick={() => { onOpenServerSettings(); setShowUserMenu(false) }}
            >
              {t('user.settings')}
            </button>
            <button
              className="w-full text-left px-3 py-1.5 text-sm hover:bg-accent text-red-600"
              onClick={() => { logoutUser().catch(() => toast.error(t('logoutFailed'))); setShowUserMenu(false) }}
            >
              {t('user.logout')}
            </button>
          </div>
        )}
      </div>
    </>
  )
}
