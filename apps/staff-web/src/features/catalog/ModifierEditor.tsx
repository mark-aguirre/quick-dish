"use client";
import { centavosToPesos, pesosToCentavos } from "../shared/format";
export interface OptionDraft { id?: string; name: string; price: string; position: number; available: boolean }
export interface GroupDraft { id?: string; name: string; required: boolean; maxSelections: number; position: number; options: OptionDraft[] }
export function ModifierEditor({ groups, onChange }: { groups: GroupDraft[]; onChange: (groups: GroupDraft[]) => void }) {
  function patchGroup(index: number, patch: Partial<GroupDraft>) { onChange(groups.map((group, itemIndex) => itemIndex === index ? { ...group, ...patch } : group)); }
  function patchOption(groupIndex: number, optionIndex: number, patch: Partial<OptionDraft>) { patchGroup(groupIndex, { options: groups[groupIndex].options.map((option, index) => index === optionIndex ? { ...option, ...patch } : option) }); }
  function removeOption(groupIndex: number, optionIndex: number) { patchGroup(groupIndex, { options: groups[groupIndex].options.filter((_, index) => index !== optionIndex) }); }
  return <fieldset className="qa-modifiers"><legend>Modifier groups</legend>
    {groups.map((group, groupIndex) => <div className="qa-card" key={group.id ?? groupIndex}>
      <label>Modifier group name<input value={group.name} onChange={(event) => patchGroup(groupIndex, { name: event.target.value })} /></label>
      <label className="qa-check"><input type="checkbox" checked={group.required} onChange={(event) => patchGroup(groupIndex, { required: event.target.checked })} /> Required group</label>
      <label>Maximum selections<input type="number" min="1" step="1" value={group.maxSelections} onChange={(event) => patchGroup(groupIndex, { maxSelections: Number(event.target.value) })} /></label>
      {group.options.map((option, optionIndex) => <div className="qa-option" key={option.id ?? optionIndex}>
        <label>Option name<input value={option.name} onChange={(event) => patchOption(groupIndex, optionIndex, { name: event.target.value })} /></label>
        <label>Option price in pesos<input inputMode="decimal" value={option.price} onChange={(event) => patchOption(groupIndex, optionIndex, { price: event.target.value })} /></label>
        <label className="qa-check"><input type="checkbox" checked={option.available} onChange={(event) => patchOption(groupIndex, optionIndex, { available: event.target.checked })} /> Available</label>
        <button type="button" aria-label={`Remove ${option.name || `option ${optionIndex + 1}`}`} onClick={() => removeOption(groupIndex, optionIndex)}>Remove option</button>
      </div>)}
      <button type="button" onClick={() => patchGroup(groupIndex, { options: [...group.options, { name: "", price: "0.00", position: group.options.length, available: true }] })}>Add option</button>
      <button type="button" onClick={() => onChange(groups.filter((_, index) => index !== groupIndex))}>Remove group</button>
    </div>)}
    <button type="button" onClick={() => onChange([...groups, { name: "", required: false, maxSelections: 1, position: groups.length, options: [{ name: "", price: "0.00", position: 0, available: true }] }])}>Add modifier group</button>
  </fieldset>;
}
export function groupsToPayload(groups: GroupDraft[]) {
  return groups.map((group) => ({ id: group.id, name: group.name.trim(), minSelections: group.required ? 1 : 0, maxSelections: group.maxSelections, position: group.position, options: group.options.map((option) => ({ id: option.id, name: option.name.trim(), priceDeltaCentavos: pesosToCentavos(option.price), position: option.position, available: option.available })) }));
}
export function groupsFromProduct(groups: Array<{ id: string; name: string; required: boolean; maxSelections: number; position: number; options: Array<{ id: string; name: string; priceDeltaCentavos: number; position: number; available: boolean }> }>): GroupDraft[] {
  return groups.map((group) => ({ ...group, options: group.options.map((option) => ({ ...option, price: centavosToPesos(option.priceDeltaCentavos) })) }));
}
