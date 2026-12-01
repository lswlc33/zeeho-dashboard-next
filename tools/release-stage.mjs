// APK、清单与检查点作为一次本地移交；调用方须持有检查点锁和产物目录锁。
import * as fs from 'node:fs';
import path from 'node:path';
import {createHash} from 'node:crypto';

const hash = bytes => createHash('sha256').update(bytes).digest('hex');
const digest = file => fs.existsSync(file) ? hash(fs.readFileSync(file)) : null;
const journalPath = checkpoint => checkpoint + '.stage-transaction.json';
const outputJournalPath = artifacts => path.join(artifacts, '.state/android-stage-transaction.json');
const targets = (artifacts, checkpoint) => [path.join(artifacts, 'app/zhbnext.apk'), path.join(artifacts, 'app/version3.json'), checkpoint];
const sidecar = (file, token, suffix) => file + '.stage-' + token + suffix;
function syncDirectory(directory) {
  if (process.platform === 'win32') return;
  const fd = fs.openSync(directory, 'r');
  try { fs.fsyncSync(fd); } finally { fs.closeSync(fd); }
}
function durable(file, bytes) {
  const fd = fs.openSync(file, 'wx');
  try { fs.writeFileSync(fd, bytes); fs.fsyncSync(fd); } finally { fs.closeSync(fd); }
}
function remove(file) {
  try { fs.unlinkSync(file); } catch (error) { if (error.code !== 'ENOENT') throw error; }
}
export function assertNoStageTransaction(checkpoint, artifacts) {
  if (fs.existsSync(journalPath(checkpoint)) || (artifacts && fs.existsSync(outputJournalPath(artifacts)))) throw Error('存在未完成的移交事务；请使用原产物目录运行 stage 恢复后再继续');
}
function removeOrWarn(file) {
  try { remove(file); } catch (error) { console.warn('文件事务已结束；临时材料清理失败：' + error.message); }
}
function cleanup(record, journal) {
  // 先清 journal：恢复过程中崩溃仍可重放；清理备份中断只留下不会被复用的文件。
  remove(journal); syncDirectory(path.dirname(journal));
  const outputJournal = outputJournalPath(record.artifacts);
  remove(outputJournal); syncDirectory(path.dirname(outputJournal));
  for (const entry of record.entries) {
    removeOrWarn(sidecar(entry.file, record.token, '.next'));
    removeOrWarn(sidecar(entry.file, record.token, '.bak'));
    removeOrWarn(sidecar(entry.file, record.token, '.restore'));
  }
}
export function recoverStageTransaction(checkpoint, artifacts) {
  const journal = journalPath(checkpoint), outputJournal = outputJournalPath(artifacts);
  const pending = fs.existsSync(outputJournal) ? outputJournal : journal;
  if (!fs.existsSync(pending)) return;
  const record = JSON.parse(fs.readFileSync(pending, 'utf8'));
  if (pending !== journal && fs.existsSync(journal) && !fs.readFileSync(journal).equals(fs.readFileSync(pending))) throw Error('移交事务副本不一致；保留现场');
  const files = targets(artifacts, checkpoint);
  if (record.schema !== 1 || !/^[0-9a-f-]{36}$/.test(record.token || '') || record.artifacts !== artifacts
      || !Array.isArray(record.entries) || record.entries.length !== files.length
      || record.entries.some((entry, i) => entry.file !== files[i] || !/^[0-9a-f]{64}$/.test(entry.after || '')
        || (entry.before !== null && !/^[0-9a-f]{64}$/.test(entry.before || '')))) {
    throw Error('移交事务记录无效或产物目录已改变；保留现场，不能继续发布');
  }
  const state = record.entries.at(-1);
  // 检查点最后替换；若已是 staged，三份文件必须全部匹配，不能回滚已完成移交。
  if (digest(checkpoint) === state.after) {
    if (record.entries.some(entry => digest(entry.file) !== entry.after)) throw Error('已提交移交的产物不一致；保留事务现场');
    try { cleanup(record, journal); }
    catch (error) { console.warn('移交已提交；事务记录清理失败，下次 stage 将继续清理：' + error.message); }
    return true;
  }
  if (digest(checkpoint) !== state.before) throw Error('移交期间检查点被外部修改；保留事务现场');
  // 先验证所有恢复材料，再回滚。备份不消耗，恢复中断后可以再次执行。
  for (const entry of record.entries) {
    if (entry.before !== null && digest(sidecar(entry.file, record.token, '.bak')) !== entry.before) throw Error('移交恢复备份不完整；保留事务现场');
    const current = digest(entry.file);
    if (current !== entry.before && current !== entry.after) throw Error('移交期间产物被外部修改；保留事务现场');
  }
  for (const entry of record.entries) {
    if (digest(entry.file) === entry.before) continue;
    if (entry.before === null) remove(entry.file);
    else {
      const restore = sidecar(entry.file, record.token, '.restore');
      remove(restore);
      durable(restore, fs.readFileSync(sidecar(entry.file, record.token, '.bak')));
      fs.renameSync(restore, entry.file);
    }
    syncDirectory(path.dirname(entry.file));
  }
  cleanup(record, journal);
}
export function stageReleaseFiles({artifacts, checkpoint, apkBytes, metadata, stagedCheckpoint, token}) {
  const files = targets(artifacts, checkpoint), journal = journalPath(checkpoint);
  assertNoStageTransaction(checkpoint, artifacts);
  const bytes = [apkBytes, Buffer.from(JSON.stringify(metadata) + String.fromCharCode(10)), Buffer.from(JSON.stringify(stagedCheckpoint) + String.fromCharCode(10))];
  const record = {schema: 1, token, artifacts, entries: files.map((file, i) => ({file, before: digest(file), after: hash(bytes[i])}))};
  const preparedJournal = journal + '.next-' + token;
  const outputJournal = outputJournalPath(artifacts), preparedOutputJournal = outputJournal + '.next-' + token;
  let recorded = false;
  try {
    for (const [i, entry] of record.entries.entries()) {
      fs.mkdirSync(path.dirname(entry.file), {recursive: true});
      if (entry.before !== null) durable(sidecar(entry.file, token, '.bak'), fs.readFileSync(entry.file));
      durable(sidecar(entry.file, token, '.next'), bytes[i]);
      syncDirectory(path.dirname(entry.file));
    }
    // 目录记录先发布：即使检查点副本尚未写入，其他检查点也不能绕过恢复。
    fs.mkdirSync(path.dirname(outputJournal), {recursive: true});
    durable(preparedOutputJournal, JSON.stringify(record) + String.fromCharCode(10));
    fs.renameSync(preparedOutputJournal, outputJournal); recorded = true; syncDirectory(path.dirname(outputJournal));
    durable(preparedJournal, JSON.stringify(record) + String.fromCharCode(10));
    fs.renameSync(preparedJournal, journal); syncDirectory(path.dirname(journal));
    for (const entry of record.entries) {
      fs.renameSync(sidecar(entry.file, token, '.next'), entry.file);
      syncDirectory(path.dirname(entry.file));
    }
  } catch (error) {
    if (recorded) {
      try {
        if (recoverStageTransaction(checkpoint, artifacts)) {
          console.warn('移交已提交；提交后检查出现异常：' + error.message);
          return;
        }
      }
      catch (recoveryError) { throw new AggregateError([error, recoveryError], '移交失败且自动恢复未完成；保留事务记录与备份，修复文件访问后重试 stage'); }
    }
    throw error;
  } finally {
    removeOrWarn(preparedOutputJournal);
    removeOrWarn(preparedJournal);
    if (!recorded) {
      for (const entry of record.entries) {
        removeOrWarn(sidecar(entry.file, token, '.next'));
        removeOrWarn(sidecar(entry.file, token, '.bak'));
      }
    }
  }
  try { cleanup(record, journal); }
  catch (error) { console.warn('移交已提交；事务记录清理失败，下次 stage 将继续清理：' + error.message); }
}
