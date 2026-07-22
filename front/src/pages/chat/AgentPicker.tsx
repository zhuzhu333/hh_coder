import type { AgentVO } from '../../api/agent';

interface AgentPickerProps {
  agents: AgentVO[];
  selectedIds: string[];
  onChange: (ids: string[]) => void;
}

export default function AgentPicker({ agents, selectedIds, onChange }: AgentPickerProps) {
  const toggle = (id: string) => {
    onChange(selectedIds.includes(id) ? selectedIds.filter((item) => item !== id) : [...selectedIds, id]);
  };

  return (
    <div style={{ display: 'flex', flexWrap: 'wrap', gap: 6 }}>
      {agents.map((agent) => {
        const active = selectedIds.includes(agent.id);
        return (
          <button
            key={agent.id}
            type="button"
            title={agent.name}
            onClick={() => toggle(agent.id)}
            style={{
              border: '1px solid var(--color-border)',
              borderRadius: 4,
              background: active ? 'var(--color-primary)' : 'var(--color-surface)',
              color: active ? '#fff' : 'var(--color-text-secondary)',
              padding: '3px 8px',
              cursor: 'pointer',
              fontSize: 12,
            }}
          >
            @{agent.name}
          </button>
        );
      })}
    </div>
  );
}
