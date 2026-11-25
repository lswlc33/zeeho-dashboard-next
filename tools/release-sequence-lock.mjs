// 签名序列专用票据锁：固定命名空间永不删，独立 claim 路径永不复用，避免恢复/释放的 ABA 窗口。
import * as fs from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { hostname } from 'node:os';
import { randomUUID } from 'node:crypto';
import { spawnSync } from 'node:child_process';

const MAX_CLAIMS = 64;
const tokenPattern = /^[0-9a-f-]{36}$/;
let selfIdentity;
const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
export function processIdentity(pid) {
  try { process.kill(pid, 0); }
  catch (error) { if (error.code === 'ESRCH') return null; throw new Error('Cannot verify sequence lock owner'); }
  if (process.platform === 'linux') {
    try {
      const stat = fs.readFileSync(`/proc/${pid}/stat`, 'utf8');
      const fields = stat.slice(stat.lastIndexOf(')') + 2).split(' ');
      if (!/^\d+$/.test(fields[19])) throw new Error('Invalid process birth');
      return fs.readFileSync('/proc/sys/kernel/random/boot_id', 'utf8').trim() + ':' + fields[19];
    } catch (error) {
      if (error.code === 'ENOENT') return null;
      throw new Error('Cannot verify sequence lock process birth');
    }
  }
  if (process.platform === 'win32') {
    // 只传公开 PID，不传配置或密码。出生身份最多缓存 250ms，普通轮询先用 kill(0) 探活。
    const result = spawnSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command',
      `$ErrorActionPreference='Stop'; $p=Get-Process -Id ${pid} -ErrorAction SilentlyContinue; if($null -eq $p){'dead'}else{$p.StartTime.ToUniversalTime().Ticks.ToString()}`],
    { encoding: 'utf8', windowsHide: true, timeout: 10000, maxBuffer: 4096 });
    const value = result.stdout?.trim();
    if (!result.error && result.status === 0 && value === 'dead') return null;
    if (result.error || result.status !== 0 || !/^\d+$/.test(value || '')) throw new Error('Cannot verify sequence lock process birth');
    return value;
  }
  throw new Error('Sequence lock requires Windows or Linux process birth identity');
}
function syncDirectory(directory) {
  if (process.platform === 'win32') return;
  const fd = fs.openSync(directory, 'r');
  try { fs.fsyncSync(fd); } finally { fs.closeSync(fd); }
}
function durable(file, value) {
  const fd = fs.openSync(file, 'wx');
  try { fs.writeFileSync(fd, JSON.stringify(value) + '\n'); fs.fsyncSync(fd); } finally { fs.closeSync(fd); }
}
function readClaim(file, token) {
  const info = fs.lstatSync(file);
  if (!info.isFile() || info.isSymbolicLink() || info.size > 2048) throw new Error('Invalid sequence lock claim');
  const owner = JSON.parse(fs.readFileSync(file, 'utf8'));
  if (owner.schema !== 1 || owner.token !== token || !Number.isSafeInteger(owner.pid) || owner.pid < 1
      || typeof owner.host !== 'string' || typeof owner.birth !== 'string' || !owner.birth
      || typeof owner.choosing !== 'boolean' || !Number.isSafeInteger(owner.ticket) || owner.ticket < 0
      || (!owner.choosing && owner.ticket < 1)) throw new Error('Invalid sequence lock owner; preserve recovery evidence');
  return owner;
}
function retire(file) {
  // 被隔离路径只属于已证明结束的 token，不重新查询固定名字，也不递归删除共享命名空间。
  const removed = file + '.retired-' + randomUUID();
  try { fs.renameSync(file, removed); }
  catch (error) { if (error.code === 'ENOENT') return; throw error; }
  syncDirectory(dirname(file));
  try { fs.unlinkSync(removed); }
  catch (error) { if (error.code !== 'ENOENT') throw error; } // 同时 GC 已退役的同 token 是成功清理，不误报释放失败。
}
export function sequenceOwnerLive(owner, identities, { now = Date.now(), birth = processIdentity, probe = process.kill.bind(process) } = {}) {
  if (owner.host !== hostname()) throw new Error('Sequence lock owner belongs to another host; recovery refused');
  try { probe(owner.pid, 0); }
  catch (error) { if (error.code === 'ESRCH') return false; throw new Error('Cannot verify sequence lock owner'); }
  const previous = identities.get(owner.token);
  // 缓存只短暂降低 Windows 查询成本，不能把首次活 owner 的出生身份永久当作当前事实。
  // PID 复用最多延迟一个 250ms 周期；真正回收前必须重新取得不匹配的出生身份。
  if (!previous || process.platform !== 'win32' || now - previous.at >= 250) {
    identities.set(owner.token, { value: owner.pid === process.pid ? selfIdentity : birth(owner.pid), at: now });
  }
  return identities.get(owner.token).value === owner.birth;
}
function claims(directory, identities) {
  const names = fs.readdirSync(directory);
  // 已原子退役的文件不再参与互斥。先有界 GC 再检查活 claim 上限，垃圾多时每次重试仍取得进展。
  let cleaned = 0;
  for (const name of names) {
    const retired = /^([0-9a-f-]{36})\.json\.retired-[0-9a-f-]{36}$/.exec(name);
    if (!retired) continue;
    if (cleaned++ >= 4096) throw new Error('Sequence lock retired cleanup batch complete; retry recovery');
    const file = join(directory, name);
    try { readClaim(file, retired[1]); fs.unlinkSync(file); }
    catch (error) { if (error.code !== 'ENOENT') throw error; }
  }
  const activeNames = names.filter(name => name.endsWith('.json'));
  if (activeNames.length > MAX_CLAIMS * 3) throw new Error('Sequence lock recovery evidence exceeds bounded scan; inspect before retry');
  const result = [];
  for (const name of names) {
    if (/^[0-9a-f-]{36}\.json\.retired-[0-9a-f-]{36}$/.test(name)) continue;
    if (!name.endsWith('.json')) throw new Error('Unknown sequence lock entry');
    const token = name.slice(0, -5);
    if (!tokenPattern.test(token)) throw new Error('Unknown sequence lock entry');
    const file = join(directory, name);
    let owner;
    try { owner = readClaim(file, token); }
    catch (error) { if (error.code === 'ENOENT') continue; throw error; }
    if (!sequenceOwnerLive(owner, identities)) retire(file);
    else result.push(owner);
  }
  if (result.length >= MAX_CLAIMS) throw new Error('Too many concurrent sequence lock owners');
  return result;
}

