/** Splits a server-sent event stream into the data of its named events. Returns what is left of an incomplete event. */
export function parseEvents(buffer: string): { events: { name: string; data: string }[]; rest: string } {
  const blocks = buffer.split('\n\n')
  const rest = blocks.pop() ?? ''
  const events = blocks.flatMap((block) => {
    let name = 'message'
    const data: string[] = []
    for (const line of block.split('\n')) {
      if (line.startsWith('event:')) name = line.slice(6).trim()
      if (line.startsWith('data:')) data.push(line.slice(5).trimStart())
    }
    return data.length ? [{ name, data: data.join('\n') }] : [] // comments keep the connection alive
  })
  return { events, rest }
}
