// Compile the real route policy only; no Gradle, Android, device or network access.
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
import { sharedRouteSource, sharedRouteStubs } from './coui-shared-route-harness.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const contract = compileKotlinOffline({
  sources: [
    sharedRouteSource,
    path.join(root, 'app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/CouiRoutePolicy.kt'),
    path.join(root, 'test/CouiMediaRouteRegression.kt'),
  ],
  generated: sharedRouteStubs,
  mainClass: 'io.github.lswlc33.zeehowebnext.CouiMediaRouteRegressionKt',
  prefix: 'coui-media-route-',
});
try {
  process.stdout.write(contract.run());
} finally {
  contract.dispose();
}
