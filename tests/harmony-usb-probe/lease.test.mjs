import test from 'node:test';
import assert from 'node:assert/strict';
import { ReceiverLease } from './entry/src/main/ets/pages/ReceiverLease.ts';

function fixture(fail, failRelease = false, closeFailures = 0) {
  const calls = [];
  const lease = new ReceiverLease({
    claim(i) { calls.push('claim ' + i); return i === fail ? -1 : 0; },
    release(i) { calls.push('release ' + i); if (failRelease && i === 1) throw Error('release failed'); return 0; },
    close() { calls.push('close'); return closeFailures-- > 0 ? -1 : 0; }
  });
  return { lease, calls };
}

test('claim both interfaces, release in reverse order only once', () => {
  const { lease, calls } = fixture();
  lease.acquire([0,1]);
  assert.equal(lease.release(), '');
  assert.equal(lease.release(), '');
  assert.deepEqual(calls, ['claim 0','claim 1','release 1','release 0','close']);
});

for (const i of [0,1]) {
  test('roll back after failed claim on interface ' + i, () => {
    const { lease, calls } = fixture(i);
    assert.throws(() => lease.acquire([0,1]));
    assert.equal(lease.isClosed(), true);
    assert.deepEqual(calls, i === 0 ? ['claim 0','close'] : ['claim 0','claim 1','release 0','close']);
  });
}

test('keep releasing after errors and retry a failed close', () => {
  const { lease, calls } = fixture(undefined, true, 1);
  lease.acquire([0,1]);
  assert.match(lease.release(), /release failed/);
  assert.equal(lease.isClosed(), false);
  lease.release();
  assert.equal(lease.isClosed(), true);
  assert.deepEqual(calls, ['claim 0','claim 1','release 1','release 0','close','release 1','close']);
});
