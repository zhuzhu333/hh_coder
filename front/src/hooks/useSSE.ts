import { useEffect } from 'react';

export interface GraphNodeResponse {
  type: 'text_delta' | 'tool_use' | 'tool_result' | 'error' | 'agent_start' | 'agent_end' | 'event' | 'system';
  agentId: string;
  agentName: string;
  payload: Record<string, unknown>;
}

export function useSSE(roomId: string | undefined, onEvent: (event: GraphNodeResponse) => void) {
  useEffect(() => {
    if (!roomId) {
      return;
    }
    const token = localStorage.getItem('satoken') ?? '';
    const query = token ? `?${new URLSearchParams({ satoken: token }).toString()}` : '';
    const source = new EventSource(`/api/hh/chat-rooms/${roomId}/stream${query}`);
    const handler = (event: MessageEvent) => {
      onEvent(JSON.parse(event.data) as GraphNodeResponse);
    };
    source.onmessage = handler;
    ['text_delta', 'tool_use', 'tool_result', 'error', 'agent_start', 'agent_end', 'event', 'system'].forEach((type) =>
      source.addEventListener(type, handler as EventListener),
    );
    return () => source.close();
  }, [roomId, onEvent]);
}
