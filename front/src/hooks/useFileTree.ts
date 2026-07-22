import { useCallback, useEffect, useState } from 'react';
import { listWorkspaceFiles, type WorkspaceFileVO } from '../api/workspace';

export function useFileTree(roomId: string | undefined) {
  const [files, setFiles] = useState<WorkspaceFileVO[]>([]);
  const [loading, setLoading] = useState(false);

  const refresh = useCallback(async () => {
    if (!roomId) {
      setFiles([]);
      return;
    }
    setLoading(true);
    try {
      setFiles(await listWorkspaceFiles(roomId));
    } finally {
      setLoading(false);
    }
  }, [roomId]);

  useEffect(() => {
    refresh();
  }, [refresh]);

  return { files, loading, refresh };
}
