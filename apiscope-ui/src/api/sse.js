/**
 * Minimal, spec-faithful Server-Sent Events parser for fetch() streams.
 *
 * Why not split each chunk on '\n'? Network chunks do not align with SSE
 * lines: a line can be split across two chunks, and trimming data lines
 * destroys the leading/trailing spaces inside chat tokens (" hello" is a
 * different token from "hello"). This parser therefore:
 *   - buffers partial lines across chunks until the newline arrives,
 *   - strips at most ONE leading space after "data:" (per the SSE spec),
 *   - joins multiple data: lines of one event with '\n',
 *   - dispatches an event only on the blank line that ends it,
 *   - ignores comment lines (starting with ':') and unknown fields.
 *
 * Usage:
 *   const parser = createSseParser((eventName, data) => { ... })
 *   parser.push(decodedChunk)   // for every chunk read
 *   parser.flush()              // once, when the stream ends
 */
export function createSseParser(onEvent) {
  let buffer = ''
  let eventName = 'message'
  let dataLines = []

  function dispatch() {
    if (dataLines.length > 0) {
      onEvent(eventName, dataLines.join('\n'))
    }
    eventName = 'message'
    dataLines = []
  }

  function handleLine(line) {
    if (line === '') {
      dispatch()
      return
    }
    if (line.startsWith(':')) return // comment / heartbeat

    const colon = line.indexOf(':')
    const field = colon === -1 ? line : line.slice(0, colon)
    let value = colon === -1 ? '' : line.slice(colon + 1)
    if (value.startsWith(' ')) value = value.slice(1) // at most one space

    if (field === 'event') {
      eventName = value
    } else if (field === 'data') {
      dataLines.push(value)
    }
    // 'id' and 'retry' fields are not needed by this UI.
  }

  return {
    push(chunk) {
      buffer += chunk
      let newlineIndex
      while ((newlineIndex = buffer.indexOf('\n')) !== -1) {
        let line = buffer.slice(0, newlineIndex)
        buffer = buffer.slice(newlineIndex + 1)
        if (line.endsWith('\r')) line = line.slice(0, -1)
        handleLine(line)
      }
    },
    flush() {
      if (buffer) {
        const line = buffer.endsWith('\r') ? buffer.slice(0, -1) : buffer
        buffer = ''
        handleLine(line)
      }
      dispatch()
    },
  }
}
