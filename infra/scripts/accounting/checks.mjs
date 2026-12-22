import { formatAmountUnits, parseAmountUnits } from './amount-units.mjs';

// Each function compares what the databases hold after a run (the facts read by accounting-facts.mjs)
// with the opening snapshot, and returns the accounts, currencies or transfers that break its
// invariant: an empty list means the invariant holds.

const ZERO = 0n;

const REASONS = Object.freeze({
  intermediateTransfer: 'INTERMEDIATE_TRANSFER',
  releaseDue: 'RELEASE_DUE',
  activeReservation: 'ACTIVE_RESERVATION',
  severalTransfers: 'SEVERAL_TRANSFERS',
  severalEffects: 'SEVERAL_EFFECTS',
  completedWithoutEffect: 'COMPLETED_WITHOUT_EFFECT',
});

// Keys are unique wherever this sorts, so two keys are never equal.
const compareText = (left, right) => (left < right ? -1 : 1);

const sortedKeys = (record) => Object.keys(record).sort(compareText);

const sumByCurrency = (entries) => {
  const totals = new Map();
  for (const { currency, units } of entries) {
    totals.set(currency, (totals.get(currency) ?? ZERO) + units);
  }
  return totals;
};

export const getBalanceTotalViolations = (snapshot, ledger) => {
  const opening = new Map(Object.entries(snapshot.balanceTotals).map(([currency, total]) => [currency, parseAmountUnits(total)]));
  const closing = sumByCurrency(
    Object.values(ledger.balances).map(({ currency, balance }) => ({ currency, units: parseAmountUnits(balance) })),
  );
  return [...new Set([...opening.keys(), ...closing.keys()])]
    .sort(compareText)
    .map((currency) => ({ currency, opening: opening.get(currency) ?? ZERO, closing: closing.get(currency) ?? ZERO }))
    .filter(({ opening: before, closing: after }) => before !== after)
    .map(({ currency, opening: before, closing: after }) => ({
      currency,
      opening: formatAmountUnits(before),
      closing: formatAmountUnits(after),
    }));
};

export const getPostingTotalViolations = (ledger) => {
  const debits = sumByCurrency(
    Object.values(ledger.runPostings).map(({ currency, debit }) => ({ currency, units: parseAmountUnits(debit) })),
  );
  const credits = sumByCurrency(
    Object.values(ledger.runPostings).map(({ currency, credit }) => ({ currency, units: parseAmountUnits(credit) })),
  );
  return [...debits.keys()]
    .sort(compareText)
    .filter((currency) => debits.get(currency) !== credits.get(currency))
    .map((currency) => ({
      currency,
      debit: formatAmountUnits(debits.get(currency)),
      credit: formatAmountUnits(credits.get(currency)),
    }));
};

export const getAccountReconciliationViolations = (snapshot, ledger) => {
  const accountIds = [...new Set([...Object.keys(snapshot.balances), ...Object.keys(ledger.balances)])].sort(compareText);
  return accountIds.flatMap((accountId) => {
    const opening = snapshot.balances[accountId]?.balance;
    const closing = ledger.balances[accountId]?.balance;
    const posting = ledger.runPostings[accountId];
    const credit = parseAmountUnits(posting?.credit ?? '0');
    const debit = parseAmountUnits(posting?.debit ?? '0');
    const expected = parseAmountUnits(opening ?? '0') + credit - debit;
    if (closing !== undefined && parseAmountUnits(closing) === expected) {
      return [];
    }
    return [
      {
        accountId,
        opening: opening === undefined ? null : formatAmountUnits(parseAmountUnits(opening)),
        credit: formatAmountUnits(credit),
        debit: formatAmountUnits(debit),
        expected: formatAmountUnits(expected),
        closing: closing === undefined ? null : formatAmountUnits(parseAmountUnits(closing)),
      },
    ];
  });
};

export const getHalfDoneTransferViolations = (orchestrator, ledger) => [
  ...orchestrator.intermediate.map(({ id, status }) => ({ reason: REASONS.intermediateTransfer, transferId: id, status })),
  ...orchestrator.releasesDue.map(({ id, status }) => ({ reason: REASONS.releaseDue, transferId: id, status })),
  ...ledger.activeReservations.map(({ id, transferId, accountId, amount }) => ({
    reason: REASONS.activeReservation,
    transferId,
    reservationId: id,
    accountId,
    amount,
  })),
];

export const getRepeatedKeyViolations = (orchestrator, ledger) => {
  const withSeveralEffects = Object.entries(ledger.runEffects)
    .filter(([, effects]) => effects > 1)
    .sort(([left], [right]) => compareText(left, right))
    .map(([transferId, effects]) => ({ reason: REASONS.severalEffects, transferId, effects }));
  const withoutEffect = orchestrator.completedTransferIds
    .filter((transferId) => (ledger.runEffects[transferId] ?? 0) === 0)
    .map((transferId) => ({ reason: REASONS.completedWithoutEffect, transferId }));
  return [
    ...orchestrator.duplicates.map(({ senderId, idempotencyKey, transferIds }) => ({
      reason: REASONS.severalTransfers,
      senderId,
      idempotencyKey,
      transferIds,
    })),
    ...withSeveralEffects,
    ...withoutEffect,
  ];
};

export const getNegativeBalanceViolations = (ledger) =>
  sortedKeys(ledger.balances)
    .filter((accountId) => parseAmountUnits(ledger.balances[accountId].balance) < ZERO)
    .map((accountId) => ({ accountId, balance: formatAmountUnits(parseAmountUnits(ledger.balances[accountId].balance)) }));

export const getRecipientCreditViolations = (orchestrator, ledger) =>
  [...new Set([...Object.keys(orchestrator.completedByRecipient), ...Object.keys(ledger.runPostings)])]
    .sort(compareText)
    .map((accountId) => ({
      accountId,
      completed: orchestrator.completedByRecipient[accountId] ?? 0,
      credited: ledger.runPostings[accountId]?.creditCount ?? 0,
    }))
    .filter(({ completed, credited }) => completed !== credited);
