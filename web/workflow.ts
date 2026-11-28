import { promptText } from './prompt-text.ts';
import policy from '../app/src/main/assets/workflow-policy.json';

export function workMode(config: any): string {
  if (!config.workMode || config.workMode === 'execute') return 'execute';
  return config.workMode === 'review' ? 'review' : 'plan';
}
export function workflowAllows(config: any, method: string): boolean {
  return workMode(config) === 'execute' || policy.readOnlyTools.includes(method);
}
export const workflowTools = policy.workflowTools;
export const composedWorkspaceTools = policy.workspaceTools;
export function workflowGuide(config: any): string {
  const mode = workMode(config);
  const specific =
    mode === 'plan'
      ? promptText(config, 'plan')
      : mode === 'review'
        ? promptText(config, 'review')
        : promptText(config, 'execute');
  return '\n' + specific + '\n' + promptText(config, 'workflow');
}

export const workflowDefinitions: [string, string, Record<string, object>, string[]][] = [
  ['work_status', promptText(undefined, 'tool.work_status'), {}, []],
  [
    'work_plan',
    promptText(undefined, 'tool.work_plan'),
    {
      expected_revision: { type: 'integer', minimum: 0 },
      goal: { type: 'string', minLength: 1, maxLength: 500 },
      steps: {
        type: 'array',
        minItems: 1,
        maxItems: 20,
        items: {
          type: 'object',
          additionalProperties: false,
          required: ['id', 'title', 'status'],
          properties: {
            id: { type: 'string', pattern: '^[A-Za-z0-9_-]{1,40}$' },
            title: { type: 'string', minLength: 1, maxLength: 200 },
            status: { type: 'string', enum: ['pending', 'in_progress', 'completed', 'blocked'] },
            depends_on: { type: 'array', items: { type: 'string' }, maxItems: 20 },
            note: { type: 'string', maxLength: 500 },
          },
        },
      },
    },
    ['expected_revision', 'goal', 'steps'],
  ],
  [
    'verification_run',
    promptText(undefined, 'tool.verification_run'),
    {
      label: { type: 'string', minLength: 1, maxLength: 120 },
      command: { type: 'string' },
      cwd: { type: 'string' },
      timeout_seconds: { type: 'integer', minimum: 1, maximum: 300 },
    },
    ['label', 'command'],
  ],
  [
    'workspace_context',
    promptText(undefined, 'tool.workspace_context'),
    { path: { type: 'string', description: '工作区相对文件路径；省略时检查根目录' } },
    [],
  ],
  [
    'workspace_search',
    promptText(undefined, 'tool.workspace_search'),
    {
      query: { type: 'string', minLength: 1, maxLength: 200 },
      path: { type: 'string' },
      case_sensitive: { type: 'boolean' },
      limit: { type: 'integer', minimum: 1, maximum: 100 },
    },
    ['query'],
  ],
  [
    'workspace_edit',
    promptText(undefined, 'tool.workspace_edit'),
    {
      name: { type: 'string' },
      expected_sha256: { type: 'string', pattern: '^[a-f0-9]{64}$' },
      edits: {
        type: 'array',
        minItems: 1,
        maxItems: 20,
        items: {
          type: 'object',
          additionalProperties: false,
          required: ['old_text', 'new_text'],
          properties: { old_text: { type: 'string', minLength: 1 }, new_text: { type: 'string' } },
        },
      },
    },
    ['name', 'expected_sha256', 'edits'],
  ],
];
