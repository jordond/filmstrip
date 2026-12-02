export interface Steps {
  trim: boolean
  grade: boolean
  title: boolean
}

export type Control = ({ name: 'steps' } & Steps) | { name: 'export' } | { name: 'save' } | { name: 'cancel' } | { name: 'retry' }

export interface Ready {
  type: 'ready'
}

export interface Failed {
  type: 'failed'
}

export type ExportReport = { state: 'idle' } | { state: 'running'; fraction: number } | { state: 'done' }

export interface TrimRange {
  startMs: number
  endMs: number
}

export interface Status {
  type: 'status'
  positionMs: number
  durationMs: number | null
  trimRange: TrimRange | null
  export: ExportReport
  exportRefusal: string | null
  error: string | null
  awaitingTap: boolean
}

export type AppMessage = Ready | Failed | Status

export function encodeControl(control: Control): string {
  return JSON.stringify({ type: 'control', ...control })
}

export const MAX_MESSAGE_CHARS = 65536

function decodeRange(value: unknown): TrimRange | null | undefined {
  if (value === null) return null
  if (typeof value !== 'object') return undefined
  const { startMs, endMs } = value as Record<string, unknown>
  return typeof startMs === 'number' && typeof endMs === 'number' ? { startMs, endMs } : undefined
}

function decodeExport(value: unknown): ExportReport | undefined {
  if (typeof value !== 'object' || value === null) return undefined
  const { state, fraction } = value as Record<string, unknown>
  if (state === 'idle' || state === 'done') return { state }
  return state === 'running' && typeof fraction === 'number' ? { state, fraction } : undefined
}

export function decodeAppMessage(text: string): AppMessage | null {
  if (text.length > MAX_MESSAGE_CHARS) return null
  let parsed: unknown
  try {
    parsed = JSON.parse(text)
  } catch {
    return null
  }
  if (typeof parsed !== 'object' || parsed === null) return null
  const message = parsed as Record<string, unknown>
  if (message.type === 'ready') return { type: 'ready' }
  if (message.type === 'failed') return { type: 'failed' }
  if (message.type !== 'status') return null
  const { positionMs, durationMs, exportRefusal, error, awaitingTap } = message
  const trimRange = decodeRange(message.trimRange)
  const report = decodeExport(message.export)
  if (typeof positionMs !== 'number') return null
  if (durationMs !== null && typeof durationMs !== 'number') return null
  if (trimRange === undefined || report === undefined) return null
  if (exportRefusal !== null && typeof exportRefusal !== 'string') return null
  if (error !== null && typeof error !== 'string') return null
  if (typeof awaitingTap !== 'boolean') return null
  return { type: 'status', positionMs, durationMs, trimRange, export: report, exportRefusal, error, awaitingTap }
}

export interface FrameEvent {
  origin: string
  source: unknown
  data: unknown
}

export function messageFromFrame(event: FrameEvent, origin: string, frame: unknown): AppMessage | null {
  if (event.origin !== origin || event.source !== frame || typeof event.data !== 'string') return null
  return decodeAppMessage(event.data)
}

export interface FrameHost {
  location: { origin: string }
  addEventListener(type: 'message', listener: (event: FrameEvent) => void): void
  removeEventListener(type: 'message', listener: (event: FrameEvent) => void): void
}

export interface FrameElement {
  contentWindow: { postMessage(message: string, targetOrigin: string): void } | null
}

export interface FrameLink {
  send(control: Control): void
  close(): void
}

export function connectFrame(
  iframe: FrameElement,
  onMessage: (message: AppMessage) => void,
  host: FrameHost = window,
): FrameLink {
  const origin = host.location.origin
  const waiting: string[] = []
  let ready = false
  const listener = (event: FrameEvent) => {
    const message = messageFromFrame(event, origin, iframe.contentWindow)
    if (message === null) return
    if (message.type === 'failed' && ready) return
    if (message.type === 'ready' && !ready) {
      ready = true
      for (const text of waiting.splice(0)) iframe.contentWindow?.postMessage(text, origin)
    }
    onMessage(message)
  }
  host.addEventListener('message', listener)
  return {
    send(control) {
      const text = encodeControl(control)
      if (ready) iframe.contentWindow?.postMessage(text, origin)
      else waiting.push(text)
    },
    close: () => host.removeEventListener('message', listener),
  }
}
