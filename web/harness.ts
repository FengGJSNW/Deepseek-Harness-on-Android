import { promptText } from './prompt-text.ts';
export { createTeam } from './team.ts';
/** Android carrier of the unmodified upstream Cordis agent kernel. */
import { assertKernelPlatform } from './polyfills.ts';
import { indexUploadedImages } from './image-index.ts';
import {
  workflowGuide,
  workflowAllows,
  workflowDefinitions,
  composedWorkspaceTools,
  workMode,
} from './workflow.ts';
import { Context } from '@deepseek-ai/cordis';
import LlmRuntime, { LlmAdapter, createUserMessage, ToolCallId } from '@deepseek-ai/dsh-llm';
import type { GenerateOptions, StreamChunk, ContentBlock } from '@deepseek-ai/dsh-llm';
import SessionStore, { SessionId } from '@deepseek-ai/dsh-session';
import SessionProjectionRegistry from '@deepseek-ai/dsh-session-projection';
import SystemPrompt from '@deepseek-ai/dsh-system-prompt';
import ToolRuntime from '@deepseek-ai/dsh-tools';
import * as NativeToolExecutor from '@deepseek-ai/dsh-tool-executor-native';
import AgentRegistry from '@deepseek-ai/dsh-agent';
import AgentLoop from '@deepseek-ai/dsh-agent-loop';
import TokenMeter from '@deepseek-ai/dsh-token-meter';
import BasicCompaction from '@deepseek-ai/dsh-compaction-basic';

type Rpc = (method: string, args?: object, signal?: AbortSignal) => Promise<any>;
type Notify = (type: string, value: any) => void;


/** Only bounded summaries and retrieved snippets may enter the automatic memory prompt. */
export function memoryPromptContext(memory: any) {
  let remaining = 4000;
  const prefix = (value: unknown, limit: number) => {
    if (typeof value !== 'string') return '';
    let end = Math.min(value.length, Math.max(0, limit));
    if (end > 0 && end < value.length &&
      /[\uD800-\uDBFF]/.test(value[end - 1]) && /[\uDC00-\uDFFF]/.test(value[end])) end--;
    return value.slice(0, end);
  };
  const take = (value: unknown, limit: number) => {
    const text = prefix(value, Math.min(remaining, limit));
    remaining -= text.length;
    return text;
  };
  const files = ['global', 'project', 'persona'].flatMap((scope) => {
    const file = memory?.[scope];
    if (!file || typeof file !== 'object') return [];
    return [{
      scope,
      name: prefix(file.name, 128),
      path: prefix(file.path, 512),
      summary: take(file.summary, 480),
      sha256: prefix(file.sha256, 64),
      totalBytes: Number.isSafeInteger(file.totalBytes) ? file.totalBytes : 0,
      totalLines: Number.isSafeInteger(file.totalLines) ? file.totalLines : 0,
      detailAvailable: file.detailAvailable === true,
    }];
  });
  const matches: any[] = [];
  for (const match of Array.isArray(memory?.memoryMatches) ? memory.memoryMatches : []) {
    if (matches.length >= 4 || remaining <= 0) break;
    if (!match || !files.some((file) => file.scope === match.scope)) continue;
    const text = take(match.text, 900);
    if (!text) continue;
    matches.push({
      scope: match.scope,
      line: Number.isSafeInteger(match.line) ? match.line : 1,
      endLine: Number.isSafeInteger(match.endLine) ? match.endLine : 1,
      offset: Number.isSafeInteger(match.offset) ? match.offset : 0,
      text,
      sha256: prefix(match.sha256, 64),
    });
  }
  return { files, matches };
}

function imageContent(value: any): ContentBlock[] {
  const { image, ...text } = value;
  const blocks: ContentBlock[] = [{ type: 'text', text: JSON.stringify(text) }];
  if (image) blocks.push({ type: 'image', attachment: image });
  return blocks;
}

