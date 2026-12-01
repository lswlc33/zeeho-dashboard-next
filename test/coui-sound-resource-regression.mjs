import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const production = path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext');
const contract = compileKotlinOffline({
  sources: [path.join(production, 'CouiSoundResource.kt'), path.join(production, 'CouiSoundFrame.kt'),
    path.join(root, 'test/CouiSoundResourceRegression.kt')],
  mainClass: 'io.github.lswlc33.zeehowebnext.CouiSoundResourceRegressionKt',
  prefix: 'coui-sound-resource-',
});
try { process.stdout.write(contract.run()); } finally { contract.dispose(); }
