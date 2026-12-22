import { useEffect, useRef, useState } from 'react'
import {
  Binary, Bot, Database, KeyRound, Loader2, RefreshCw, RotateCcw, WifiOff,
} from 'lucide-react'
import MessageBubble from './MessageBubble'
import TypingIndicator from './TypingIndicator'
import InputBar from './InputBar'
import SuggestionChips from './SuggestionChips'
import PageHeader from './PageHeader'
import ViewModelsButton from './models/ViewModelsButton'
import { Notice, SecondaryButton } from './Notice'
import { ReindexAdminWarning, ReindexButton, ReindexOutcome } from './ReindexControl'
import { useChat } from '../hooks/useChat'
import { useReindex } from '../hooks/useReindex'
import { useStatus } from '../hooks/useStatus'
import { formatTimestamp } from '../utils/errors'
import {
  PROVIDER_NAMES_TEXT, apiKeyFix, describeProvider, missingApiKey, providerLabel,
} from '../constants/providers'
import { describeAiService } from '../utils/aiService'

/**
 * Health banner inside the chat. This is where AI-service/index/provider
 * failures surface: if the AI service is down or disabled, indexing
 * failed, the index is empty, a provider is missing its API key, or the
 * backend is down, the chat says so in plain English with the fix — and
 * a Reindex / Check again button — instead of silently giving bad
 * answers.
 */
