import { withBase } from './base.ts'
import { DEV } from './docsVersions.ts'

export { DEMO_HOST, SITE_URL } from './hosts.ts'

export const REPO_URL = 'https://github.com/jordond/filmstrip'

export const MAVEN_CENTRAL_URL = 'https://central.sonatype.com/namespace/dev.jordond.filmstrip'

export const DOCS_ENTRY = withBase('/start/installation/')

export const API_ENTRY = withBase('/api/')

export const FAVICON = withBase('/favicon.svg')

export const DOCS_VERSION = process.env.FILMSTRIP_DOCS_VERSION || DEV

export const isPreviewBuild = process.env.FILMSTRIP_SITE_ENV === 'preview'
