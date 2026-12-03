// Offline synthetic replay; no account, radio, or vehicle data.
import { readFileSync } from 'node:fs';
import { compileKotlinOffline } from './coui-offline-kotlin-runner.mjs';
import json from './CouiMigrationJsonStubs.mjs';
import boundaries from './coui-sound-session-boundaries.mjs';
import logging from './coui-ble-log-boundaries.mjs';
const root='app-shell/webnext/src/main/java/io/github/lswlc33/zeehowebnext/';
const javaSources={...json,...boundaries,...logging};
for(const file of ['BleLogMetadata.java','CouiControllerProtocol.java'])
  javaSources['io/github/lswlc33/zeehowebnext/'+file]=readFileSync(root+file,'utf8');
const contract=compileKotlinOffline({
 sources:[root+'CouiSoundSession.kt',root+'CouiSoundFrame.kt',root+'CouiSoundWriteProgress.kt','test/CouiSoundSessionRegression.kt'],
 javaSources, mainClass:'io.github.lswlc33.zeehowebnext.CouiSoundSessionRegressionKt',
});
try { console.log(contract.run(process.argv.slice(2))); } finally { contract.dispose(); }
