import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { createSubmissionPlanner } from './plan.mjs';

const ACCOUNTS = Array.from({ length: 10 }, (_, index) => `account-${index}`);

const planner = (overrides = {}) =>
  createSubmissionPlanner({
    seed: 1,
    accounts: ACCOUNTS,
    hotShare: 0.2,
    exponent: 1,
    duplicateShare: 0.05,
    currency: 'EUR',
    amounts: ['1.00', '2.50', '10.00'],
    ...overrides,
  });

const sequence = (plan, count) => Array.from({ length: count }, (_, index) => plan(index));

describe('createSubmissionPlanner', () => {
  it('plans the same sequence of submissions for the same seed', () => {
    assert.deepEqual(sequence(planner().planAt, 500), sequence(planner().planAt, 500));
  });

  it('plans another sequence for another seed', () => {
    assert.notDeepEqual(sequence(planner({ seed: 2 }).planAt, 50), sequence(planner().planAt, 50));
  });

  it('plans a submission from the index alone, whatever was planned before', () => {
    const plan = planner().planAt;
    const inOrder = sequence(plan, 100);

    assert.deepEqual(plan(57), inOrder[57]);
    assert.deepEqual(planner().planAt(57), inOrder[57]);
  });

  it('plans a transfer of the currency between two different accounts, with a UUID key and a listed amount', () => {
    for (const submission of sequence(planner({ duplicateShare: 0 }).planAt, 300)) {
      assert.ok(ACCOUNTS.includes(submission.senderId));
      assert.ok(ACCOUNTS.includes(submission.recipientId));
      assert.notEqual(submission.senderId, submission.recipientId);
      assert.match(submission.idempotencyKey, /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
      assert.equal(submission.amount.currency, 'EUR');
      assert.ok(['1.00', '2.50', '10.00'].includes(submission.amount.amount));
    }
  });

  it('gives each original submission its own key', () => {
    const keys = sequence(planner({ duplicateShare: 0 }).planAt, 300).map((submission) => submission.idempotencyKey);

    assert.equal(new Set(keys).size, 300);
  });

  it('sends the hot account the configured share of the originals of the other senders, within the sampling of a seed', () => {
    const originals = sequence(planner({ duplicateShare: 0, hotShare: 0.3 }).planAt, 4000).filter(
      (submission) => submission.senderId !== 'account-0',
    );

    assert.equal(originals.length, 3610);
    assert.equal(originals.filter((submission) => submission.recipientId === 'account-0').length, 1092);
  });

  it('repeats the previous submission whole, with its sender, payload and key, when the share is 1', () => {
    const plan = planner({ duplicateShare: 1 }).planAt;
    const original = plan(0);

    assert.deepEqual(original.duplicateOf, null);
    assert.deepEqual(plan(1), { ...original, index: 1, duplicateOf: 0 });
    assert.deepEqual(plan(2), { ...original, index: 2, duplicateOf: 0 });
  });

  it('plans no duplicate when the share is 0, nor for the first submission', () => {
    assert.ok(sequence(planner({ duplicateShare: 0 }).planAt, 500).every((s) => s.duplicateOf === null));
    assert.equal(planner({ duplicateShare: 1 }).planAt(0).duplicateOf, null);
  });

  it('plans the duplicates of a seed at the configured share, each repeating an original', () => {
    const submissions = sequence(planner().planAt, 20000);
    const duplicates = submissions.filter((submission) => submission.duplicateOf !== null);

    assert.equal(duplicates.length, 1008);
    for (const duplicate of duplicates) {
      const original = submissions[duplicate.duplicateOf];
      assert.equal(original.duplicateOf, null);
      assert.deepEqual({ ...duplicate, index: original.index, duplicateOf: null }, original);
    }
  });
});


