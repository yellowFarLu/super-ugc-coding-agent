import { useState } from "react";
import { rollbackSnapshot, type Snapshot } from "../../../api";

export function useRollback(onDone: () => void) {
  const [pendingSnapshot, setPendingSnapshot] = useState<Snapshot | null>(null);
  const [running, setRunning] = useState(false);
  const [error, setError] = useState<string | null>(null);

  function request(snapshot: Snapshot) {
    setError(null);
    setPendingSnapshot(snapshot);
  }

  function cancel() {
    setPendingSnapshot(null);
  }

  async function confirm() {
    if (!pendingSnapshot) {
      return;
    }
    setRunning(true);
    try {
      await rollbackSnapshot(pendingSnapshot.snapshotId);
      setPendingSnapshot(null);
      onDone();
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : "回滚失败");
    } finally {
      setRunning(false);
    }
  }

  return { pendingSnapshot, running, error, request, cancel, confirm };
}
