// Resolve the App Store profile for the identity already imported into the
// signing keychain. Never create or replace a distribution certificate.
import { sign, X509Certificate } from 'node:crypto'
import { writeFileSync } from 'node:fs'

const [bundle, identity, output] = process.argv.slice(2)
const { ASC_KEY_ID, ASC_ISSUER_ID, ASC_PRIVATE_KEY } = process.env
if (bundle !== 'com.sidpatchy.sparrow.player' || !/^[A-F0-9]{40}$/i.test(identity) || !output)
  throw new Error('Expected the Sparrow bundle, signing identity and destination profile path.')

const iat = Math.floor(Date.now() / 1000) - 10
const claims = [
  { alg: 'ES256', kid: ASC_KEY_ID, typ: 'JWT' },
  { iss: ASC_ISSUER_ID, iat, exp: iat + 300, aud: 'appstoreconnect-v1' },
].map(value => Buffer.from(JSON.stringify(value)).toString('base64url')).join('.')
const signature = sign('sha256', Buffer.from(claims), {
  key: ASC_PRIVATE_KEY, dsaEncoding: 'ieee-p1363',
}).toString('base64url')

async function apple(path, query = {}, data) {
  const response = await fetch(`https://api.appstoreconnect.apple.com/v1/${path}?${new URLSearchParams(query)}`, {
    method: data ? 'POST' : 'GET',
    redirect: 'error',
    signal: AbortSignal.timeout(30000),
    headers: { Authorization: `Bearer ${claims}.${signature}`, 'Content-Type': 'application/json' },
    body: data && JSON.stringify({ data }),
  })
  if (!response.ok) {
    const result = await response.json().catch(() => ({}))
    const error = result.errors?.[0]
    throw new Error(`Apple ${path}: ${response.status} ${error?.code ?? ''} ${error?.title ?? ''}`)
  }
  return (await response.json()).data
}

const bundles = await apple('bundleIds', { 'filter[identifier]': bundle })
const app = bundles.find(b => b.attributes.identifier === bundle && b.attributes.platform === 'UNIVERSAL')
if (!app) throw new Error(`Missing universal Apple identifier for ${bundle}.`)
const certs = await apple('certificates', { 'filter[certificateType]': 'DISTRIBUTION', limit: 200 })
const certificate = certs.find(c => {
  const cert = new X509Certificate(Buffer.from(c.attributes.certificateContent, 'base64'))
  return cert.fingerprint.replaceAll(':', '') === identity.toUpperCase()
})
if (!certificate) throw new Error('Imported Apple Distribution identity is unavailable for provisioning.')

const profiles = await apple(`bundleIds/${app.id}/profiles`, { limit: 200 })
let profile
for (const { id, attributes } of profiles) {
  if (attributes.profileType !== 'TVOS_APP_STORE' || attributes.profileState !== 'ACTIVE' ||
      Date.parse(attributes.expirationDate) <= Date.now()) continue
  const attached = await apple(`profiles/${id}/certificates`)
  if (attached.some(c => c.id === certificate.id)) {
    profile = await apple(`profiles/${id}`)
    break
  }
}
if (!profile) {
  console.log('Requesting a tvOS App Store profile for the existing Sparrow distribution certificate.')
  profile = await apple('profiles', {}, {
    type: 'profiles',
    attributes: { name: 'Sparrow tvOS App Store', profileType: 'TVOS_APP_STORE' },
    relationships: {
      bundleId: { data: { type: 'bundleIds', id: app.id } },
      certificates: { data: [{ type: 'certificates', id: certificate.id }] },
    },
  })
}
if (profile.attributes.profileType !== 'TVOS_APP_STORE' || profile.attributes.profileState !== 'ACTIVE')
  throw new Error('Apple did not return an active tvOS App Store profile.')
writeFileSync(output, Buffer.from(profile.attributes.profileContent, 'base64'), { mode: 0o600 })
