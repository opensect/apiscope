import { useEffect, useRef, useState } from 'react'
import { FlaskConical, Loader2, MousePointerClick, Send, WifiOff } from 'lucide-react'
import PageHeader from './PageHeader'
import BearerTokenRow from './BearerTokenRow'
import { Notice, PrimaryButton, StatePanel } from './Notice'
import EndpointPicker from './testing/EndpointPicker'
import AdminTokenPrompt from './AdminTokenPrompt'
import RequestForm from './testing/RequestForm'
import MockDataButton from './testing/MockDataButton'
import ResponseViewer from './testing/ResponseViewer'
import RequestHistory from './testing/RequestHistory'
import { useEndpoints } from '../hooks/useEndpoints'
import { useApiTester } from '../hooks/useApiTester'
import { useStatus } from '../hooks/useStatus'
import { useTokens } from '../hooks/useTokens'
import { CONFIG_PROPERTIES } from '../constants/config'
import { endpointService, isLocalEndpoint } from '../utils/serviceName'
import { missingRequired } from '../utils/pathParams'
import { endpointKey } from '../utils/endpointKey'
import {
  PROVIDER_NAMES_TEXT, apiKeyFix, missingApiKey,
} from '../constants/providers'

/**
 * API Testing: pick a scanned endpoint, fill its inputs (by hand or with
 * LLM-generated mock data), then explicitly Send and read the response.
 * Generating mock data never sends; sending is always a deliberate click
 * and is a real request against the host app.
 */
