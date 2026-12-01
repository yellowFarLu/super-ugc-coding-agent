import { fileURLToPath } from "node:url";
import { join } from "node:path";

/** e2e 专用工程夹具目录（真实 editor-host 读写，不经过任何 mock）。 */
export const E2E_PROJECT_DIR = fileURLToPath(new URL("../.e2e-project", import.meta.url));
export const E2E_SCRIPT_PATH = join(E2E_PROJECT_DIR, "script.lua");
export const REAL_PSD = "/Users/huangyuan/Desktop/UGC易次元/未标题-1 拷贝.psd";

/** 与产品一致的示例 Lua：保证编辑器有可选中、可分析的真实代码。 */
export const E2E_SCRIPT = `local hp = 100

function dealDamage(amount)
  hp = hp - amount
  if hp <= 0 then
    print("角色死亡")
  end
  return hp
end

function ShowUI()
  mainPanel.visible = true
end
`;
