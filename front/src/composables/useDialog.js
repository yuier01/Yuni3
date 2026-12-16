import { nextTick, onBeforeUnmount, watch } from 'vue'

const FOCUSABLE = [
  'a[href]',
  'button:not([disabled])',
  'textarea:not([disabled])',
  'input:not([disabled])',
  'select:not([disabled])',
  '[tabindex]:not([tabindex="-1"])',
].join(',')

/**
 * Shared dialog behaviour: Escape to close, Tab focus containment, initial
 * focus and focus restoration after close.
 */
export function useDialog(visible, { onClose, panelRef, initialFocusRef }) {
  let previousFocus = null

  function onKeydown(event) {
    if (!visible.value) return
    if (event.key === 'Escape') {
      event.preventDefault()
      event.stopPropagation()
      onClose()
      return
    }
    if (event.key !== 'Tab' || !panelRef.value) return
    const focusable = [...panelRef.value.querySelectorAll(FOCUSABLE)]
      .filter(element => element.offsetParent !== null)
    if (!focusable.length) {
      event.preventDefault()
      panelRef.value.focus()
      return
    }
    const first = focusable[0]
    const last = focusable[focusable.length - 1]
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault()
      last.focus()
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault()
      first.focus()
    }
  }

  const stop = watch(visible, async (open) => {
    if (open) {
      previousFocus = document.activeElement
      document.addEventListener('keydown', onKeydown, true)
      await nextTick()
      const target = initialFocusRef?.value || panelRef.value
      target?.focus()
    } else {
      document.removeEventListener('keydown', onKeydown, true)
      if (previousFocus && typeof previousFocus.focus === 'function') previousFocus.focus()
      previousFocus = null
    }
  }, { immediate: true })

  onBeforeUnmount(() => {
    stop()
    document.removeEventListener('keydown', onKeydown, true)
  })
}