/** Use one message shape at the bridge, with optional opaque same-turn provider replay. */
export async function wireMessages(messages: any[], rpc: Rpc, config: any = {}) {
  const result: any[] = [];
  let toolImages: any[] = [];
  const flushImages = () => {
    if (toolImages.length)
      result.push({
        role: 'user',
        content: [{ type: 'text', text: promptText(config, 'screenshot') }, ...toolImages],
      });
    toolImages = [];
  };
  for (const message of messages) {
    if (message.role !== 'tool') flushImages();
    const content: any[] = [];
    const calls: any[] = [];
    let reasoning = '';
    for (const block of message.content) {
      if (block.type === 'reasoning') reasoning += block.text;
      else if (block.type === 'text') content.push({ type: 'text', text: block.text });
      else if (block.type === 'tool-call')
        calls.push({
          id: block.id,
          type: 'function',
          function: { name: block.name, arguments: block.arguments },
        });
      else if (block.type === 'image' && !block.offloaded) {
        let data;
        try {
          data = await rpc('image', { id: block.attachment.attachmentId });
        } catch {
          content.push({ type: 'text', text: '[历史图片已不可用，请重新观察或上传]' });
          continue;
        }
        content.push({
          type: 'image_url',
          image_url: { url: `data:${block.attachment.mediaType};base64,${data}`, detail: 'high' },
        });
      }
    }
    if (message.role === 'assistant') {
      const replay = message.source?.replayState?.response;
      result.push({
        role: 'assistant',
        ...(replay?.taskId && replay.taskId === config.id && replay.model === config.model
          ? { _replay: replay }
          : {}),
        ...(reasoning ? { reasoning_content: reasoning } : {}),
        content:
          content
            .filter((x) => x.type === 'text')
            .map((x) => x.text)
            .join('\n') || null,
        ...(calls.length ? { tool_calls: calls } : {}),
      });
    } else if (message.role === 'tool') {
      result.push({
        role: 'tool',
        tool_call_id: message.toolCallId,
        content:
          content
            .filter((x) => x.type === 'text')
            .map((x) => x.text)
            .join('\n') || '截图已附在后续观察消息中。',
      });
      // Chat Completions carries tool-produced images in a following user message.
      // All bytes originate from image blocks recorded in the tool result event.
      toolImages.push(...content.filter((x) => x.type === 'image_url'));
    } else {
      result.push({
        role: message.role === 'developer' ? 'system' : message.role,
        content: content.length ? content : '',
      });
    }
  }
  flushImages();
  return result;
}

