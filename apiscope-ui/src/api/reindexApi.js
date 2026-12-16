import { REINDEX_URL } from '../constants/apiUrls'
import { extractServerMessage } from '../utils/errors'
import { ADMIN_TOKEN_HEADER } from '../constants/config'

/**
 * POST /apiscope/api/admin/reindex — re-embeds every scanned endpoint into
 * the vector store so AI Chat answers from fresh data.
 *
 * Never throws for an expected outcome; returns one of:
 *   { outcome: 'done' }             200 — reindex finished
 *   { outcome: 'already-running' }  409 — a reindex is already in progress
 *   { outcome: 'unauthorized' }     401 — admin token missing or wrong
 *   { outcome: 'failed', status, serverMessage }
 *   { outcome: 'unreachable' }      network error, no response at all
 *
 * @param {string} [adminToken] sent as the admin-token header when present
 */
export async function requestReindex(adminToken) {
  let response
  try {
    response = await fetch(REINDEX_URL, {
      method: 'POST',
      headers: adminToken ? { [ADMIN_TOKEN_HEADER]: adminToken } : {},
    })
  } catch {
    return { outcome: 'unreachable' }
  }

  if (response.ok) return { outcome: 'done' }
  if (response.status === 409) return { outcome: 'already-running' }
  if (response.status === 401) return { outcome: 'unauthorized' }

  let serverMessage = null
  try {
    serverMessage = extractServerMessage(await response.text())
  } catch {
    // Body unreadable — the status code alone will have to do.
  }
  return { outcome: 'failed', status: response.status, serverMessage }
}
