// Compatibility entry point for the superseded message-sheet contract.
// The account-scoped inbox contract now covers sheet, paging, unread and read-all behavior.
import { spawnSync } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const runner = path.join(root, 'test', 'coui-message-inbox-contract.mjs');
const result = spawnSync(process.execPath, [runner], { cwd: root, encoding: 'utf8', stdio: 'inherit' });
if (result.error) throw result.error;
process.exit(result.status ?? 1);