export async function acquireSequenceLock(sequenceFile, { timeoutMs = 15000, onPhase = () => {} } = {}) {
  const sequence = resolve(sequenceFile), legacy = sequence + '.lock', directory = sequence + '.claims';
  fs.mkdirSync(dirname(sequence), { recursive: true });
  fs.mkdirSync(directory, { recursive: true });
  if (fs.lstatSync(directory).isSymbolicLink()) throw new Error('Sequence lock namespace cannot be a symlink');
  if (fs.existsSync(legacy)) throw new Error('Legacy sequence lock has no verifiable owner; use explicit --recover-sequence-lock --legacy-owner-stopped');
  selfIdentity ??= processIdentity(process.pid);
  if (!selfIdentity) throw new Error('Cannot identify sequence lock process');
  const token = randomUUID(), file = join(directory, token + '.json'), prepared = join(dirname(sequence), '.sequence-owner-' + token);
  let owner = { schema: 1, token, pid: process.pid, host: hostname(), birth: selfIdentity, choosing: true, ticket: 0 };
  const identities = new Map();
  let registered = false;
  const release = () => {
    let current;
    try { current = readClaim(file, token); } catch (error) { if (error.code === 'ENOENT') return; throw error; }
    if (current.pid !== process.pid || current.birth !== selfIdentity || current.token !== token) throw new Error('Sequence lock release owner changed');
    retire(file);
  };
  try {
    claims(directory, identities);
    durable(prepared, owner);
    await onPhase('prepared');
    fs.renameSync(prepared, file); registered = true; syncDirectory(directory);
    await onPhase('registered');
    const peers = claims(directory, identities);
    const highest = Math.max(0, ...peers.map(peer => peer.ticket));
    if (highest >= Number.MAX_SAFE_INTEGER) throw new Error('Sequence lock ticket exhausted');
    owner = { ...owner, choosing: false, ticket: highest + 1 };
    await onPhase('selected');
    const next = join(dirname(sequence), '.sequence-ticket-' + token);
    try { durable(next, owner); fs.renameSync(next, file); syncDirectory(directory); }
    finally { if (fs.existsSync(next)) fs.unlinkSync(next); }
    await onPhase('ticket');
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const waiting = claims(directory, identities).some(peer => peer.token !== token &&
        (peer.choosing || peer.ticket < owner.ticket || (peer.ticket === owner.ticket && peer.token < token)));
      if (!waiting) break;
      if (Date.now() >= deadline) throw new Error('Sequence lock held by live owner; retry after signing completes');
      await delay(25);
    }
    // 旧版工具不会参加票据协议，正常获取始终拒绝遗留旧锁；迁移必须明确停掉旧进程。
    if (fs.existsSync(legacy)) throw new Error('Legacy sequence lock appeared; signing refused');
    await onPhase('acquired');
    return { token, release, sequence };
  } catch (error) { if (registered) release(); throw error; }
  finally { if (fs.existsSync(prepared)) fs.unlinkSync(prepared); }
}

export async function recoverSequenceLock(sequenceFile, { legacyOwnerStopped = false } = {}) {
  const sequence = resolve(sequenceFile), legacy = sequence + '.lock';
  if (fs.existsSync(legacy)) {
    if (!legacyOwnerStopped) throw new Error('Legacy owner cannot be verified; explicitly confirm all legacy signing processes stopped');
    const info = fs.lstatSync(legacy);
    if (!info.isFile() || info.isSymbolicLink() || info.size !== 0) throw new Error('Unknown legacy sequence lock; preserve evidence');
    // 只处理老版本已知空文件。先隔离，不删检查点；用户确认是唯一的旧进程停止证据。
    fs.renameSync(legacy, legacy + '.legacy-' + randomUUID());
    syncDirectory(dirname(sequence));
  }
  const held = await acquireSequenceLock(sequence);
  held.release();
}

export function reserveSequenceCheckpoint(held, checkpoint) {
  if (!held || !Number.isSafeInteger(checkpoint.sequence) || checkpoint.sequence < 1) throw new Error('Invalid sequence reservation');
  const directory = held.sequence + '.claims';
  const owner = readClaim(join(directory, held.token + '.json'), held.token);
  if (owner.pid !== process.pid || owner.birth !== selfIdentity || owner.choosing) throw new Error('Sequence reservation requires owned lock');
  const previous = fs.existsSync(held.sequence) ? JSON.parse(fs.readFileSync(held.sequence, 'utf8')) : null;
  if (previous && (!Number.isSafeInteger(previous.sequence) || checkpoint.sequence <= previous.sequence)) throw new Error('Sequence reservation rollback/reuse');
  // 文件与目录同步成功后才允许签名；失败烧号，不回滚已有高水位。
  const next = held.sequence + '.next-' + held.token;
  try { durable(next, checkpoint); fs.renameSync(next, held.sequence); syncDirectory(dirname(held.sequence)); }
  finally { if (fs.existsSync(next)) fs.unlinkSync(next); }
}
