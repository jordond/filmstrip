import { withBase } from './base.ts'

export const DEMO_SRC = withBase('/demo/app/')

export const DEMO_SIZE = 'about 16 MB'

export const TRY_SRC = withBase('/demo/try/')

export const PLAYGROUND_SRC = withBase('/demo/playground/')

export function playgroundUrl(sample: string): string {
  return `${PLAYGROUND_SRC}?sample=${encodeURIComponent(sample)}`
}

export function demoUrl(src: string): string {
  return `${src}${src.includes('?') ? '&' : '?'}embed=tv`
}

export function demoIframe(src: string, onLoad?: () => void): HTMLIFrameElement {
  const iframe = document.createElement('iframe')
  iframe.src = demoUrl(src)
  iframe.title = 'filmstrip sample'
  iframe.allow = 'fullscreen'
  if (onLoad) iframe.addEventListener('load', onLoad, { once: true })
  return iframe
}

export type WebCodecsSupport = 'full' | 'previewOnly' | 'none'

export function webCodecsSupport(globals: object): WebCodecsSupport {
  if (!('VideoDecoder' in globals)) return 'none'
  return 'VideoEncoder' in globals ? 'full' : 'previewOnly'
}

export function canLoadDemo(support: WebCodecsSupport): boolean {
  return support !== 'none'
}

export interface Hideable {
  hidden: boolean | string
}

export interface DemoPanels {
  offer: Hideable
  noWebCodecs: Hideable
}

export function gateLoad(support: WebCodecsSupport, panels: DemoPanels, arm: () => void): void {
  if (canLoadDemo(support)) {
    arm()
    return
  }
  panels.offer.hidden = true
  panels.noWebCodecs.hidden = false
}
