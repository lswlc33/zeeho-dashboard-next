// Offline vectors plus a native packet-boundary regression where the Swift interpreter is available.
import {spawnSync} from 'node:child_process';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import {dirname,resolve} from 'node:path';
const root=resolve(dirname(fileURLToPath(import.meta.url)),'..');
const source=readFileSync(resolve(root,'ZeehoCouiApp/Cast/CastWire.swift'),'utf8');
const project=readFileSync(resolve(root,'ZeehoCouiApp.xcodeproj/project.pbxproj'),'utf8');
for(const token of ['encodeControlFrame','decodeControlFrame','encodeMediaFrame','decodeMediaFrame','encodeFramePacket','decodeFramePacket','CaptureConfig','encoderReply','controlMax = 262_144','mediaBodyMax = 65_535','maxFrameBytes = 32 * 1024 * 1024','length ^ type','extended && !payload.isEmpty','body[29] != 0','readI32LE','appendI32LE']) assert.ok(source.includes(token),`missing Swift protocol implementation: ${token}`);
assert.ok(project.includes('CastWire.swift')); assert.ok(project.includes('E50000000000000000000002 /* CastWire.swift in Sources */')); assert.ok(project.includes('B1000000000000000000000F, E50000000000000000000001 /* CastWire.swift */')); 
const i32=(b,o,n)=>b.writeInt32LE(n,o);
const control=Buffer.alloc(23);i32(control,0,0x10);i32(control,4,23);i32(control,8,23^0x10);i32(control,12,0x12345678);Buffer.from('{"x":1}').copy(control,16);
assert.equal(control.toString('hex'),'100000001700000007000000785634127b2278223a317d');
const media=Buffer.from('1100090021436587020000002003e00101','hex'); assert.equal(media.length,17);
const idr=Buffer.from([0,0,0,1,0x65,42]);const raw=Buffer.alloc(14);i32(raw,0,10);i32(raw,4,9);idr.copy(raw,8);assert.equal(raw.toString('hex'),'0a0000000900000000000001652a');
const config=Buffer.alloc(30);config.writeUInt16LE(800,0);config.writeUInt16LE(480,2);i32(config,4,30);i32(config,8,0);i32(config,20,2097152);config[29]=1;assert.equal(config.readUInt16LE(0),800);assert.equal(config.readUInt16LE(2),480);assert.equal(config.readInt32LE(20),2097152);
const ack=Buffer.alloc(9);i32(ack,0,2);ack.writeUInt16LE(800,4);ack.writeUInt16LE(480,6);ack[8]=1;assert.equal(ack.toString('hex'),'020000002003e00101');
assert.match(source,/while bytes.endIndex - start >= header[\s\S]*start \+= size[\s\S]*return Data\(bytes\[start\.\.\.\]\)/);
const cases = [
  "for control in [true, false] {",
  "    let packet: Data",
  "    if control {",
  "        packet = try CastWire.ControlFrame(type: 16, body: Data([7, 8, 9])).encoded()",
  "    } else {",
  "        packet = try CastWire.MediaFrame(command: CastWire.cmdPullFrame, serial: 1, body: Data([7, 8, 9])).encoded()",
  "    }",
  "    let bytes = packet + packet + packet",
  "    for split in 0...bytes.count {",
  "        var packets: [Data] = []",
  "        let rest = try CastWire.drain(bytes.prefix(split), control: control) { packets.append($0) }",
  "        precondition(rest.count == split % packet.count)",
  "        let end = try CastWire.drain(rest + bytes.dropFirst(split), control: control) { packets.append($0) }",
  "        precondition(end.isEmpty && packets == [packet, packet, packet])",
  "    }",
  "}",
  "do {",
  "    _ = try CastWire.drain(Data(repeating: 0, count: 16), control: true) { _ in fatalError() }",
  "    fatalError(\"invalid control size accepted\")",
  "} catch CastWire.CodecError.invalidControlLength(0) {}",
].join('\n');
const swift = spawnSync('swift', ['-'], { input: source + '\n' + cases, encoding: 'utf8' });
const skipped = swift.error?.code === 'ENOENT';
if (!skipped) assert.equal(swift.status, 0, swift.stderr || String(swift.error));
console.log(JSON.stringify({ok:true, vectors:5, swiftPacketBoundaries:skipped ? 'skipped: no swift' : 'passed', scope:'No Xcode or network execution'}));