function ChatHealthBanner({ reindex }) {
  const { phase, status, error, refresh } = useStatus()
  const aiNotice = describeAiService(status?.aiService)
  const notices = []

  if (phase === 'loading') {
    notices.push(
      <Notice key="loading" tone="neutral" icon={Loader2} title="Checking system status…">
        <p>Verifying the backend, knowledge index and AI providers.</p>
      </Notice>,
    )
  } else if (phase === 'unreachable' || !status) {
    notices.push(
      <Notice
        key="unreachable"
        tone="error"
        icon={WifiOff}
        title="Backend unreachable — AI Chat cannot work right now"
        actions={
          <SecondaryButton onClick={refresh}>
            <RefreshCw size={14} aria-hidden="true" /> Check again
          </SecondaryButton>
        }
      >
        <p>
          The APIScope backend did not answer the status check
          {error?.status ? ` (HTTP ${error.status})` : ''}:{' '}
          {error?.message ?? 'no response received.'} Make sure your Spring Boot app
          is running. This banner clears automatically once it is reachable again.
        </p>
      </Notice>,
    )
  } else if (aiNotice) {
    // Starting (embedded auto-start), unavailable, or disabled: copy
    // comes from the shared helper. The status poll refreshes this
    // block, so a starting banner clears on its own once ready.
    notices.push(
      <Notice
        key="ai-service-down"
        tone={aiNotice.tone}
        icon={aiNotice.kind === 'starting' ? Loader2 : WifiOff}
        title={aiNotice.title}
        actions={
          <>
            <SecondaryButton onClick={refresh}>
              <RefreshCw size={14} aria-hidden="true" /> Check again
            </SecondaryButton>
            {aiNotice.kind === 'unavailable' && (
              <ReindexButton reindex={reindex} />
            )}
          </>
        }
      >
        <p>
          {aiNotice.message} Chat, indexing and mock-data generation{' '}
          {aiNotice.kind === 'starting'
            ? 'will be available once it is ready. '
            : 'are unavailable until this is fixed. '}
          API Explorer, API Testing, Flow Tracer and graphs still work.
          {aiNotice.kind === 'unavailable' &&
            status.index?.lastError &&
            ` Last error: ${status.index.lastError}`}
        </p>
      </Notice>,
    )
  } else {
    const { llm, embedding, index, vectorStore, endpointsScanned } = status

    if (missingApiKey(llm)) {
      notices.push(
        <Notice
          key="chat-key"
          tone="error"
          icon={KeyRound}
          title={`${providerLabel(llm.provider)} API key missing — chat cannot answer`}
        >
          <p>
            {apiKeyFix(llm)} Until then AI Chat is disabled;
            API Explorer and Flow Tracer still work.
          </p>
        </Notice>,
      )
    } else if (llm.configured === false) {
      notices.push(
        <Notice
          key="chat-none"
          tone="error"
          icon={Bot}
          title="No chat provider configured — chat cannot answer"
        >
          <p>
            Configure a chat model ({PROVIDER_NAMES_TEXT}) in the LLM
            settings (gear icon) or the AI service configuration. API
            Explorer and Flow Tracer still work without one.
          </p>
        </Notice>,
      )
    }

    if (missingApiKey(embedding)) {
      notices.push(
        <Notice
          key="embedding-key"
          tone="error"
          icon={KeyRound}
          title={`Embeddings: ${providerLabel(embedding.provider)} API key missing — indexing cannot work`}
        >
          <p>
            {apiKeyFix(embedding)} Without embeddings, endpoints cannot be indexed, so
            chat answers will have no knowledge of your API.
          </p>
        </Notice>,
      )
    } else if (embedding.configured === false) {
      notices.push(
        <Notice
          key="embedding-none"
          tone="error"
          icon={Binary}
          title="No embedding provider configured — indexing cannot work"
        >
          <p>
            Endpoints are embedded into the knowledge index before the AI can answer
            from them, and no embedding provider is configured, so chat answers will
            have no API knowledge. Configure one in the LLM settings (gear
            icon) or the AI service configuration.
            {(llm.provider === 'groq' || embedding.provider === 'groq') &&
              ` Note: ${providerLabel('groq')} has no embeddings — pair ` +
                `${providerLabel('groq')} chat with ${providerLabel('ollama')}, ` +
                `${providerLabel('gemini')} or ${providerLabel('openai')} ` +
                'embeddings in the LLM settings.'}
          </p>
        </Notice>,
      )
    }

    const lastIndexed = formatTimestamp(index.lastIndexedAt)
    if (index.reindexInProgress || index.state === 'indexing') {
      notices.push(
        <Notice key="indexing" tone="info" icon={Loader2} title="Indexing your endpoints…">
          <p>
            Ingestion is running now. You can already ask — answers come from
            the previous index and may be incomplete until it finishes. This
            banner clears when indexing is done.
          </p>
        </Notice>,
      )
    } else if (index.state === 'failed') {
      notices.push(
        <Notice
          key="index-failed"
          tone="error"
          icon={Database}
          title="Knowledge index failed — ingestion did not work"
          actions={<ReindexButton reindex={reindex} />}
        >
          <p>
            {index.lastError
              ? `Indexing failed with: ${index.lastError} `
              : 'The last indexing run failed. '}
            Until indexing succeeds, AI answers come from the previous index
            if there is one (and are blocked with an explanation if there is
            not). Fix the cause
            (check the AI service, its embedding provider and logs), then
            reindex.
            {lastIndexed && ` Last successful index: ${lastIndexed}.`}
          </p>
        </Notice>,
      )
    } else if (index.state === 'empty') {
      notices.push(
        <Notice
          key="index-empty"
          tone="warning"
          icon={Database}
          title="Knowledge index is empty — nothing is indexed yet"
          actions={<ReindexButton reindex={reindex} />}
        >
          <p>
            Ingestion has not indexed any endpoints, so the AI has no knowledge of
            your API and chat is blocked until indexing succeeds.
            {embedding.configured === false || missingApiKey(embedding)
              ? ' Fix the embedding provider above first, then reindex.'
              : ' Run a reindex to embed the scanned endpoints.'}
            {!vectorStore.configured &&
              ' The AI service index also needs to be available before indexing can store anything.'}
          </p>
        </Notice>,
      )
    } else if (index.state === 'unavailable') {
      notices.push(
        <Notice
          key="index-unavailable"
          tone="error"
          icon={Database}
          title="Knowledge index unavailable"
          actions={<ReindexButton reindex={reindex} />}
        >
          <p>
            {'The AI service index could not be reached, so the AI has no ' +
              'endpoint knowledge to answer from. Check the AI service, ' +
              'then reindex.'}
            {index.lastError && ` Last error: ${index.lastError}`}
          </p>
        </Notice>,
      )
    } else if (index.state === 'ready' && endpointsScanned === 0) {
      notices.push(
        <Notice key="no-endpoints" tone="warning" icon={Database} title="No endpoints were scanned">
          <p>
            The scanner found no REST endpoints in this app, so there is nothing for
            the AI to answer about. Check that this is a Spring Boot app with{' '}
            <code className="rounded bg-ink-950 px-1.5 py-0.5 font-mono text-xs text-amber-200">
              @RestController
            </code>{' '}
            classes, then restart it.
          </p>
        </Notice>,
      )
    }
  }

  const showAdminWarning =
    phase === 'ready' &&
    status != null &&
    (status.protection != null
      ? status.protection.allowRemoteAdmin &&
        !status.protection.adminTokenConfigured
      : !status.adminTokenRequired)
  if (notices.length === 0 && reindex.phase === 'idle' && !showAdminWarning) return null

  return (
    <div className="mx-auto flex w-full max-w-3xl flex-col gap-3 px-4 pt-4 sm:px-6">
      {notices}
      <ReindexAdminWarning />
      <ReindexOutcome reindex={reindex} />
    </div>
  )
}