class AndroidModelAdapter extends LlmAdapter {
  private projectContext: any = undefined;
  constructor(
    private rpc: Rpc,
    private notify: Notify,
    private config: any = {},
  ) {
    super();
  }
  async resolveModel(provider: string, model: string) {
    const metadata = this.config.apiModels?.[model];
    return {
      provider,
      id: model,
      name: model,
      inputModalities: metadata?.vision === false ? (['text'] as const) : (['text', 'image'] as const),
      ...(metadata?.context > 0 ? { context: { contextWindow: metadata.context } } : {}),
    };
  }
  async *stream(options: GenerateOptions): AsyncIterable<StreamChunk> {
    const messages = await wireMessages(options.messages, this.rpc, this.config);
    if (options.purpose === 'compaction' && messages[messages.length - 1]?.role === 'user')
      messages[messages.length - 1].content = promptText(this.config, 'compaction');
    const context: any[] = [];
    // Native snapshots are fresh; only bounded summaries and relevant matches enter each request.
    if (this.config.sessionId) {
      if (this.config.terminalEnabled && !['none', 'read'].includes(this.config.access)) {
        const terminal = await this.rpc('terminal_status', {}, options.signal);
        if (terminal?.connection)
          context.push({
            role: 'system',
            content:
              promptText(this.config, 'terminalStatus') +
              JSON.stringify(terminal),
          });
      }
      const memory = await this.rpc(
        'memory_context',
        { sessionId: this.config.sessionId, checkpoint: this.config.memoryCheckpoint || '' },
        options.signal,
      );
      const attachments = await this.rpc(
        'attachment_context',
        { sessionId: this.config.sessionId },
        options.signal,
      );
      if (attachments?.files?.length)
        messages.push({
          role: 'user',
          content:
            (this.config.sandboxOnly
              ? promptText(this.config, 'sandboxAttachments')
              : promptText(this.config, 'attachments')) +
            JSON.stringify(attachments.files),
        });
      if (memory?.skills?.length)
        context.push({
          role: 'system',
          content:
            promptText(this.config, 'skills') +
            JSON.stringify(memory.skills),
        });
      if (memory?.plugins?.length)
        context.push({
          role: 'system',
          content:
            promptText(this.config, 'plugins') +
            JSON.stringify(memory.plugins),
        });
      if (memory?.browserShared?.length)
        context.push({
          role: 'system',
          content:
            promptText(this.config, 'browser') +
            JSON.stringify(memory.browserShared),
        });
      if (memory?.instructions?.length)
        context.push({
          role: 'system',
          content:
            promptText(this.config, 'instructions') +
            JSON.stringify(memory.instructions),
        });
      if (memory?.hookContext)
        context.push({
          role: 'system',
          content: promptText(this.config, 'hooks') + String(memory.hookContext),
        });
      context.push({
        role: 'system',
        content:
          promptText(this.config, 'history') +
          JSON.stringify({ current: memory.sessionSummary, related: memory.relatedSessions }),
      });
      const memoryContext = memoryPromptContext(memory);
      if (memoryContext.files.length)
        context.push({
          role: 'system',
          content:
            promptText(this.config, 'memory') +
            JSON.stringify(memoryContext),
        });
    }
    if (this.config.workMode && !['none', 'read'].includes(this.config.access)) {
      const workflow = await this.rpc('work_status', {}, options.signal);
      context.push({
        role: 'system',
        content: promptText(this.config, 'status') + JSON.stringify(workflow),
      });
      const hasWorkspace =
        this.config.workspace ||
        this.config.sandboxOnly ||
        JSON.parse(this.config.terminalConfig || '{}').level === 'sandbox';
      if (this.config.fileTools && hasWorkspace && this.projectContext === undefined) {
        try {
          this.projectContext = await this.rpc('workspace_context', {}, options.signal);
        } catch (error: any) {
          options.signal?.throwIfAborted();
          this.projectContext = { unavailable: String(error.message || error) };
        }
      }
      if (this.projectContext)
        context.push({
          role: 'system',
          content:
            promptText(this.config, 'workspace') +
            JSON.stringify(this.projectContext),
        });
    }
    // Keep static instructions first: changing task/memory state must not invalidate that prefix.
    // Fresh context remains request-local and precedes the conversation, never entering its journal.
    const historyStart = messages.findIndex((message) => message.role !== 'system');
    messages.splice(historyStart < 0 ? messages.length : historyStart, 0, ...context);
    if (this.config.apiModels?.[options.model]?.vision === false || (!this.config.apiModels?.[options.model] && options.model === 'deepseek-v4-pro'))
      for (const m of messages)
        if (Array.isArray(m.content))
          m.content = m.content.map((b: any) =>
            b.type === 'image_url' ? { type: 'text', text: '[当前模型无法直接读取图片，请使用获准的图片理解工具]' } : b,
          );
    options.signal?.throwIfAborted();
    this.notify('request', {});
    const response = await this.rpc(
      'complete',
      {
        model: options.model,
        ...(options.purpose === 'compaction' ? { _usageFeature: 'compaction' } : {}),
        messages,
        tools: options.tools?.map((tool) => ({ type: 'function', function: tool })),
        thinking: {
          type: this.config.effort && this.config.effort !== 'off' ? 'enabled' : 'disabled',
        },
        reasoning_effort:
          this.config.effort === 'off'
            ? undefined
            : this.config.effort === 'ultra'
              ? 'max'
              : this.config.effort === 'medium' && options.model.startsWith('deepseek-')
                ? 'high'
                : this.config.effort,
        stream: true,
        stream_options: { include_usage: true },
        max_tokens: Math.min(
          options.maxTokens ?? Infinity,
          this.config.apiModels?.[options.model]?.maxOutput ?? Infinity,
          this.config.effort && this.config.effort !== 'off' ? 16384 : 4096,
        ),
        parallel_tool_calls: this.config.effort === 'ultra' && !this.config.isSubagent,
      },
      options.signal,
    );
    const choice = response.choices?.[0];
    if (!choice) throw new Error('模型未返回有效结果');
    if (!choice.message?.content?.trim() && !choice.message?.tool_calls?.length) {
      throw new Error(
        choice.finish_reason === 'length'
          ? '思考已达到本轮输出预算，尚未生成答复。请降低思考强度后重新发送。'
          : '模型本轮未返回答复，请稍后重新发送。',
      );
    }
    let index = 0;
    if (choice.message.reasoning_content) {
      const text = choice.message.reasoning_content;
      yield { type: 'block-start', index, blockType: 'reasoning' };
      yield { type: 'reasoning-delta', index, text };
      yield { type: 'block-end', index, block: { type: 'reasoning', text } };
      index++;
    }
    if (choice.message.content) {
      const text = choice.message.content;
      yield { type: 'block-start', index, blockType: 'text' };
      yield { type: 'text-delta', index, text };
      yield { type: 'block-end', index, block: { type: 'text', text } };
      index++;
    }
    for (const call of choice.message.tool_calls || []) {
      const block = {
        type: 'tool-call' as const,
        id: ToolCallId(call.id),
        name: call.function.name,
        arguments: call.function.arguments,
      };
      yield { type: 'block-start', index, blockType: 'tool-call' };
      yield {
        type: 'tool-call-delta',
        index,
        id: block.id,
        name: block.name,
        argumentsDelta: block.arguments,
      };
      yield { type: 'block-end', index, block };
      index++;
    }
    const usage = response.usage;
    if (usage)
      this.notify('usage', {
        ...usage,
        ...(this.config.apiModels?.[options.model]?.context > 0
          ? { context_budget: this.config.apiModels[options.model].context }
          : {}),
      });
    if (usage)
      yield {
        type: 'usage',
        usage: {
          inputTokens: usage.prompt_tokens || 0,
          outputTokens: usage.completion_tokens || 0,
        },
      };
    yield {
      type: 'finish',
      ...(this.config.id && choice.message._replay?.items?.length
        ? { replayState: { response: { ...choice.message._replay, taskId: this.config.id } } }
        : {}),
      reason: {
        kind:
          choice.finish_reason === 'length'
            ? 'max-tokens'
            : choice.message.tool_calls?.length
              ? 'tool-calls'
              : 'stop',
      },
    };
  }
}

