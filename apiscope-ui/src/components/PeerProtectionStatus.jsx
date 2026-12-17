import { Network, ShieldAlert, ShieldCheck } from 'lucide-react'
import StatusItem from './StatusItem'
import { formatTimestamp } from '../utils/errors'

/**
 * Peer aggregation + mutating-endpoint protection items for the status
 * strip. Peer URLs and tokens are never part of the status payload; only
 * labels, states and counts are shown.
 */
export default function PeerProtectionStatus({ status }) {
  const peers = status.peers
  const protection = status.protection
  const items = []

  if (peers?.configured) {
    const reachable = peers.peers.filter((peer) => peer.state === 'reachable').length
    const stale = peers.peers.filter((peer) => peer.state === 'stale').length
    const unreachable = peers.peers.filter(
      (peer) => peer.state === 'unreachable',
    ).length
    const pending = peers.peers.filter((peer) => peer.state === 'pending').length
    const parts = [`${reachable}/${peers.peers.length} reachable`]
    if (stale) parts.push(`${stale} stale`)
    if (unreachable) parts.push(`${unreachable} unreachable`)
    if (pending) parts.push(`${pending} checking`)
    if (peers.totalEndpoints != null) {
      parts.push(`${peers.totalEndpoints} peer endpoints`)
    }
    const title = peers.peers
      .map((peer) => {
        const fetched = formatTimestamp(peer.lastFetchedAt)
        return `${peer.label}: ${peer.state}, ${peer.endpointCount} endpoints${
          fetched ? `, last fetched ${fetched}` : ''
        }`
      })
      .join('\n')
    items.push(
      <StatusItem
        key="peers"
        icon={Network}
        label="Peer services"
        value={parts.join(' · ')}
        tone={unreachable ? 'bad' : stale || pending ? 'warn' : 'ok'}
        title={title}
      />,
    )
  }

  if (protection) {
    const unprotected =
      protection.allowRemoteAdmin && !protection.adminTokenConfigured
    items.push(
      <StatusItem
        key="protection"
        icon={unprotected ? ShieldAlert : ShieldCheck}
        label="Protection"
        value={
          unprotected
            ? 'Remote admin allowed'
            : protection.mutatingEndpointsProtected
              ? 'Mutating endpoints protected'
              : 'Check configuration'
        }
        tone={unprotected || !protection.mutatingEndpointsProtected ? 'warn' : 'ok'}
        title={
          unprotected
            ? 'apiscope.security.allow-remote-admin is on and no admin token is set: ' +
              'remote callers can trigger reindex and mock-data generation.'
            : 'Reindex, mock-data and execute endpoints require a loopback caller, ' +
              'the admin token, or a logged-in user.'
        }
      />,
    )
  }

  return <>{items}</>
}
