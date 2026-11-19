package com.dimension.codeassistant.apply;

import java.util.ArrayList;
import java.util.List;

/**
 * 基于行级 LCS 的统一 diff，用于前端预览与快照相邻版本对比。
 */
public final class PatchDiffer {

    private PatchDiffer() {
    }

    public static String diff(String oldCode, String newCode) {
        List<String> before = lines(oldCode);
        List<String> after = lines(newCode);
        int[][] lcs = new int[before.size() + 1][after.size() + 1];
        for (int i = before.size() - 1; i >= 0; i--) {
            for (int j = after.size() - 1; j >= 0; j--) {
                lcs[i][j] = before.get(i).equals(after.get(j))
                        ? lcs[i + 1][j + 1] + 1
                        : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }

        StringBuilder diff = new StringBuilder();
        diff.append("@@ -1,").append(before.size()).append(" +1,").append(after.size()).append(" @@\n");
        int i = 0;
        int j = 0;
        while (i < before.size() && j < after.size()) {
            if (before.get(i).equals(after.get(j))) {
                diff.append(' ').append(before.get(i)).append('\n');
                i++;
                j++;
            } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                diff.append('-').append(before.get(i)).append('\n');
                i++;
            } else {
                diff.append('+').append(after.get(j)).append('\n');
                j++;
            }
        }
        while (i < before.size()) {
            diff.append('-').append(before.get(i++)).append('\n');
        }
        while (j < after.size()) {
            diff.append('+').append(after.get(j++)).append('\n');
        }
        return diff.toString();
    }

    private static List<String> lines(String code) {
        if (code == null || code.isEmpty()) {
            return List.of();
        }
        String normalized = code.endsWith("\n") ? code.substring(0, code.length() - 1) : code;
        List<String> lines = new ArrayList<>(List.of(normalized.split("\n", -1)));
        return lines;
    }
}