function chatDisabledReason(phase, status) {
  if (phase === 'unreachable') {
    return 'Backend unreachable — chat is unavailable until your app is reachable again.'
  }
  if (phase !== 'ready' || !status) return null
  const aiNotice = describeAiService(status.aiService)
  if (aiNotice) {
    return aiNotice.kind === 'starting'
      ? `${aiNotice.summary} Chat will be available once it is ready.`
      : `${aiNotice.summary} Chat is unavailable until this is fixed.`
  }
  if (missingApiKey(status.llm)) {
    return `${providerLabel(status.llm.provider)} API key missing — chat is unavailable until a key is set in the LLM settings or the AI service.`
  }
  if (status.llm.configured === false) {
    return 'No chat provider configured — chat is unavailable until one is set up.'
  }
  return null
}

function heroText(phase, status) {
  if (phase === 'unreachable') {
    return 'The backend cannot be reached right now, so chat is unavailable. ' +
      'Once your app is running again, you can ask about its endpoints here.'
  }
  if (phase !== 'ready' || !status) {
    return 'Ask questions about the REST API of this app — explanations, ' +
      'parameters, and code samples.'
  }
  const { llm, index, endpointsScanned } = status
  const aiNotice = describeAiService(status.aiService)
  if (aiNotice?.kind === 'starting') {
    return 'AI service is starting automatically… Once it is ready, you ' +
      'can ask questions about your API endpoints here.'
  }
  if (aiNotice) {
    return `${aiNotice.summary} See the message above — chat will work ` +
      'once the AI service is available.'
  }
  if (missingApiKey(llm) || llm.configured === false) {
    return 'Configure a chat provider (see the message above) and this page will ' +
      'answer questions about your API endpoints.'
  }
  if (index.reindexInProgress || index.state === 'indexing') {
    return 'Your endpoints are being indexed right now. You can already ask, but ' +
      'answers may be incomplete until indexing finishes.'
  }
  if (index.state === 'ready') {
    const scanned = endpointsScanned == null ? 'your' : endpointsScanned
    const docs = index.indexedDocuments
    return (
      `APIScope scanned ${scanned} endpoint${endpointsScanned === 1 ? '' : 's'}` +
      (docs == null ? '' : ` and indexed ${docs} document${docs === 1 ? '' : 's'}`) +
      '. Ask me to explain an endpoint, its parameters, or to generate a code sample.'
    )
  }
  return 'The knowledge index is not ready yet (see the message above), so answers ' +
    'may be missing or wrong until indexing succeeds.'
}

