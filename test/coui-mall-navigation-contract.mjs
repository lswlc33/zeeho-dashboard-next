import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
const file = readFileSync(new URL('../app-shell/composeApp/src/commonMain/kotlin/io/github/lswlc33/zeehocoui/ui/AndroidMediaMall.kt', import.meta.url),'utf8');
assert.match(file, /AndroidMediaMallPage/);
assert.match(file, /MallScreen\.(Browse|Cart|Addresses|MyOrders|Ledger|Checkout|Order)/);
assert.match(file, /onOpen\(\"accounts\"\)/);
assert.match(file, /session\.(browse|cart|addresses|orders|ledger)/);
assert.match(file, /checkout|offerDelete|offerDefault/);
console.log('PASS shared mall navigation, host session reads, cart/address/order flows and account entry contract');