const definitions: [string, string, Record<string, object>, string[]][] = [
  [
    'terminal_status',
    promptText(undefined, 'tool.terminal_status'),
    { probe: { type: 'boolean' } },
    [],
  ],
  [
    'spawn_agent',
    promptText(undefined, 'tool.spawn_agent'),
    { name: { type: 'string' }, task: { type: 'string', description:'任务目标' }, inputs: {type:'string',description:'只传本任务所需输入'}, images:{type:'array',maxItems:8,items:{type:'string'},description:'本任务需要的已上传图片 ID'},
      tools: {type:'array',items:{type:'string',enum:['workspace','terminal','browser','phone','understand_image','generate_image','transcribe_audio','generate_audio']}},
      difficulty:{type:'string',enum:['simple','standard','complex']},context_tokens:{type:'integer',minimum:0} },
    ['name', 'task','inputs','tools','difficulty'],
  ],
  [
    'wait_agent',
    promptText(undefined, 'tool.wait_agent'),
    { id: { type: 'string' } },
    ['id'],
  ],
  [
    'send_agent',
    promptText(undefined, 'tool.send_agent'),
    { id: { type: 'string' }, message: { type: 'string' } },
    ['id', 'message'],
  ],
  ['stop_agent', promptText(undefined, 'tool.stop_agent'), { id: { type: 'string' } }, ['id']],
  [
    'plugin_manager',
    promptText(undefined, 'tool.plugin_manager'),
    {
      action: {
        type: 'string',
        enum: ['list_bundles', 'install_bundle', 'set_bundle', 'remove_bundle'],
      },
      plugin_id: { type: 'string' },
      enabled: { type: 'boolean' },
      bundle: {
        type: 'object',
        additionalProperties: false,
        required: ['id', 'name', 'version', 'description', 'tools'],
        properties: {
          id: { type: 'string', description: '小写标识符，如 text-cleaner' },
          name: { type: 'string' },
          version: { type: 'string', description: '版本号，如 1.0.0' },
          description: { type: 'string' },
          tools: {
            type: 'array',
            items: {
              type: 'object',
              additionalProperties: false,
              required: ['name', 'description', 'code'],
              properties: {
                name: { type: 'string', description: '小写工具标识符，如 clean-text' },
                description: { type: 'string', description: '用途和 arguments 字段' },
                code: {
                  type: 'string',
                  description:
                    'JavaScript 函数体，input 是 JSON 对象。例如 return {text: String(input.text).trim()}; 须同步返回 JSON 值。运行于离线沙箱。',
                },
              },
            },
          },
        },
      },
    },
    ['action'],
  ],
  [
    'plugin_call',
    promptText(undefined, 'tool.plugin_call'),
    {
      plugin_id: { type: 'string' },
      tool: { type: 'string' },
      arguments: { type: 'object', additionalProperties: true },
    },
    ['plugin_id'],
  ],
  [
    'browser_search',
    promptText(undefined, 'tool.browser_search'),
    {
      query: { type: 'string', minLength: 1, maxLength: 128 },
      count: { type: 'integer', minimum: 1, maximum: 50 },
    },
    ['query'],
  ],
  [
    'browser_fetch',
    promptText(undefined, 'tool.browser_fetch'),
    { url: { type: 'string', maxLength: 4096 } },
    ['url'],
  ],
  [
    'browser_open',
    promptText(undefined, 'tool.browser_open'),
    { url: { type: 'string' } },
    ['url'],
  ],
  [
    'browser_snapshot',
    promptText(undefined, 'tool.browser_snapshot'),
    { tab: { type: 'string' } },
    ['tab'],
  ],
  [
    'browser_source',
    promptText(undefined, 'tool.browser_source'),
    { tab: { type: 'string' }, offset: { type: 'integer' } },
    ['tab'],
  ],
  [
    'browser_act',
    promptText(undefined, 'tool.browser_act'),
    {
      tab: { type: 'string' },
      action: { type: 'string', enum: ['click', 'fill', 'scroll', 'back'] },
      node: { type: 'integer' },
      text: { type: 'string' },
      snapshot: { type: 'string' },
    },
    ['tab', 'action', 'snapshot'],
  ],

  [
    'toolchain_install',
    promptText(undefined, 'tool.toolchain_install'),
    { packages: { type: 'array', items: { type: 'string' } } },
    ['packages'],
  ],
  [
    'mcp_list',
    promptText(undefined, 'tool.mcp_list'),
    { server_id: { type: 'string' } },
    [],
  ],
  [
    'mcp_call',
    promptText(undefined, 'tool.mcp_call'),
    {
      server_id: { type: 'string' },
      name: { type: 'string' },
      arguments: { type: 'object', additionalProperties: true },
    },
    ['server_id', 'name', 'arguments'],
  ],
  ['worktree_list', promptText(undefined, 'tool.worktree_list'), {}, []],
  [
    'worktree_review',
    promptText(undefined, 'tool.worktree_review'),
    { worktree_id: { type: 'string' } },
    ['worktree_id'],
  ],
  [
    'worktree_merge',
    promptText(undefined, 'tool.worktree_merge'),
    { worktree_id: { type: 'string' } },
    ['worktree_id'],
  ],
  [
    'worktree_discard',
    promptText(undefined, 'tool.worktree_discard'),
    { worktree_id: { type: 'string' } },
    ['worktree_id'],
  ],
  ['sandbox_list', promptText(undefined, 'tool.sandbox_list'), {}, []],
  [
    'sandbox_connect',
    promptText(undefined, 'tool.sandbox_connect'),
    { sandbox_id: { type: 'string' } },
    ['sandbox_id'],
  ],
  [
    'terminal_elevate',
    promptText(undefined, 'tool.terminal_elevate'),
    {
      level: { type: 'string', enum: ['app', 'shell', 'root_guarded', 'root'] },
      command: { type: 'string' },
      cwd: { type: 'string' },
      timeout_seconds: { type: 'integer' },
    },
    ['level', 'command'],
  ],
  [
    'memory_search',
    promptText(undefined, 'tool.memory_search'),
    { query: { type: 'string' }, limit: { type: 'integer' } },
    ['query'],
  ],
  [
    'instructions_read',
    promptText(undefined, 'tool.instructions_read'),
    { scope: { type: 'string', enum: ['global', 'project', 'personality'] } },
    ['scope'],
  ],
  [
    'context_search',
    promptText(undefined, 'tool.context_search'),
    { query: { type: 'string' }, scope: { type: 'string', enum: ['project', 'global'] } },
    ['query'],
  ],
  [
    'context_read',
    promptText(undefined, 'tool.context_read'),
    { session_id: { type: 'string' }, offset: { type: 'integer' }, limit: { type: 'integer' } },
    ['session_id'],
  ],
  [
    'memory_read',
    promptText(undefined, 'tool.memory_read'),
    {
      scope: { type: 'string', enum: ['global', 'project', 'persona'] },
      start_line: { type: 'integer', minimum: 1, description: 'First line, one-based; default 1.' },
      end_line: { type: 'integer', minimum: 1, description: 'Inclusive last line; default 40 lines.' },
      max_chars: { type: 'integer', minimum: 1, maximum: 8000, description: 'Default 4000 characters.' },
      offset: { type: 'integer', minimum: 0, description: 'Resume at nextOffset, a UTF-16 offset.' },
      for_update: { type: 'boolean', description: 'Explicit full-file read before a SHA-checked edit.' },
      full: { type: 'boolean', description: 'Explicit full-file read; normally use search or ranges.' },
    },
    ['scope'],
  ],
  [
    'memory_write',
    promptText(undefined, 'tool.memory_write'),
    {
      scope: { type: 'string', enum: ['global', 'project'] },
      text: { type: 'string' },
      expected_sha256: { type: 'string' },
    },
    ['scope', 'text', 'expected_sha256'],
  ],
  [
    'skill_read',
    promptText(undefined, 'tool.skill_read'),
    { name: { type: 'string' }, path: { type: 'string' }, offset: { type: 'integer' } },
    ['name'],
  ],
  [
    'proxy_control',
    promptText(undefined, 'tool.proxy_control'),
    {
      action: { type: 'string', enum: ['status', 'start', 'stop', 'select', 'rule'] },
      group: { type: 'string' },
      node: { type: 'string' },
      type: { type: 'string', enum: ['DOMAIN', 'DOMAIN-SUFFIX', 'DOMAIN-KEYWORD'] },
      domain: { type: 'string' },
      target: { type: 'string' },
    },
    ['action'],
  ],
  [
    'attachment_read',
    promptText(undefined, 'tool.attachment_read'),
    { id: { type: 'string' } },
    ['id'],
  ],
  [
    'publish_file',
    promptText(undefined, 'tool.publish_file'),
    { path: { type: 'string' }, source: { type: 'string', enum: ['terminal', 'workspace'] } },
    ['path', 'source'],
  ],
  [
    'terminal_exec',
    promptText(undefined, 'tool.terminal_exec'),
    {
      command: { type: 'string', minLength: 1, maxLength: 16384 },
      cwd: { type: 'string' },
      timeout_seconds: { type: 'integer', minimum: 1, maximum: 300, description: 'Sandbox 的有效时限取此值与 terminal_status.maxTimeoutSeconds 中的较小值。' },
    },
    ['command'],
  ],
  [
    'workspace_list',
    promptText(undefined, 'tool.workspace_list'),
    { path: { type: 'string' }, offset: { type: 'integer' } },
    [],
  ],
  [
    'workspace_read',
    promptText(undefined, 'tool.workspace_read'),
    { name: { type: 'string' } },
    ['name'],
  ],
  [
    'workspace_write',
    promptText(undefined, 'tool.workspace_write'),
    { name: { type: 'string' }, text: { type: 'string' }, expected_sha256: { type: 'string' } },
    ['name', 'text'],
  ],
  ['observe', promptText(undefined, 'tool.observe'), {}, []],
  [
    'tap',
    promptText(undefined, 'tool.tap'),
    {
      snapshot: { type: 'string' },
      node: { type: 'integer' },
      x: { type: 'number' },
      y: { type: 'number' },
    },
    ['snapshot'],
  ],
  [
    'long_press',
    promptText(undefined, 'tool.long_press'),
    { snapshot: { type: 'string' }, x: { type: 'number' }, y: { type: 'number' } },
    ['snapshot', 'x', 'y'],
  ],
  [
    'swipe',
    promptText(undefined, 'tool.swipe'),
    {
      snapshot: { type: 'string' },
      x1: { type: 'number' },
      y1: { type: 'number' },
      x2: { type: 'number' },
      y2: { type: 'number' },
      duration: { type: 'integer' },
    },
    ['snapshot', 'x1', 'y1', 'x2', 'y2'],
  ],
  [
    'input_text',
    promptText(undefined, 'tool.input_text'),
    { snapshot: { type: 'string' }, node: { type: 'integer' }, text: { type: 'string' } },
    ['snapshot', 'node', 'text'],
  ],
  [
    'global_action',
    promptText(undefined, 'tool.global_action'),
    { action: { type: 'string', enum: ['back', 'home', 'recents', 'notifications'] } },
    ['action'],
  ],
  ['list_apps', promptText(undefined, 'tool.list_apps'), {}, []],
  ['launch_app', promptText(undefined, 'tool.launch_app'), { package: { type: 'string' } }, ['package']],
  [
    'wait',
    promptText(undefined, 'tool.wait'),
    { milliseconds: { type: 'integer', minimum: 100, maximum: 3000 } },
    ['milliseconds'],
  ],
  [
    'ask_user',
    promptText(undefined, 'tool.ask_user'),
    { question: { type: 'string' } },
    ['question'],
  ],
];

