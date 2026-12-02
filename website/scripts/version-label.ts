import { versionLabel } from '../src/lib/docsVersions.ts'

const tag = process.argv[2] ?? ''
const label = versionLabel(tag)
if (label === null) {
  console.error(`"${tag}" is not an X.Y.Z release, so it gets no version of the site.`)
  process.exit(1)
}
console.log(label)
