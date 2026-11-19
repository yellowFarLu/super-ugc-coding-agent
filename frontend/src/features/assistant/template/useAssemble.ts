import { useState } from "react";
import { assembleTemplate, type AssembleResult } from "../../../api";

export function useAssemble() {
  const [running, setRunning] = useState(false);
  const [result, setResult] = useState<AssembleResult | null>(null);
  const [error, setError] = useState<string | null>(null);

  async function assemble(templateId: string, params: Record<string, string>) {
    setRunning(true);
    setError(null);
    try {
      setResult(await assembleTemplate(templateId, params));
    } catch (ex) {
      setResult(null);
      setError(ex instanceof Error ? ex.message : "装配失败");
    } finally {
      setRunning(false);
    }
  }

  return { running, result, error, assemble };
}