export default function ApiTester({ prefill }) {
  const endpointsState = useEndpoints()
  const tester = useApiTester()
  const { phase, status, refresh: refreshStatus } = useStatus()
  const { bearerToken: token, setBearerToken: handleTokenChange } = useTokens()
  const [prefillMissing, setPrefillMissing] = useState(null)
  const consumedPrefillRef = useRef(null)

  // Arriving from a chat source chip: select that endpoint (never sends,
  // never generates mock data — the user does both explicitly).
  useEffect(() => {
    if (!prefill || consumedPrefillRef.current === prefill.nonce) return
    // Wait for endpoints AND status: matching a source to its service
    // needs the local service name, and consuming the nonce early used
    // to lose the prefill entirely.
    if (endpointsState.loading || endpointsState.error || phase === 'loading') return
    const localName = status?.localServiceName ?? status?.tracing?.serviceName
    const candidates = endpointsState.endpoints.filter(
      (endpoint) =>
        endpoint.httpMethod === prefill.method &&
        endpoint.path === prefill.path &&
        (prefill.serviceName == null ||
          endpointService(endpoint, localName) === prefill.serviceName),
    )
    // No service named: prefer this app's own endpoint over a peer's.
    const match =
      candidates.find((endpoint) => isLocalEndpoint(endpoint, localName)) ??
      candidates[0]
    consumedPrefillRef.current = prefill.nonce
    if (match) {
      setPrefillMissing(null)
      tester.selectEndpoint(match)
    } else {
      setPrefillMissing(prefill)
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [prefill, endpointsState.loading, endpointsState.error, endpointsState.endpoints, phase, status])

  const backendDown = phase === 'unreachable'
  const localServiceName = status?.localServiceName ?? status?.tracing?.serviceName
  const peerEndpoint =
    tester.endpoint != null && !isLocalEndpoint(tester.endpoint, localServiceName)
  const sending = tester.execution.phase === 'running'
  const busy = tester.busy
  const selectedStale =
    tester.endpoint != null &&
    !endpointsState.loading &&
    endpointsState.endpoints.length > 0 &&
    !endpointsState.endpoints.some(
      (endpoint) => endpointKey(endpoint) === endpointKey(tester.endpoint),
    )
  const missing = tester.endpoint
    ? missingRequired({
        path: tester.endpoint.path,
        pathParams: tester.pathParams,
        requiredQueryParams: tester.endpoint.requiredQueryParams,
        queryParams: tester.queryParams,
        requiredHeaders: (tester.endpoint.headerParams ?? [])
          .filter((param) => param.required)
          .map((param) => param.name),
        headerValues: Object.fromEntries(
          tester.headerRows
            .filter((row) => row.name.trim())
            .map((row) => [row.name.trim(), row.value]),
        ),
        requiredCookies: (tester.endpoint.cookieParams ?? [])
          .filter((param) => param.required)
          .map((param) => param.name),
        cookieParams: tester.cookieParams,
      })
    : []
  const mockDisabledReason = backendDown
    ? 'Backend unreachable — mock data is unavailable until your app is reachable again.'
    : !tester.endpoint
      ? 'Choose an endpoint first, then generate mock data for its inputs.'
      : selectedStale
        ? 'This endpoint is no longer in the scanned list — refresh and pick it again.'
        : busy
          ? 'Wait for the current request to finish.'
          : null
  // Mock data is LLM-only: warn up front when no LLM can answer, naming
  // what is missing and how to configure it. Fields stay editable by hand.
  const mockHint =
    phase === 'ready' && status?.aiService && !status.aiService.enabled
      ? 'AI features are turned off in this app, so mock data cannot be ' +
        'generated. You can still type every value yourself.'
      : phase === 'ready' && status?.aiService && !status.aiService.reachable
        ? 'The APIScope AI service is not reachable, so mock data cannot ' +
          'be generated right now. You can still type every value yourself.'
        : phase === 'ready' &&
            status &&
            (missingApiKey(status.llm) || status.llm.configured === false)
          ? `Mock data is generated by the AI service only, so Generate will ` +
            `fill nothing until a model is configured. ${missingApiKey(status.llm)
              ? apiKeyFix(status.llm)
              : `Configure one of ${PROVIDER_NAMES_TEXT} in the LLM settings ` +
                '(gear icon) or the AI service.'} ` +
            'You can still type every value yourself.'
          : undefined

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-ink-900">
      <PageHeader
        icon={FlaskConical}
        title="API Testing"
        description="Test an endpoint with real inputs — fill them yourself or generate mock data with the LLM"
      />

      <div className="scrollbar-thin min-h-0 flex-1 overflow-y-auto px-4 py-5 sm:px-6">
        <div className="mx-auto flex w-full max-w-6xl flex-col gap-5 pb-10">
          {prefillMissing && (
            <Notice
              tone="warning"
              icon={MousePointerClick}
              title="That endpoint is not in the scanned list"
              onDismiss={() => setPrefillMissing(null)}
            >
              <p>
                <code className="font-mono">
                  {prefillMissing.method} {prefillMissing.path}
                </code>{' '}
                was cited in the chat answer but is not among the scanned
                endpoints — it may have been removed, or the scan is stale.
                Refresh the list or pick an endpoint manually below.
              </p>
            </Notice>
          )}

          {backendDown && (
            <Notice
              tone="error"
              icon={WifiOff}
              title="Backend unreachable — API testing cannot work right now"
            >
              <p>
                The APIScope backend did not answer the status check, so mock
                data cannot be generated and test requests cannot be sent.
                Make sure your Spring Boot app is running — this clears
                automatically once it is reachable again.
              </p>
            </Notice>
          )}

          {tester.needsAdminToken && (
            <AdminTokenPrompt
              title={
                tester.needsAdminToken.action === 'mock'
                  ? 'An admin token is required to generate mock data'
                  : 'An admin token is required to send test requests'
              }
              actionLabel={
                tester.needsAdminToken.action === 'mock'
                  ? 'generate mock data'
                  : 'send the request'
              }
              rejected={tester.needsAdminToken.rejected}
              onSubmit={tester.submitAdminToken}
              onDismiss={tester.dismissAdminToken}
            />
          )}

          {selectedStale && (
            <Notice tone="warning" title="This endpoint is no longer in the scanned list">
              <p>
                It may have been removed, or the scan changed. Sending and
                mock generation are disabled — refresh the endpoint list
                and pick the endpoint again.
              </p>
            </Notice>
          )}

          <div className="grid items-start gap-5 lg:grid-cols-[22rem_minmax(0,1fr)]">
            <div className="flex flex-col gap-5">
              <EndpointPicker
                {...endpointsState}
                reload={() => {
                  endpointsState.reload()
                  refreshStatus()
                }}
                selected={tester.endpoint}
                onSelect={tester.selectEndpoint}
                disabled={busy}
              />
              <RequestHistory
                history={tester.history}
                onRestore={tester.restoreHistory}
                onClear={tester.clearHistory}
                disabled={busy}
              />
            </div>

            <section
              aria-label="Test request"
              className="overflow-hidden rounded-xl border border-line bg-ink-850"
            >
              <div className="border-b border-line bg-ink-900 px-4 py-3">
                <h2 className="text-sm font-semibold text-white">
                  2. Fill the inputs, then send
                </h2>
                <p className="mt-0.5 text-xs text-slate-400">
                  Sending is a real request to your app — POST/PUT/PATCH/DELETE
                  can create, change or delete data.
                </p>
              </div>

              <div className="flex flex-col gap-5 p-4">
                <BearerTokenRow token={token} onTokenChange={handleTokenChange} />

                {!tester.endpoint ? (
                  <StatePanel icon={MousePointerClick} title="Choose an endpoint to test">
                    <p>
                      Pick any scanned endpoint on the left. Its path
                      parameters, query parameters, headers and request body
                      will appear here, ready to fill in — or let the LLM
                      generate realistic mock values for them.
                    </p>
                  </StatePanel>
                ) : (
                  <>
                    <RequestForm
                      endpoint={tester.endpoint}
                      pathParams={tester.pathParams}
                      setPathParam={tester.setPathParam}
                      queryParams={tester.queryParams}
                      setQueryParam={tester.setQueryParam}
                      cookieParams={tester.cookieParams}
                      setCookieParam={tester.setCookieParam}
                      headerRows={tester.headerRows}
                      updateHeaderRow={tester.updateHeaderRow}
                      addHeaderRow={tester.addHeaderRow}
                      removeHeaderRow={tester.removeHeaderRow}
                      body={tester.body}
                      setBody={tester.setBody}
                      disabled={busy}
                    />

                    <div className="border-t border-line pt-4">
                      <MockDataButton
                        mock={tester.mock}
                        onGenerate={tester.generateMock}
                        disabledReason={mockDisabledReason}
                        hint={mockHint}
                      />
                    </div>

                    <div className="flex flex-wrap items-center gap-3 border-t border-line pt-4">
                      <PrimaryButton
                        onClick={() => tester.send(token)}
                        disabled={sending || busy || backendDown || peerEndpoint || selectedStale || missing.length > 0}
                      >
                        {sending ? (
                          <>
                            <Loader2 size={15} className="animate-spin" aria-hidden="true" />
                            Sending…
                          </>
                        ) : (
                          <>
                            <Send size={15} aria-hidden="true" />
                            Send request
                          </>
                        )}
                      </PrimaryButton>
                      <p className="text-sm text-slate-400">
                        {missing.length > 0
                          ? `Fill in ${missing.join(', ')} before sending — required inputs are never sent blank or as placeholder names.`
                          : backendDown
                          ? 'Backend unreachable — sending is disabled until your app is reachable again.'
                          : peerEndpoint
                            ? `This endpoint belongs to ${endpointService(tester.endpoint, localServiceName)}. ` +
                              'Mock data works here, but Send is disabled because execution ' +
                              'would call this app, not the peer service.'
                            : `Sends ${tester.endpoint.httpMethod} ${tester.endpoint.path} to your app now.`}
                      </p>
                    </div>

                    <ResponseViewer
                      execution={tester.execution}
                      onRetry={() => tester.send(token)}
                      retryDisabled={sending || busy || backendDown || peerEndpoint || selectedStale || missing.length > 0}
                    />
                  </>
                )}
              </div>
            </section>
          </div>
        </div>
      </div>
    </div>
  )
}
