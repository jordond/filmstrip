export const PLATFORMS = [
  { name: 'Android', backend: 'Media3' },
  { name: 'Apple', backend: 'AVFoundation' },
  { name: 'Browser', backend: 'WebCodecs' },
  { name: 'JVM', backend: 'ffmpeg' },
] as const

export type Level = 'yes' | 'partial' | 'no'

export interface Support {
  level: Level
  note?: string
}

export interface Feature {
  name: string
  /** One entry per platform, in the order of PLATFORMS. */
  support: readonly [Support, Support, Support, Support]
}

const yes = (note?: string): Support => ({ level: 'yes', note })
const partial = (note: string): Support => ({ level: 'partial', note })
const no = (note?: string): Support => ({ level: 'no', note })
const everywhere = (name: string): Feature => ({ name, support: [yes(), yes(), yes(), yes()] })

const APPLE_GPU = 'Apple6 GPU on iOS'
const MULTI_INPUT = 'API 29+, opt in'

export const AREAS = {
  timeline: [
    everywhere('Clips and trims'),
    everywhere('Photos as clips'),
    { name: 'Solid colours', support: [partial('Tone maps HDR below API 34'), yes(), yes(), yes()] },
    everywhere('Speed and speed ramps'),
    everywhere('Extra audio tracks and loops'),
    { name: 'Video layers', support: [partial(MULTI_INPUT), yes(), yes(), yes()] },
    everywhere('Fade from or to a colour'),
    {
      name: 'Dissolve, wipe, slide and push between clips',
      support: [partial(MULTI_INPUT), yes(), yes(), yes()],
    },
    everywhere('Audio crossfade'),
  ],
  effects: [
    everywhere('Crop, scale, flip and rotate'),
    everywhere('Ken Burns'),
    everywhere('Colour effects'),
    { name: 'Blur and vignette', support: [yes(), partial(APPLE_GPU), yes(), yes()] },
    everywhere('Blurred fill'),
    {
      name: 'Filters, like VHS and film',
      support: [partial('OpenGL ES 3'), partial(APPLE_GPU), yes(), yes('Some run below real time')],
    },
    { name: 'Tape audio', support: [yes(), yes(), yes(), partial('Pitch bend is approximate')] },
    {
      name: 'Custom audio effects',
      support: [yes(), yes(), yes(), partial('ffmpeg filters, not your kernel')],
    },
  ],
  overlays: [
    everywhere('Text'),
    { name: 'Pictures', support: [yes(), yes(), partial('No file paths'), yes()] },
    everywhere('Animated GIF, WebP and APNG'),
    { name: 'Compose overlays', support: [yes(), partial('iOS, not native macOS'), yes(), yes()] },
  ],
  sources: [
    everywhere('MP4 and MOV'),
    { name: 'Matroska and WebM', support: [yes(), yes('Remuxed first'), yes(), yes()] },
    { name: 'MPEG transport stream', support: [yes(), yes('Remuxed first on iOS'), yes(), yes()] },
    {
      name: 'Video with alpha',
      support: [
        yes('VP8, VP9 and HEVC, 8-bit'),
        yes('ProRes 4444 and HEVC'),
        yes('VP9'),
        yes('ProRes 4444, HEVC, VP8 and VP9'),
      ],
    },
    everywhere('PNG, JPEG, WebP and GIF pictures'),
    {
      name: 'HEIC pictures',
      support: [partial('API 28+'), yes(), partial('Needs an HEVC decoder'), partial('Depends on the build')],
    },
    { name: 'AVIF pictures', support: [partial('API 31+'), yes(), yes(), partial('Depends on the build')] },
    {
      name: 'JPEG XL pictures',
      support: [no(), partial('Depends on the OS version'), partial('Chrome 155+'), partial('Needs libjxl')],
    },
    { name: 'File paths', support: [yes(), yes(), no('Use a URI or bytes'), yes()] },
    everywhere('In-memory bytes'),
  ],
  hdr: [
    {
      name: 'Tone map to SDR',
      support: [partial('API 29+'), partial(APPLE_GPU), partial('Not from HEVC Main 10'), yes()],
    },
    {
      name: 'Keep HDR in a re-encode',
      support: [
        partial('HEVC, API 29+'),
        yes('HEVC'),
        partial('VP9, not from HEVC Main 10'),
        partial('Needs a 10-bit HEVC encoder'),
      ],
    },
    everywhere('Keep HDR in a stream copy'),
    { name: 'Keep HDR under layers and transitions', support: [partial('HLG only'), yes(), yes(), yes()] },
    { name: 'HDR preview', support: [partial('On an HDR display'), no(), no(), no()] },
  ],
  video: [
    everywhere('H.264'),
    {
      name: 'HEVC',
      support: [
        partial('Depends on the device'),
        yes(),
        partial('Depends on the machine'),
        partial('libx265 or VideoToolbox'),
      ],
    },
    { name: 'VP9', support: [partial('Depends on the device'), no(), yes(), partial('Needs libvpx-vp9')] },
    {
      name: 'VP8',
      support: [partial('Depends on the device'), no(), partial('Depends on the browser'), partial('Needs libvpx')],
    },
    {
      name: 'AV1',
      support: [no(), no(), partial('Depends on the browser'), partial('Needs SVT-AV1 or libaom')],
    },
  ],
  audio: [
    { name: 'AAC', support: [yes(), yes(), partial('Depends on the browser'), yes()] },
    {
      name: 'Opus',
      support: [partial('API 29+'), yes(), partial('Depends on the browser'), partial('Needs libopus')],
    },
    { name: 'ALAC', support: [no(), yes(), no(), yes()] },
    { name: 'FLAC', support: [no(), yes(), no(), yes()] },
    { name: 'MP3', support: [no(), no(), no(), yes()] },
    { name: 'Vorbis', support: [no(), no(), no(), partial('Needs libvorbis')] },
  ],
  files: [
    everywhere('MP4 and MOV'),
    { name: 'WebM', support: [yes(), no(), yes(), yes()] },
    everywhere('Stream copy'),
    everywhere('PNG and JPEG stills'),
    { name: 'WebP stills', support: [yes(), no(), yes(), partial('Needs libwebp')] },
    { name: 'Write to a path', support: [yes(), yes(), partial('Starts a download'), yes()] },
    {
      name: 'Write to a URI',
      support: [yes(), partial('file:// only'), partial('Returns an object URL'), partial('file:// only')],
    },
  ],
  preview: [
    { name: 'Sound', support: [yes(), yes(), yes(), partial('When a sound device opens')] },
    everywhere('Frame stepping and readback'),
    everywhere('Shuttle'),
    everywhere('Fast seeks to a keyframe'),
    {
      name: 'Redraw a paused frame as settings change',
      support: [yes(), yes(), yes(), no('Rebuilds the preview')],
    },
    { name: 'Compose player and timeline', support: [yes(), partial('iOS, not native macOS'), yes(), yes()] },
  ],
} satisfies Record<string, readonly Feature[]>

export type Area = keyof typeof AREAS

export const differs = (feature: Feature): boolean =>
  new Set(feature.support.map((it) => it.level)).size > 1

export function tally(platform: number): Record<Level, number> {
  const counts: Record<Level, number> = { yes: 0, partial: 0, no: 0 }
  for (const feature of Object.values(AREAS).flat() as Feature[]) counts[feature.support[platform].level]++
  return counts
}
