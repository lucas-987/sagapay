import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  getAccountReconciliationViolations,
  getBalanceTotalViolations,
  getHalfDoneTransferViolations,
  getNegativeBalanceViolations,
  getPostingTotalViolations,
  getRecipientCreditViolations,
  getRepeatedKeyViolations,
} from './accounting-checks.mjs';

const ALICE = '00000000-0000-4000-a000-000000000001';
const BOB = '00000000-0000-4000-a000-000000000002';
const T1 = '10000000-0000-4000-a000-000000000001';
const T2 = '10000000-0000-4000-a000-000000000002';

const snapshot = (balances) => {
  const totals = {};
  for (const { currency, balance } of Object.values(balances)) {
    totals[currency] = String(Number(totals[currency] ?? 0) + Number(balance));
  }
  return { balances, balanceTotals: totals, postingTotals: {} };
};
const ledger = ({ balances = {}, runPostings = {}, runEffects = {}, activeReservations = [] } = {}) => ({
  balances,
  runPostings,
  runEffects,
  activeReservations,
});
const orchestrator = ({
  duplicates = [],
  completedTransferIds = [],
  completedByRecipient = {},
  intermediate = [],
  releasesDue = [],
} = {}) => ({ duplicates, completedTransferIds, completedByRecipient, intermediate, releasesDue });

describe('getBalanceTotalViolations', () => {
  const opening = snapshot({ [ALICE]: { currency: 'EUR', balance: '100.0000' }, [BOB]: { currency: 'USD', balance: '5.0000' } });

  it('is empty when each currency keeps its total', () => {
    const closing = ledger({
      balances: { [ALICE]: { currency: 'EUR', balance: '90.0000' }, [BOB]: { currency: 'USD', balance: '5.0000' }, other: { currency: 'EUR', balance: '10.0000' } },
    });

    assert.deepEqual(getBalanceTotalViolations(opening, closing), []);
  });

  it('names each currency whose total moved, with both totals', () => {
    const closing = ledger({
      balances: { [ALICE]: { currency: 'EUR', balance: '100.0001' }, [BOB]: { currency: 'USD', balance: '4.0000' } },
    });

    assert.deepEqual(getBalanceTotalViolations(opening, closing), [
      { currency: 'EUR', opening: '100.0000', closing: '100.0001' },
      { currency: 'USD', opening: '5.0000', closing: '4.0000' },
    ]);
  });

  it('names a currency that appears or vanishes', () => {
    const closing = ledger({ balances: { [ALICE]: { currency: 'GBP', balance: '3.0000' } } });

    assert.deepEqual(getBalanceTotalViolations(opening, closing), [
      { currency: 'EUR', opening: '100.0000', closing: '0.0000' },
      { currency: 'GBP', opening: '0.0000', closing: '3.0000' },
      { currency: 'USD', opening: '5.0000', closing: '0.0000' },
    ]);
  });
});

describe('getPostingTotalViolations', () => {
  const posting = (currency, debit, credit) => ({ currency, debit, credit, creditCount: 1 });

  it('is empty when credits equal debits in each currency, across accounts', () => {
    const closing = ledger({
      runPostings: {
        [ALICE]: posting('EUR', '10.0000', '0.0000'),
        [BOB]: posting('EUR', '0.0000', '10.0000'),
      },
    });

    assert.deepEqual(getPostingTotalViolations(closing), []);
  });

  it('is empty when the run posted nothing', () => {
    assert.deepEqual(getPostingTotalViolations(ledger()), []);
  });

  it('names the currency whose credits differ from its debits', () => {
    const closing = ledger({
      runPostings: {
        [ALICE]: posting('EUR', '10.0000', '0.0000'),
        [BOB]: posting('EUR', '0.0000', '12.5000'),
      },
    });

    assert.deepEqual(getPostingTotalViolations(closing), [{ currency: 'EUR', debit: '10.0000', credit: '12.5000' }]);
  });
});

describe('getAccountReconciliationViolations', () => {
  const opening = snapshot({ [ALICE]: { currency: 'EUR', balance: '100.0000' }, [BOB]: { currency: 'EUR', balance: '50.0000' } });

  it('is empty when each balance is its opening plus its net credits and debits', () => {
    const closing = ledger({
      balances: { [ALICE]: { currency: 'EUR', balance: '90.0000' }, [BOB]: { currency: 'EUR', balance: '60.0000' } },
      runPostings: {
        [ALICE]: { currency: 'EUR', debit: '10.0000', credit: '0.0000', creditCount: 0 },
        [BOB]: { currency: 'EUR', debit: '0.0000', credit: '10.0000', creditCount: 1 },
      },
    });

    assert.deepEqual(getAccountReconciliationViolations(opening, closing), []);
  });

  it('names an account whose balance moved without a posting, and one a posting did not move', () => {
    const closing = ledger({
      balances: { [ALICE]: { currency: 'EUR', balance: '95.0000' }, [BOB]: { currency: 'EUR', balance: '50.0000' } },
      runPostings: { [BOB]: { currency: 'EUR', debit: '0.0000', credit: '3.0000', creditCount: 1 } },
    });

    assert.deepEqual(getAccountReconciliationViolations(opening, closing), [
      { accountId: ALICE, opening: '100.0000', credit: '0.0000', debit: '0.0000', expected: '100.0000', closing: '95.0000' },
      { accountId: BOB, opening: '50.0000', credit: '3.0000', debit: '0.0000', expected: '53.0000', closing: '50.0000' },
    ]);
  });

  it('names an account missing from the closing state or from the snapshot', () => {
    const closing = ledger({ balances: { [BOB]: { currency: 'EUR', balance: '50.0000' }, extra: { currency: 'EUR', balance: '1.0000' } } });

    assert.deepEqual(getAccountReconciliationViolations(opening, closing), [
      { accountId: ALICE, opening: '100.0000', credit: '0.0000', debit: '0.0000', expected: '100.0000', closing: null },
      { accountId: 'extra', opening: null, credit: '0.0000', debit: '0.0000', expected: '0.0000', closing: '1.0000' },
    ]);
  });
});

