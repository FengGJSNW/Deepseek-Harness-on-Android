import catalog from '../app/src/main/assets/prompt-catalog.json';

export function promptText(config: any, key: keyof typeof catalog, slots: Record<string, unknown> = {}): string {
  const override = config?.prompts?.[key];
  const text = typeof override === 'string' ? override : catalog[key].text;
  return text.replace(/\{\{(\w+)\}\}/g, (whole: string, slot: string) =>
    Object.prototype.hasOwnProperty.call(slots, slot) ? String(slots[slot]) : whole);
}