const apiMethods = new Set(['understand_image','generate_image','transcribe_audio','generate_audio']);

function apiDefinitions(config: any): [string,string,Record<string,object>,string[]][] {
  const tools: [string,string,Record<string,object>,string[]][] = [];
  for (const [name, label] of Object.entries(config.apiTools || {})) {
    if (!apiMethods.has(name) || !label) continue;
    const properties: Record<string,object> = {};
    if (name === 'understand_image' || name === 'transcribe_audio')
      properties.attachment = {type:'string',description:'当前任务中的附件 ID'};
    if (name !== 'transcribe_audio')
      properties.prompt = {type:'string',description: name === 'understand_image' ? '关于此图片的具体问题' : '生成内容'};
    const required = Object.keys(properties);
    const refs = config.apiToolModels?.[name];
    properties.model = {
      type: 'string',
      description: '仅在指定执行模型时填写。省略时按用户的多模态偏好顺序尝试。',
      ...(refs?.length ? { enum: refs } : {}),
    };
    tools.push([name,String(label),properties,required]);
  }
  return tools;
}

/** Mount official plugins, then register Android-specific tools beside them. */
export async function create(rpc: Rpc, notify: Notify, config: any = {}) {
  assertKernelPlatform();
  const terminalLevel = config.terminalEnabled
    ? JSON.parse(config.terminalConfig || '{}').level || 'sandbox'
    : '';
  const terminalGuide =
    terminalLevel === 'sandbox'
      ? promptText(config, 'sandbox')
      : terminalLevel === 'isolated'
        ? promptText(config, 'isolated')
        : terminalLevel
          ? promptText(config, 'android')
          : '';
  const ctx = new Context();
  await ctx.plugin(LlmRuntime);
  await ctx.plugin(SessionStore);
  await ctx.plugin(SessionProjectionRegistry);
  await ctx.plugin(SystemPrompt, {
    personaPrefix:
      promptText(config, 'identity') +
      workflowGuide(config) +
      (config.apiToolStatus ? '\n能力工具状态：' + config.apiToolStatus + '。缺少能力时请告知用户前往设置 → Agent 行为 → 多模态模型默认调用。' : '') +
      (config.recoveredHistory
        ? promptText(config, 'recovery') +
          JSON.stringify(config.recoveredHistory)
        : '') +
      (config.access === 'auto'
        ? promptText(config, 'auto')
        : config.access === 'full'
          ? promptText(config, 'full')
          : '') +
      (config.isSubagent
        ? promptText(config, 'child')
        : config.effort === 'ultra' && workMode(config) === 'execute'
          ? promptText(config, 'ultra', { maxAgents: config.maxAgents || 4, childModel: 'DSHA 自动调度', childEffort: '按任务匹配' })
          : promptText(config, 'single')) +
      (config.creatorMode && !config.isSubagent && workMode(config) === 'execute'
        ? promptText(config, 'creator')
        : '') +
      promptText(config, 'environment', {access: config.access || 'ask', terminal: terminalLevel || '未启用'}) + terminalGuide + (config.sandboxOnly ? promptText(config, 'sandboxOnly') : promptText(config, 'sandboxRoute')),
    includeHarnessIdentity: false,
    includeRuntimeContext: false,
  });
  await ctx.plugin(ToolRuntime);
  await ctx.plugin(NativeToolExecutor);
  await ctx.plugin(AgentRegistry);
  await ctx.plugin(AgentLoop, {
    agents: [],
    maxParallelToolCalls:
      config.effort === 'ultra' && !config.isSubagent
        ? Math.max(1, Math.min(8, config.maxAgents || 4))
        : 1,
  });
  ctx.llm.registerAdapter(['android-deepseek'], new AndroidModelAdapter(rpc, notify, config));
  await ctx.plugin(TokenMeter);
  // Pressure-based compaction requires the exact route's advertised window.
  const route = config.apiModels?.[config.model || 'deepseek-flash'];
  if (route?.context > 1) {
    await ctx.plugin(BasicCompaction, {
      headroomTokens: Math.min(65536, Math.floor(route.context / 16)),
      maxTokens: Math.max(1, Math.min(4096, Math.floor(route.context / 8), route.maxOutput ?? Infinity)),
    });
  }
  let active = false;
  let imageIndexAbort: AbortController | undefined;
  const canImportAttachments = !config.sandboxOnly && !config.isSubagent && config.fileTools &&
    workMode(config) === 'execute' && !['none', 'read'].includes(config.access);
  const sandboxTools = new Set([
    'terminal_status',
    'terminal_exec',
    'workspace_list',
    'workspace_read',
    'workspace_write',
    'publish_file',
    'verification_run',
    ...composedWorkspaceTools,
  ]);
  for (const [name, description, properties, required] of [
    ...definitions,
    ...workflowDefinitions,
    ...apiDefinitions(config),
  ]) {
    if (!workflowAllows(config, name)) continue;
    const api = apiMethods.has(name);
    if (name === 'work_plan' && config.isSubagent) continue;
    if (name === 'verification_run' && !config.terminalEnabled) continue;
    const delegation = name.endsWith('_agent');
    const browser = name.startsWith('browser_');
    if (delegation && (!config.delegate || config.effort !== 'ultra' || config.isSubagent))
      continue;
    if (!api && (config.access === 'none' || config.access === 'read')) continue;
    if (
      config.memoryEnabled === false &&
      ['memory_read', 'memory_write', 'memory_search', 'context_search', 'context_read'].includes(
        name,
      )
    )
      continue;
    if (
      !api && config.sandboxOnly &&
      !sandboxTools.has(name) &&
      !['sandbox_list', 'sandbox_connect', 'ask_user', 'wait', 'work_plan', 'work_status'].includes(
        name,
      ) &&
      !delegation
    )
      continue;
    if (
      ['sandbox_list', 'sandbox_connect'].includes(name) &&
      !config.terminalEnabled &&
      !config.sandboxIds?.length
    )
      continue;
    if (name === 'plugin_manager' && (!config.creatorMode || config.isSubagent)) continue;
    if (browser) {
      const official = name === 'browser_search' || name === 'browser_fetch';
      const mode = config.browserProvider || 'local';
      if (
        config.browserTools === false ||
        (name === 'browser_fetch' && config.browserFetch === false) ||
        (mode !== 'both' && mode !== (official ? 'official' : 'local'))
      )
        continue;
    }
    if (name === 'proxy_control' && !config.proxyTools) continue;
    if (config.access === 'auto' && name === 'ask_user') continue;
    if (
      name === 'terminal_elevate' &&
      (config.sandboxOnly || terminalLevel !== 'sandbox' || config.access !== 'ask')
    )
      continue;
    if (name === 'publish_file' && !config.terminalEnabled && !config.fileTools) continue;
    if (
      !api && !delegation &&
      !browser &&
      (['terminal_exec', 'terminal_status', 'terminal_elevate', 'verification_run'].includes(name)
        ? !config.terminalEnabled && !config.sandboxIds?.length
        : name.startsWith('workspace_')
          ? !config.fileTools
          : ![
              'ask_user',
              'work_plan',
              'work_status',
              'sandbox_list',
              'sandbox_connect',
              'memory_read',
              'memory_write',
              'toolchain_install',
              'mcp_list',
              'mcp_call',
              'worktree_list',
              'worktree_review',
              'worktree_merge',
              'worktree_discard',
              'memory_search',
              'instructions_read',
              'skill_read',
              'plugin_manager',
              'plugin_call',
              'proxy_control',
              'context_search',
              'context_read',
              'attachment_read',
              'publish_file',
            ].includes(name) && config.phoneTools === false)
    )
      continue;
    const toolDescription = config.prompts?.['tool.' + name] ?? description;
    ctx.tools.register({
      name,
      description: ['terminal_exec', 'verification_run'].includes(name)
        ? `${toolDescription} ${terminalGuide}`
        : toolDescription,
      parameters: {
        type: 'object',
        properties: sandboxTools.has(name)
          ? {
              ...properties,
              ...(name === 'workspace_read'
                ? {
                    start_line: { type: 'integer', minimum: 1 },
                    line_count: { type: 'integer', minimum: 1, maximum: 400 },
                  }
                : {}),
              sandbox_id: {
                type: 'string',
                description:
                  '指定已连接且获准访问的 Sandbox；Only Sandbox 默认使用首选实例，切换时必须传此参数。',
              },
            }
          : name === 'sandbox_connect' && canImportAttachments
            ? {
                ...properties,
                attachment_ids: {
                  type: 'array', items: { type: 'string' }, minItems: 1, maxItems: 10,
                  uniqueItems: true,
                  description: '本轮要交给该 Sandbox 的附件 ID；连接后使用 attachments 中返回的 guestPath。',
                },
              }
            : properties,
        required,
        additionalProperties: false,
      },
      output: {
        schema: { type: 'object', additionalProperties: true },
        render: (_args, value) => imageContent(value),
      },
      execute: async (args, exec) => {
        exec.signal.throwIfAborted();
        if (!active) throw new Error('任务已停止');
        const id = crypto.randomUUID();
        notify('tool', { id, name, args });
        try {
          const value = delegation
            ? await config.delegate(name, args, exec.signal)
            : await rpc(name, { ...(args as object), _agentId: undefined }, exec.signal);
          notify('tool_result', {
            id,
            name,
            ok: !value.error,
            summary: value.error || value.message || '已完成',
            result: value,
          });
          return value;
        } catch (error: any) {
          notify('tool_result', {
            id,
            name,
            ok: false,
            summary: error.message || '执行失败',
            result: { error: error.message },
          });
          throw error;
        }
      },
    });
  }
  const handle = await ctx.agents.create({
    sessionId: SessionId(config.sessionId || crypto.randomUUID()),
    seed: config.seed,
    agentOptions: { provider: 'android-deepseek', model: config.model || 'deepseek-flash' },
  });
  const agent = handle.agent;
  // A restored journal overrides creation defaults. Record the selection for this task
  // before the first step so compaction and all retries resolve the same model.
  const model = config.model || 'deepseek-flash';
  if (agent.model.current()?.model !== model)
    agent.model.select({ provider: 'android-deepseek', model });
  ctx.on('session/event', (session, event) => {
    if (session === agent.session && event.type === 'compaction/end' && !event.data.error) {
      config.memoryCheckpoint = event.data.compactionId;
      notify('context_compacted', {});
    }
    notify('session', event);
    if (event.type === 'assistant/message') {
      const message = (event as any).data.message;
      const text = message.content
        ?.filter((b: any) => b.type === 'text')
        .map((b: any) => b.text)
        .join('\n');
      if (text) notify('assistant', text);
    }
    if (event.type === 'turn/end') notify('turn_end', (event as any).data);
  });
  return {
    async send(text: string, images: any[] = []) {
      if (active) throw new Error('请先停止当前任务');
      await rpc('begin');
      active = true;
      const indexing = new AbortController();
      imageIndexAbort = indexing;
      const imageIndex = indexUploadedImages(rpc, notify, config, images, indexing.signal);
      try {
        const currentFiles = config.files?.length
          ? (await rpc('attachment_context', { sessionId: config.sessionId })).files || []
          : [];
        const manifest = currentFiles
          .filter((f: any) => config.files.includes(f.id))
          .map(({ id, name, mime, preview }: any) => ({ id, name, mime, preview }));
        const nativeVision = config.apiModels?.[config.model]?.vision !== false;
        const refs = nativeVision ? [] : images.map(image => image.attachmentId);
        const userText =
          text +
          (refs.length ? '\n图片附件 ID：' + JSON.stringify(refs) +
            (config.sandboxOnly ? '。按附件清单的 guestPath 在 Sandbox 中处理原文件。' :
              canImportAttachments && config.sandboxIds?.length ?
                '。需要处理原图时，向 sandbox_connect 传 attachment_ids，再读取返回的 guestPath。' :
              '。请用 understand_image 提出具体问题。') : '') +
          (manifest.length
            ? promptText(config, 'manifest') + JSON.stringify(manifest)
            : '');
        agent.followup(
          createUserMessage({
            content: [
              ...(userText.trim() ? [{ type: 'text' as const, text: userText }] : []),
              ...(nativeVision ? images : []).map((attachment) => ({ type: 'image' as const, attachment })),
            ],
            source: { kind: 'user' },
          }),
        );
        await Promise.all([agent.whenIdle(), imageIndex]);
      } finally {
        indexing.abort();
        if (imageIndexAbort === indexing) imageIndexAbort = undefined;
        active = false;
        await rpc('end');
      }
    },
    async stop() {
      imageIndexAbort?.abort();
      active = false;
      agent.cancel({ kind: 'user' } as any);
      await rpc('stop');
      await agent.whenIdle();
    },
    cancelFromNative() {
      imageIndexAbort?.abort();
      active = false;
      agent.cancel({ kind: 'user' } as any);
    },
    snapshot() {
      return agent.session.snapshotEvents();
    },
    async dispose() {
      imageIndexAbort?.abort();
      await handle.dispose();
    },
  };
}