describe('getHalfDoneTransferViolations', () => {
  it('is empty when every transfer ended and nothing is held or due', () => {
    assert.deepEqual(getHalfDoneTransferViolations(orchestrator(), ledger()), []);
  });

  it('names each transfer in an intermediate state, each release still due and each active reservation', () => {
    const state = orchestrator({
      intermediate: [{ id: T1, status: 'CLEARED' }],
      releasesDue: [{ id: T2, status: 'FAILED' }],
    });
    const closing = ledger({
      activeReservations: [{ id: 'r1', transferId: T1, accountId: ALICE, amount: '5.0000' }],
    });

    assert.deepEqual(getHalfDoneTransferViolations(state, closing), [
      { reason: 'INTERMEDIATE_TRANSFER', transferId: T1, status: 'CLEARED' },
      { reason: 'RELEASE_DUE', transferId: T2, status: 'FAILED' },
      { reason: 'ACTIVE_RESERVATION', transferId: T1, reservationId: 'r1', accountId: ALICE, amount: '5.0000' },
    ]);
  });
});

describe('getRepeatedKeyViolations', () => {
  it('is empty when a completed transfer has one effect and a failed one has none', () => {
    const state = orchestrator({ completedTransferIds: [T1] });

    assert.deepEqual(getRepeatedKeyViolations(state, ledger({ runEffects: { [T1]: 1 } })), []);
  });

  it('names a sender and key that has several transfers', () => {
    const state = orchestrator({ duplicates: [{ senderId: ALICE, idempotencyKey: 'k', transferIds: [T1, T2] }] });

    assert.deepEqual(getRepeatedKeyViolations(state, ledger()), [
      { reason: 'SEVERAL_TRANSFERS', senderId: ALICE, idempotencyKey: 'k', transferIds: [T1, T2] },
    ]);
  });

  it('names a transfer with more than one accounting effect, completed or not, once', () => {
    const state = orchestrator({ completedTransferIds: [T1] });
    const closing = ledger({ runEffects: { [T1]: 2, [T2]: 3 } });

    assert.deepEqual(getRepeatedKeyViolations(state, closing), [
      { reason: 'SEVERAL_EFFECTS', transferId: T1, effects: 2 },
      { reason: 'SEVERAL_EFFECTS', transferId: T2, effects: 3 },
    ]);
  });

  it('names a completed transfer without effect', () => {
    const state = orchestrator({ completedTransferIds: [T1] });

    assert.deepEqual(getRepeatedKeyViolations(state, ledger()), [{ reason: 'COMPLETED_WITHOUT_EFFECT', transferId: T1 }]);
  });
});

describe('getNegativeBalanceViolations', () => {
  it('names each account below zero and not an account at zero', () => {
    const closing = ledger({
      balances: {
        [ALICE]: { currency: 'EUR', balance: '-0.0001' },
        [BOB]: { currency: 'EUR', balance: '0.0000' },
        other: { currency: 'EUR', balance: '-3.0000' },
      },
    });

    assert.deepEqual(getNegativeBalanceViolations(closing), [
      { accountId: ALICE, balance: '-0.0001' },
      { accountId: 'other', balance: '-3.0000' },
    ]);
  });
});

describe('getRecipientCreditViolations', () => {
  it('is empty when each recipient is credited once for each completed transfer it received', () => {
    const state = orchestrator({ completedByRecipient: { [BOB]: 2 } });
    const closing = ledger({ runPostings: { [BOB]: { currency: 'EUR', debit: '0.0000', credit: '3.0000', creditCount: 2 } } });

    assert.deepEqual(getRecipientCreditViolations(state, closing), []);
  });

  it('names a recipient credited more, fewer or without a completed transfer', () => {
    const state = orchestrator({ completedByRecipient: { [BOB]: 2, other: 1 } });
    const closing = ledger({
      runPostings: {
        [BOB]: { currency: 'EUR', debit: '0.0000', credit: '3.0000', creditCount: 3 },
        [ALICE]: { currency: 'EUR', debit: '0.0000', credit: '1.0000', creditCount: 1 },
      },
    });

    assert.deepEqual(getRecipientCreditViolations(state, closing), [
      { accountId: ALICE, completed: 0, credited: 1 },
      { accountId: BOB, completed: 2, credited: 3 },
      { accountId: 'other', completed: 1, credited: 0 },
    ]);
  });
});
