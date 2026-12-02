import { releaseTags, siteVersions } from '../src/lib/docsVersions.ts'
import { storedName } from './assembleVersions.ts'

const manifest = siteVersions(process.argv.slice(2))
for (const [version, tag] of Object.entries(releaseTags(manifest))) console.log(`${tag} ${storedName(manifest, version)}`)
