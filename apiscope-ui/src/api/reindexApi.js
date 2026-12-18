import { REINDEX_URL } from '../constants/apiUrls'
import { extractServerMessage } from '../utils/errors'
import { ADMIN_TOKEN_HEADER, LIMITS } from '../constants/config'

/**
 * POST /apiscope/api/admin/reindex — syncs every scanned endpoint to
 * the AI service and asks it to re-index, so AI Chat answers from
 * fresh data. Indexing itself is asynchronous in the AI service.
 *
 * Never throws for an expected outcome; returns one of:
 *   { outcome: 'done' }             200 — AI service accepted the reindex
 *   { outcome: 'already-running' }  409 — a reindex is already in progress
 *   { outcome: 'forbidden', serverMessage } 403 — caller not loopback,
 *                                    no valid admin token, not logged in
 *   { outcome: 'failed', status, serverMessage }
 *   { outcome: 'unreachable' }      network error, no response at all
 *   { outcome: 'timeout' }          no answer within the generous limit
 *                                    (the reindex may still be running)
 *
 * @param {string} [adminToken] sent as the admin-token header when present
 */
export async function requestReindex(adminToken) {
  let response
  try {
    response = await fetch(REINDEX_URL, {
      method: 'POST',
      headers: adminToken ? { [ADMIN_TOKEN_HEADER]: adminToken } : {},
      signal: AbortSignal.timeout(LIMITS.reindexTimeoutMs),
    })
  } catch (err) {
    return { outcome: err?.name === 'TimeoutError' ? 'timeout' : 'unreachable' }
  }

  if (response.ok) return { outcome: 'done' }
  if (response.status === 409) return { outcome: 'already-running' }

  let serverMessage = null
  try {
    serverMessage = extractServerMessage(await response.text())
  } catch {
    // Body unreadable — the status code alone will have to do.
  }
  if (response.status === 401 || response.status === 403) {
    return { outcome: 'forbidden', status: response.status, serverMessage }
  }
  return { outcome: 'failed', status: response.status, serverMessage }
}