export default function AiChat({ pendingQuestion, onPendingConsumed, onNewChat, onSourceSelect, onSourceTest }) {
  const { messages, loading, sendMessage, retryMessage, stopGenerating } = useChat()
  const reindex = useReindex()
  const { phase, status } = useStatus()
  const scrollRef = useRef(null)
  const stickToBottomRef = useRef(true)
  const consumedNonceRef = useRef(null)
  const [queuedNotice, setQueuedNotice] = useState(null)

  const lastMessage = messages[messages.length - 1]
  const waitingForFirstToken =
    loading && lastMessage?.role === 'assistant' && !lastMessage.content && !lastMessage.error
  const disabledReason = chatDisabledReason(phase, status)

  useEffect(() => {
    if (!pendingQuestion || consumedNonceRef.current === pendingQuestion.nonce) return
    if (loading || disabledReason) {
      // Queue it visibly instead of corrupting the running stream or
      // sending into a disabled chat; it sends when chat is free.
      setQueuedNotice(
        loading
          ? `Queued: “${pendingQuestion.text}” — it will be asked when the current answer finishes.`
          : `Queued: “${pendingQuestion.text}” — chat is unavailable right now (${disabledReason}) It will be asked once chat works again, or ask it yourself later.`,
      )
      return
    }
    consumedNonceRef.current = pendingQuestion.nonce
    setQueuedNotice(null)
    if (sendMessage(pendingQuestion.text)) onPendingConsumed()
  }, [pendingQuestion, sendMessage, onPendingConsumed, loading, disabledReason])

  useEffect(() => {
    const element = scrollRef.current
    if (element && stickToBottomRef.current) {
      element.scrollTop = element.scrollHeight
    }
  }, [messages, loading])

  const handleScroll = () => {
    const element = scrollRef.current
    if (!element) return
    stickToBottomRef.current =
      element.scrollHeight - element.scrollTop - element.clientHeight < 120
  }

  const providerSummary =
    phase === 'ready' && status ? describeProvider(status.llm) : null

  return (
    <div className="flex min-h-0 flex-1 flex-col bg-ink-900">
      <PageHeader
        icon={Bot}
        title="AI Chat"
        description={
          messages.length === 0
            ? 'Ask questions about your API in plain English'
            : `${messages.length} message${messages.length === 1 ? '' : 's'} in this conversation`
        }
        actions={
          <>
            {providerSummary && (
              <span className="hidden rounded-full border border-line bg-ink-800 px-3 py-1.5 text-xs font-medium text-slate-300 sm:inline-flex">
                Chat: {providerSummary}
              </span>
            )}
            {phase === 'ready' && status && <ViewModelsButton status={status} />}
            {messages.length > 0 && (
              <SecondaryButton onClick={onNewChat}>
                <RotateCcw size={14} aria-hidden="true" /> New Chat
              </SecondaryButton>
            )}
          </>
        }
      />

      <div
        ref={scrollRef}
        onScroll={handleScroll}
        className="scrollbar-thin min-h-0 flex-1 overflow-y-auto"
      >
        <ChatHealthBanner reindex={reindex} />
        {queuedNotice && (
          <div className="mx-auto w-full max-w-3xl px-4 pt-4 sm:px-6">
            <Notice tone="info" title="Question queued">
              <p>{queuedNotice}</p>
            </Notice>
          </div>
        )}
        {messages.length === 0 ? (
          <SuggestionChips
            onSelect={sendMessage}
            heroText={heroText(phase, status)}
            disabledReason={disabledReason}
          />
        ) : (
          <div className="mx-auto flex w-full max-w-3xl flex-col gap-6 px-4 py-6 sm:px-6">
            {messages.map((msg) => (
              <MessageBubble
                key={msg.id}
                msg={msg}
                onRetry={retryMessage}
                retryDisabled={loading || Boolean(disabledReason)}
                onSourceSelect={onSourceSelect}
                onSourceTest={onSourceTest}
              />
            ))}
            {waitingForFirstToken && <TypingIndicator />}
          </div>
        )}
      </div>

      <InputBar
        onSend={sendMessage}
        loading={loading}
        onStop={stopGenerating}
        disabledReason={disabledReason}
      />
    </div>
  )
}
