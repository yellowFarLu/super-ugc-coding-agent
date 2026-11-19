import { useState } from "react";
import { ApplyError, applyPatch, type ApplyResponse, type CodePatch } from "../../../api";

export type ApplyState = {
  pending: boolean;
  result: ApplyResponse | null;
  error: ApplyError | null;
};

export function useApplyPatch() {
  const [state, setState] = useState<ApplyState>({ pending: false, result: null, error: null });

  async function apply(patch: CodePatch): Promise<ApplyResponse | null> {
    setState({ pending: true, result: null, error: null });
    try {
      const result = await applyPatch(patch, true);
      setState({ pending: false, result, error: null });
      return result;
    } catch (error) {
      const applyError = error instanceof ApplyError ? error : new ApplyError("APPLY_FAILED", []);
      setState({ pending: false, result: null, error: applyError });
      return null;
    }
  }

  return { ...state, apply };
}
