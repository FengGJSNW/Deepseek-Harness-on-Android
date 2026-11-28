import { promptText } from './prompt-text.ts';
type Rpc = (method: string, args?: object, signal?: AbortSignal) => Promise<any>;

/** A separate, bounded image-to-text request; never appended to the conversation journal. */
export async function indexUploadedImages(
  rpc: Rpc,
  notify: (type: string, value: any) => void,
  config: any,
  images: any[],
  parent: AbortSignal,
) {
  const model = config.model || 'deepseek-flash';
  if (!images.length || config.isSubagent || config.apiModels?.[model]?.vision === false) return;
  const controller = new AbortController();
  const cancel = () => controller.abort();
  parent.addEventListener('abort', cancel, { once: true });
  const timeout = setTimeout(cancel, 45000);
  const signal = controller.signal;
  try {
    if (parent.aborted) return;
    const ids = images.map((image) => image.attachmentId);
    const cache = await rpc(
      'image_recognition',
      { action: 'pending', taskId: config.id, ids },
      signal,
    );
    const pending = (cache.pending || []).filter((item: any) => ids.includes(item.id)).slice(0, 4);
    if (!pending.length) return;
    const content: any[] = [];
    for (const item of pending) {
      signal.throwIfAborted();
      const image = images.find((candidate) => candidate.attachmentId === item.id);
      const data = await rpc('image', { id: item.id }, signal);
      content.push(
        { type: 'text', text: `图片 ID：${item.id}` },
        {
          type: 'image_url',
          image_url: { url: `data:${image.mediaType};base64,${data}`, detail: 'high' },
        },
      );
    }
    const response = await rpc(
      'complete',
      {
        model,
        thinking: { type: 'disabled' },
        max_tokens: 3072,
        response_format: { type: 'json_object' },
        messages: [
          {
            role: 'system',
            content:
              promptText(config, 'image'),
          },
          { role: 'user', content },
        ],
      },
      signal,
    );
    signal.throwIfAborted();
    if (response.usage) notify('image_index_usage', response.usage);
    const answer = response.choices?.[0]?.message?.content;
    if (typeof answer !== 'string') return;
    const parsed = JSON.parse(answer);
    if (!Array.isArray(parsed.images)) return;
    const seen = new Set<string>();
    const entries = parsed.images.flatMap((item: any) => {
      const source = pending.find((candidate: any) => candidate.id === item.id);
      if (!source || seen.has(item.id)) return [];
      const description =
        typeof item.description === 'string' ? item.description.trim().slice(0, 2000) : '';
      const text = typeof item.text === 'string' ? item.text.trim().slice(0, 12000) : '';
      const combined = [description, text].filter(Boolean).join('\n');
      if (!combined) return [];
      seen.add(item.id);
      return [{ id: item.id, sha256: source.sha256, text: combined }];
    });
    if (entries.length && !signal.aborted)
      await rpc('image_recognition', { action: 'save', taskId: config.id, entries }, signal);
  } catch {
    // An indexing timeout, cancellation, or unreadable image must not fail the user's main turn.
  } finally {
    clearTimeout(timeout);
    parent.removeEventListener('abort', cancel);
  }
}
