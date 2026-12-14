/** Pure mapping from durable Session events to the wire Message vocabulary. */

const TEXT_LIMIT_PLACEHOLDER = '…[已截断]'

function blockText(block) {
  if (!block || typeof block !== 'object') return ''
  switch (block.type) {
    case 'text':
      return typeof block.text === 'string' ? block.text : ''
    case 'image':
      // Rendered as a real thumbnail from `images`; do not duplicate a text placeholder.
      return ''
    case 'file':
      return '[文件]'
    default:
      return ''
  }
}

function blocksText(content) {
  if (!Array.isArray(content)) return ''
  return content.map(blockText).filter(Boolean).join('\n')
}

function reasoningText(content) {
  if (!Array.isArray(content)) return ''
  return content
    .filter(block => block && block.type === 'reasoning' && typeof block.text === 'string')
    .map(block => block.text)
    .join('\n')
}

function images(content) {
  if (!Array.isArray(content)) return []
  return content
    .filter(block => block && block.type === 'image' && block.attachment)
    .map(block => ({
      id: String(block.attachment.attachmentId ?? ''),
      mediaType: String(block.attachment.mediaType ?? 'image/png'),
      bytes: Number(block.attachment.bytes ?? 0) || 0,
      width: Number(block.attachment.width ?? 0) || 0,
      height: Number(block.attachment.height ?? 0) || 0,
      name: typeof block.attachment.name === 'string' ? block.attachment.name : '',
    }))
    .filter(image => image.id)
}

function toolCalls(content) {
  if (!Array.isArray(content)) return []
  return content
    .filter(block => block && block.type === 'tool-call')
    .map(block => ({
      id: String(block.id ?? ''),
      name: String(block.name ?? ''),
      title: '',
      arguments: typeof block.arguments === 'string' ? block.arguments : JSON.stringify(block.arguments ?? ''),
    }))
}

/**
 * Bound one text field so a huge tool output cannot flood a phone connection.
 * @param text - raw text.
 * @param limit - maximum retained characters.
 * @returns bounded text.
 */
export function boundText(text, limit) {
  if (typeof text !== 'string') return ''
  if (text.length <= limit) return text
  return text.slice(0, limit) + '\n' + TEXT_LIMIT_PLACEHOLDER
}

/**
 * Convert one durable Session event into a wire message.
 * @param event - Session event envelope ({ type, seq, time, data }).
 * @param limit - per-message text bound.
 * @returns wire message, or null for events the phone does not display.
 */
export function messageFromEvent(event, limit = 8000) {
  if (!event || typeof event !== 'object') return null
  const seq = Number(event.seq ?? 0)
  const time = Number(event.time ?? 0)
  const data = event.data && typeof event.data === 'object' ? event.data : {}
  const turn = Number(data.turn ?? 0) || 0
  switch (event.type) {
    case 'user/message': {
      const source = data.source && typeof data.source === 'object' ? data.source : {}
      return {
        id: String(data.id ?? ('user:' + seq)),
        seq,
        role: 'user',
        text: boundText(blocksText(data.content), limit),
        reasoning: '',
        time,
        turn,
        synthetic: source.kind !== 'user',
        toolCalls: [],
        toolCallId: null,
        toolName: null,
        toolTitle: '',
        images: images(data.content),
        isError: false,
        interrupted: false,
      }
    }
    case 'assistant/message': {
      const message = data.message && typeof data.message === 'object' ? data.message : {}
      const text = boundText(blocksText(message.content), limit)
      const calls = toolCalls(message.content)
      if (!text && calls.length === 0) return null
      return {
        id: String(message.id ?? ('assistant:' + seq)),
        seq,
        role: 'assistant',
        text,
        reasoning: boundText(reasoningText(message.content), limit),
        time,
        turn,
        synthetic: false,
        toolCalls: calls,
        toolCallId: null,
        toolName: null,
        toolTitle: '',
        images: images(message.content),
        isError: false,
        interrupted: data.interrupted === true,
      }
    }
    case 'tool/result': {
      const message = data.message && typeof data.message === 'object' ? data.message : {}
      const text = boundText(blocksText(message.content), limit)
      return {
        id: String(message.id ?? ('tool:' + seq)),
        seq,
        role: 'tool',
        text,
        reasoning: '',
        time,
        turn,
        synthetic: false,
        toolCalls: [],
        toolCallId: String(message.toolCallId ?? ''),
        toolName: null,
        toolTitle: '',
        images: images(message.content),
        isError: message.isError === true,
        interrupted: false,
      }
    }
    case 'turn/end': {
      const reason = data.reason && typeof data.reason === 'object' ? data.reason : {}
      if (reason.kind !== 'error') return null
      const failure = reason.error && typeof reason.error === 'object' ? reason.error : {}
      const detail = String(failure.message ?? '未知错误')
      const code = failure.code ? ' (' + String(failure.code) + ')' : ''
      return {
        id: 'turn-end:' + seq,
        seq,
        role: 'notice',
        text: boundText('本轮失败：' + detail + code, limit),
        reasoning: '',
        time,
        turn,
        synthetic: false,
        toolCalls: [],
        toolCallId: null,
        toolName: null,
        toolTitle: '',
        images: images(data.content),
        isError: true,
        interrupted: false,
      }
    }
    default:
      return null
  }
}

/**
 * Convert one history page into wire messages.
 * @param records - SessionHistoryRecord entries.
 * @param limit - per-message text bound.
 * @returns wire messages in log order.
 */
export function messagesFromRecords(records, limit = 8000) {
  if (!Array.isArray(records)) return []
  const out = []
  for (const record of records) {
    const event = record && record.type === 'event' ? record.event : record
    const message = messageFromEvent(event, limit)
    if (message) out.push(message)
  }
  return out
}

/**
 * Shorten text for a tool summary chip.
 * @param text - raw text.
 * @param max - retained characters.
 * @returns one-line preview.
 */
export function previewLine(text, max = 100) {
  const flat = String(text ?? '').replace(/\s+/g, ' ').trim()
  return flat.length <= max ? flat : flat.slice(0, max) + '…'
}